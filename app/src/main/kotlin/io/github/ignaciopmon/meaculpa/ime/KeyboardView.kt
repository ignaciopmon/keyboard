package io.github.ignaciopmon.meaculpa.ime

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.SystemClock
import android.os.Trace
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.view.animation.PathInterpolator
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.core.Blame
import io.github.ignaciopmon.meaculpa.core.Geometry
import io.github.ignaciopmon.meaculpa.core.Key
import io.github.ignaciopmon.meaculpa.core.KeyKind
import io.github.ignaciopmon.meaculpa.core.Trail
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Las teclas. Los globos de la fila de arriba se salen de la vista por encima, sobre la tira: quien
 * la contenga no debe recortarla.
 *
 * Esta vista solo pinta las teclas quietas. Lo que cambia al tocar va encima, en vistas aparte: pintar es lo que más
 * tarda, y así cada toque repinta su tecla y su globo en vez del teclado entero.
 */
class KeyboardView(context: Context, palette: Palette) : ViewGroup(context) {
    interface Listener {
        /** [x] e [y] en unidades de tecla; [direct] si se eligió de la lista de variantes. */
        fun onChar(key: Key, text: String, x: Float, y: Float, direct: Boolean)
        fun onBackspace(repeating: Boolean)
        fun onDeleteWord()
        fun onShift(shift: Shift)
        fun onKey(key: Key)
        /** Intro, mantenida pulsada. */
        fun onEnterHeld()
        fun onMoveCursor(by: Int)
        fun onSwitchKeyboard()
        fun onEmoji()
        /** El dedo se va de una letra sin levantarse: está escribiendo deslizando. */
        fun onGlideStart()
        /** De vez en cuando, con lo que lleva recorrido. */
        fun onGliding(trail: Trail)
        /** Ha terminado, casi en la misma letra si es [short]; false si no se lee ninguna palabra. */
        fun onGlide(trail: Trail, short: Boolean): Boolean
        fun onGlideCancel()
        /** Deslizando desde borrar se han cogido las últimas [words] palabras; al soltar se borran. */
        fun onSweep(words: Int)
        fun onSweepDone()
    }

    var listener: Listener? = null

    /** En el entrenamiento cada toque se entrega tal cual, sin decidir de qué tecla es. */
    var onRawTap: ((x: Float, y: Float) -> Unit)? = null
    val painter = KeyboardPainter(context, palette)
    private val density = resources.displayMetrics.density

    private var shownGeometry: Geometry? = null
    private var targetGeometry: Geometry? = null
    private var morph: ValueAnimator? = null

    var shift = Shift.OFF
        set(value) { if (field != value) { field = value; relabel() } }
    var enterAction = EnterAction.NEW_LINE
        set(value) {
            if (field == value) return
            field = value
            // El dedo bajó cuando la tecla decía otra cosa.
            presses.values.forEach { if (it.key.kind == KeyKind.ENTER) it.done = true }
            settle()
            relabel()
        }
    /** Lo que hace Intro al mantenerla pulsada; null si lo mismo que al tocarla. */
    var enterHeld: EnterAction? = null
    var spaceLabel = ""
        set(value) { if (field != value) { field = value; relabel() } }
    var vibrate = true
    var popups = true
    var footprints = false
    /** Lo que cuesta creer en cada tecla por lo que se está escribiendo; null si no viene al caso. */
    var odds: FloatArray? = null
    /** Sin bordes, solo se pinta el fondo de las teclas especiales. */
    var borders = true
        set(value) { if (field != value) { field = value; invalidate() } }
    /** Con decimales, para seguir al dedo mientras se cambia de tamaño. */
    var heightPercent = 100f
        set(value) { if (field != value) { field = value; requestLayout() } }

    /**
     * Ancho que tendría el teclado sin encoger, en píxeles: a una mano las teclas se estrechan pero
     * las filas siguen igual de altas. Con 0, el suyo. Se cambia al medir a quien la contiene.
     */
    var fullWidth = 0
        set(value) { if (field != value) { field = value; forceLayout() } }

    /**
     * Tamaño en dp del sitio de una letra (tecla y hueco), cada vez que cambia y ya se ha quedado
     * quieto. Solo cuentan las páginas de letras, que son las que aprenden.
     */
    var onKeySize: ((widthDp: Float, heightDp: Float) -> Unit)? = null
        set(value) { field = value; toldWidth = 0f; if (!isLayoutRequested) tellSize() }

    /** Se está arrastrando o animando: todavía no es su tamaño definitivo. */
    var moving = false
        set(value) { if (field != value) { field = value; if (!value) requestLayout() } }
    private var toldWidth = 0f
    private var toldHeight = 0f

    fun dress(settings: Settings) {
        vibrate = settings.vibrate
        popups = settings.popups
        footprints = settings.footprints
        borders = settings.borders
        sweeps = settings.glide
        inked = settings.glideTrail
        heightPercent = settings.height.toFloat()
        painter.molded = settings.molded
        painter.shape = settings.keyShape
        place()
    }

    private class Footprint(val x: Float, val y: Float, val at: Long)
    private class Confession(val blame: Blame, val keyId: String, val at: Long)
    private val prints = ArrayDeque<Footprint>()
    private val confessions = ArrayDeque<Confession>()

    private class Press(val key: Key, val x: Float, val y: Float, val px: Float, val py: Float) {
        var popup: List<String>? = null
        /** Intro lleva tanto tiempo pulsada que hará esto otro. */
        var held: EnterAction? = null
        /** El dedo se ha apartado de Intro: si se levanta ahí, no hace nada. */
        var away = false
        var popupLeft = 0f
        var selected = 0
        var repeats = 0
        var dragFrom = 0f
        var dragging = false
        /** Ha llegado a mover el cursor. */
        var moved = false
        var done = false
        var action: Runnable? = null
        /** Lo más que se ha alejado de donde bajó, en anchos de tecla. */
        var far = 0f
        /** Lo que tiene que alejarse para ser un trazo. */
        var reach = Float.MAX_VALUE
        var gliding = false
        /** Palabras cogidas deslizando desde borrar. */
        var swept = -1
    }

    private val presses = HashMap<Int, Press>()
    private var lastShiftAt = NEVER
    private var shiftHeldTyped = false

    // --- Lo que va encima de las teclas ----------------------------------------------------

    private val glows = List(FLASHES) { Glow() }
    private val marks = Marks()
    private val bubbles = List(FLASHES) { Bubble() }
    private val options = Options()

    init {
        isHapticFeedbackEnabled = true
        contentDescription = context.getString(R.string.app_name)
        setWillNotDraw(false)
        hasten()
        for (layer in glows + marks + bubbles + options) addView(layer)
    }

    // Al volver de un panel entran fundiéndose, y en una capa los globos de la primera fila saldrían cortados.
    override fun hasOverlappingRendering() = false

    /** Los dedos son de las teclas, nunca de lo que tienen encima. */
    override fun onInterceptTouchEvent(event: MotionEvent) = true

    /** Las capas miden siempre lo mismo y se mueven: así no obligan a repintar las teclas. */
    private fun fitLayers() {
        val rim = rim
        val widest = painter.keys.maxOf { it.bounds.width() } + 2 * rim
        for (glow in glows) glow.layout(0, 0, widest.toInt() + 2, (painter.unitY + 2 * rim).toInt() + 2)
        for (bubble in bubbles) bubble.layout(0, 0, (bubbleWidth + 2 * SHADOW * density).toInt() + 2, ((BUBBLE + 2 * SHADOW) * density).toInt() + 2)
        options.layout(0, 0, width, ((BUBBLE + 2 * SHADOW) * density).toInt() + 2)
        val over = (OVER * density).toInt()
        marks.layout(-over, -over, width + over, height + over)
    }

    /** Las teclas se han movido o son otras: lo encendido sigue a la suya, si está. */
    private fun follow() {
        for (glow in glows) if (glow.lit) {
            val painted = painter.keys.firstOrNull { it.key.id == glow.painted?.key?.id }
            if (painted == null) glow.hide() else glow.put(painted)
        }
        fun placed(press: Press?) = press?.takeIf { painter.keys.any { painted -> painted.key === it.key } }
        for (bubble in bubbles) if (bubble.lit) placed(bubble.press)?.let(bubble::put) ?: bubble.hide()
        if (options.lit) placed(options.press)?.let(options::put) ?: options.hide()
    }

    /** Ha cambiado lo que ponen las teclas. */
    private fun relabel() {
        invalidate()
        // También las apagadas: la próxima vez que se enciendan en la misma tecla enseñarían lo de antes.
        for (glow in glows) glow.invalidate()
        for (bubble in bubbles) bubble.press?.let { if (bubble.on && !it.done) bubble.put(it) }
        if (options.on) options.invalidate()
    }

    private fun light(press: Press) {
        val painted = painter.keys.firstOrNull { it.key === press.key } ?: return
        val glow = glows.firstOrNull { it.lit && it.painted === painted } ?: glows.free()
        glow.press = press
        glow.put(painted)
        glow.show()
        if (!popups || press.key.kind != KeyKind.CHAR) return
        val bubble = bubbles.firstOrNull { it.lit && it.press?.key === press.key } ?: bubbles.free()
        bubble.put(press)
        bubble.show()
    }

    /** Una apagada o, si no queda, la que ya se esté yendo. */
    private fun <T : Flash> List<T>.free() = firstOrNull { !it.lit } ?: firstOrNull { !it.on } ?: first()

    /** Apaga lo que ya no está pulsado: el trazo quita de en medio lo que tapa; lo demás se despide. */
    private fun settle() {
        for (glow in glows) glow.press?.let { glow.settle(it) }
        for (bubble in bubbles) bubble.press?.let { if (it.popup != null && !it.done) bubble.hide() else bubble.settle(it) }
        options.press?.let { options.settle(it) }
    }

    private fun Flash.settle(press: Press) {
        if (press.gliding) hide() else if (press.done) leave()
    }

    /** Lo que puede sobresalir una tecla moldeada de la recta. */
    private val rim get() = if (painter.molded) max(painter.unitX * 0.4f, painter.unitY * 0.25f) else density
    private val bubbleWidth get() = max(painter.unitX * 1.22f, 44f * density)

    /** Una tecla pulsada: la misma, de otro color. */
    private inner class Glow : Flash(context, 90, 120) {
        var press: Press? = null
        var painted: PaintedKey? = null
            private set

        fun put(to: PaintedKey) {
            if (painted !== to) invalidate()
            painted = to
            translationX = floor(to.bounds.left - rim)
            translationY = floor(to.bounds.top - rim)
        }

        override fun onDraw(canvas: Canvas) {
            val painted = painted ?: return
            val ink = painter.ink(painted.key)
            canvas.translate(-translationX, -translationY)
            painter.shape(canvas, painted, if (painter.baseColor(painted.key) == painter.palette.special) mix(painter.palette.special, ink, 0.16f) else painter.palette.keyPressed)
            face(canvas, painted, ink)
        }
    }

    /** El globo con la letra que se está pulsando. */
    private inner class Bubble : Flash(context, 80, 70) {
        var press: Press? = null
            private set
        private var text = ""
        private var x = 0f
        private val rect = RectF()

        fun put(press: Press) {
            this.press = press
            val key = press.key
            val w = bubbleWidth
            val label = cased(key.label)
            val center = min(max(painter.toPxX(key.cx), w / 2 + 2 * density), this@KeyboardView.width - w / 2 - 2 * density)
            if (label != text || center != x) invalidate()
            text = label
            x = center
            translationX = floor(x - w / 2 - SHADOW * density)
            translationY = bubbleTop(key)
        }

        override fun onDraw(canvas: Canvas) {
            if (text.isEmpty()) return
            val h = BUBBLE * density
            val x = x - translationX
            val y = SHADOW * density
            rect.set(x - bubbleWidth / 2, y, x + bubbleWidth / 2, y + h)
            painter.bubble(canvas, rect, 14f * density, painter.palette.popup)
            painter.text(canvas, text, x, y + h / 2, 32f * density, painter.palette.text)
        }
    }

    // Justo lo que mide la tira: el globo de la primera fila no puede salirse de la ventana.
    private fun bubbleTop(key: Key) = painter.toPxY(key.row.toFloat()) - (BUBBLE + SHADOW) * density

    /** Las variantes de una tecla, al mantenerla pulsada. */
    private inner class Options : Flash(context, 0, 70) {
        var press: Press? = null
            private set

        fun put(press: Press) {
            this.press = press
            translationY = bubbleTop(press.key)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            canvas.translate(0f, -translationY)
            press?.let { overlay(canvas, it) }
        }
    }

    /** Huellas, disculpas y el rastro del dedo: lo que se mueve en cada fotograma. */
    private inner class Marks : View(context) {
        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO; hasten() }

        override fun onDraw(canvas: Canvas) {
            Trace.beginSection("MC trazo")
            canvas.translate(-left.toFloat(), -top.toFloat())
            // El reloj de las animaciones, que va a pasos iguales: con el de verdad, el trazo se afina a tirones.
            if (mark(canvas, AnimationUtils.currentAnimationTimeMillis())) postInvalidateOnAnimation()
            Trace.endSection()
        }
    }

    // --- Medidas -----------------------------------------------------------------------

    private val sidePad get() = 1.9f * density

    /**
     * Alto de todas las filas con [width] píxeles de ancho. Cada una mide 1,5455 veces el ancho de una
     * letra (63 dp en un Pixel), sin comerse la pantalla en móviles bajos ni con el móvil apaisado.
     */
    fun heightFor(width: Int): Float {
        val rows = targetGeometry?.layout?.rowCount ?: 4
        val screen = resources.configuration
        val landscape = screen.screenWidthDp > screen.screenHeightDp
        val most = if (landscape) 42f else min(66f, screen.screenHeightDp * 0.079f)
        val base = min((width - 2 * sidePad) / 10f * 1.5455f, most * density)
        return rows * base * (if (rows > 4) 0.86f else 1f) * heightPercent / 100f
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        wanted = heightFor(if (fullWidth > 0) fullWidth else width).toInt()
        setMeasuredDimension(width, resolveSize(wanted, heightSpec))
    }

    /** El alto que pidió en la última medida; si no cabía, tiene menos. */
    var wanted = 0
        private set

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = place()

    // Aquí, y no en place(), porque al cambiar el número de filas se coloca antes de volver a medir.
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = tellSize()

    private fun tellSize() {
        val listener = onKeySize ?: return
        if (moving || width == 0 || targetGeometry?.layout?.keys?.any { it.id == "q" } != true) return
        val w = painter.unitX / density
        val h = painter.unitY / density
        if (abs(w - toldWidth) < 0.05f && abs(h - toldHeight) < 0.05f) return
        toldWidth = w
        toldHeight = h
        listener(w, h)
    }

    private fun place() {
        val geometry = shownGeometry ?: return
        if (width == 0) return
        if (!painter.place(geometry, sidePad, 0f, (width - 2 * sidePad) / geometry.layout.columns, height.toFloat() / geometry.layout.rowCount)) return
        guardEdges()
        fitLayers()
        follow()
        invalidate()
    }

    /** Cambia la forma de las teclas; si es la misma página, la transición se ve. */
    fun setGeometry(geometry: Geometry, animate: Boolean) {
        val from = shownGeometry
        val rowsChanged = targetGeometry?.layout?.rowCount != geometry.layout.rowCount
        targetGeometry = geometry
        morph?.cancel()
        // Rectas no se mueven, y esto pasa con cada palabra.
        if (painter.molded && animate && from != null && from.layout === geometry.layout && isAttachedToWindow && from.distanceTo(geometry) > 0.004f) {
            morph = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 420
                interpolator = SETTLE
                addUpdateListener { shownGeometry = from.lerp(geometry, it.animatedValue as Float); place() }
                start()
            }
        } else {
            shownGeometry = geometry
            place()
        }
        if (rowsChanged) requestLayout() else if (!isLayoutRequested) tellSize()
    }

    /** Señala las teclas por las que se pide perdón. */
    fun confess(blames: List<Blame>) {
        val layout = targetGeometry?.layout ?: return
        val now = SystemClock.uptimeMillis()
        for (blame in blames.takeLast(3)) {
            layout.keyFor(blame.meant)?.let { confessions += Confession(blame, it.id, now) }
        }
        marks.invalidate()
    }

    // --- Dibujo --------------------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        Trace.beginSection("MC teclas")
        val keys = painter.keys
        for (i in keys.indices) {
            val painted = keys[i]
            if (borders || painter.baseColor(painted.key) == painter.palette.special || painted.key.kind == KeyKind.SPACE) {
                painter.shape(canvas, painted, painter.baseColor(painted.key))
            }
            face(canvas, painted, painter.ink(painted.key))
        }
        Trace.endSection()
    }

    /** Dibuja lo que se mueve sobre las teclas; false si ya no hay nada. */
    private fun mark(canvas: Canvas, now: Long): Boolean {
        val p = painter.palette
        while (confessions.isNotEmpty() && now - confessions.first().at > CONFESSION_MS) confessions.removeFirst()
        while (prints.isNotEmpty() && now - prints.first().at > FOOTPRINT_MS) prints.removeFirst()

        for (c in confessions) {
            // El toque malo viaja hasta la letra que de verdad se buscaba, que se pone colorada.
            val target = painter.keys.firstOrNull { it.key.id == c.keyId } ?: continue
            val age = max(0, now - c.at)
            if (c === confessions.last { it.keyId == c.keyId }) {
                val t = age / CONFESSION_MS.toFloat()
                val glow = if (t < 0.15f) t / 0.15f else 1f - (t - 0.15f) / 0.85f
                painter.shape(canvas, target, alpha(p.blame, glow))
                face(canvas, target, if (glow > 0.45f) p.onBlame else painter.ink(target.key))
            }
        }
        for (c in confessions) {
            val target = painter.keys.firstOrNull { it.key.id == c.keyId } ?: continue
            val age = max(0, now - c.at)
            val t = SETTLE.getInterpolation(min(1f, age / 520f))
            val x0 = painter.toPxX(c.blame.tap.x); val y0 = painter.toPxY(c.blame.tap.y)
            val fade = 1f - max(0f, (age - 500f) / (CONFESSION_MS - 500f))
            val tx = painter.toPxX(min(max(c.blame.tap.x, target.key.left + 0.5f), target.key.right - 0.5f))
            val x = x0 + (tx - x0) * t; val y = y0 + (target.cy + painter.unitY * 0.3f - y0) * t
            painter.line(canvas, x0, y0, x, y, 2.5f * density, alpha(p.blame, 0.7f * fade))
            painter.dot(canvas, x, y, 5f * density, alpha(p.blame, fade))
        }
        for (print in prints) {
            val t = max(0, now - print.at) / FOOTPRINT_MS.toFloat()
            painter.dot(canvas, painter.toPxX(print.x), painter.toPxY(print.y), (4f + 5f * t) * density, alpha(p.accent, 0.45f * (1 - t)))
        }
        return ink.draw(canvas, p.accent, now) || confessions.isNotEmpty() || prints.isNotEmpty()
    }

    private fun face(canvas: Canvas, painted: PaintedKey, ink: Int) {
        val key = painted.key
        val p = painter.palette
        val size = painter.labelSize
        val icon = painter.unitY * 0.4f
        // Mayúsculas, borrar e Intro llevan aire alrededor para salirse un poco de los demás.
        val big = painter.unitY * 0.4354f
        val base = painted.cy + painter.unitY * LOW
        when (key.kind) {
            KeyKind.CHAR -> when {
                key.id == "," && emojiOnComma -> {
                    painter.icon(canvas, R.drawable.ic_emoji, painted.cx, painted.cy - painter.unitY * 0.152f, painter.unitY * 0.202f, ink)
                    painter.based(canvas, key.label, painted.cx, base, size * 0.85f, ink)
                }
                key.id == "," || key.id == "." -> painter.based(canvas, key.label, painted.cx, base, size * 0.85f, ink)
                key.char?.isLetterOrDigit() == true || key.width > 1f -> {
                    painter.letter(canvas, cased(key.label), painted.cx, painted.cy - 2.4f * density, size, ink)
                    key.hint?.let {
                        painter.letter(canvas, it, painted.corner - 4.8f * density, painted.bounds.top + 7.3f * density, size * 0.4074f, p.muted, painter.bold)
                    }
                }
                else -> painter.text(canvas, key.label, painted.cx, painted.cy, size, ink)
            }
            KeyKind.SPACE -> if (key.width > 2f) {
                painter.text(canvas, spaceLabel, painted.cx, painted.cy + 0.4f * density, size * 0.4815f, p.text)
            } else {
                painter.icon(canvas, R.drawable.ic_space, painted.cx, painted.cy, icon, ink)
            }
            KeyKind.SHIFT -> painter.icon(
                canvas,
                when (shift) { Shift.OFF -> R.drawable.ic_shift; Shift.ON -> R.drawable.ic_shift_on; Shift.LOCK -> R.drawable.ic_shift_lock },
                painted.cx, painted.cy, big, ink,
            )
            KeyKind.BACKSPACE -> painter.icon(canvas, R.drawable.ic_backspace, painted.cx, painted.cy, big, ink)
            KeyKind.EMOJI -> painter.icon(canvas, R.drawable.ic_emoji, painted.cx, painted.cy, icon, ink)
            KeyKind.ENTER -> painter.icon(canvas, KeyboardPainter.enterIcon(enterAction), painted.cx, painted.cy, if (enterAction == EnterAction.NEW_LINE) big else icon, ink)
            KeyKind.PAGE -> if (key.id == "pad") {
                key.label.split('\n').forEachIndexed { i, line ->
                    painter.letter(canvas, line, painted.cx, painted.cy + (i - 0.5f) * size * 0.56f, size * 0.52f, ink, painter.medium)
                }
            } else {
                painter.letter(canvas, key.label, painted.cx, painted.cy + 0.4f * density, size * 0.653f, ink, painter.medium)
            }
        }
    }

    /** Sin tecla de emojis, su carita va encima de la coma y salen al mantenerla pulsada. */
    private val emojiOnComma get() = targetGeometry?.layout?.keys.orEmpty().let { keys -> keys.any { it.id == "q" } && keys.none { it.kind == KeyKind.EMOJI } }

    private fun cased(text: String) = if (shift == Shift.OFF) text else upper(text)

    private fun overlay(canvas: Canvas, press: Press) {
        if (press.held != null) return heldEnter(canvas, press)
        val options = press.popup ?: return
        val p = painter.palette
        val h = BUBBLE * density
        val y = painter.toPxY(press.key.row.toFloat()) - h
        val cell = cellWidth(options.size)
        painter.bubble(canvas, RectF(press.popupLeft - 5 * density, y, press.popupLeft + cell * options.size + 5 * density, y + h), h / 2, p.popup)
        options.forEachIndexed { i, text ->
            val x = press.popupLeft + cell * (i + 0.5f)
            val chosen = i == press.selected
            if (chosen) painter.dot(canvas, x, y + h / 2, min(cell / 2 + 2 * density, 21f * density), p.accent)
            painter.text(canvas, cased(text), x, y + h / 2, 23f * density, if (chosen) p.onAccent else p.text)
        }
    }

    /** El globo de Intro: lo que hará al soltar. Con el dedo apartado se apaga, y no hará nada. */
    private fun heldEnter(canvas: Canvas, press: Press) {
        val p = painter.palette
        val h = BUBBLE * density
        val half = cellWidth(1) / 2 + 5 * density
        val x = min(painter.toPxX(press.key.cx), width - half - 2 * density)
        val y = painter.toPxY(press.key.row.toFloat()) - h / 2
        painter.bubble(canvas, RectF(x - half, y - h / 2, x + half, y + h / 2), h / 2, p.popup)
        if (!press.away) painter.dot(canvas, x, y, 21f * density, p.accent)
        painter.icon(canvas, KeyboardPainter.enterIcon(press.held!!), x, y, 23f * density, if (press.away) p.text else p.onAccent)
    }

    /** ¿Se ha salido el dedo de Intro, o de ella y de su globo si ya lo hay? */
    private fun strays(press: Press, px: Float, py: Float): Boolean {
        val key = press.key
        if (press.held == null) return targetGeometry?.hitTest(painter.toUnitX(px), painter.toUnitY(py)) !== key
        val slack = 8f * density
        return px < painter.toPxX(key.left) - slack || px > painter.toPxX(key.left + key.width) + slack ||
            py < painter.toPxY(key.row.toFloat()) - BUBBLE * density - slack || py > max(painter.toPxY(key.row + 1f), press.py) + slack
    }

    private fun cellWidth(count: Int) = min(40f * density, (width - 12f * density) / count)

    // --- Toques ----------------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val index = event.actionIndex
        val id = event.getPointerId(index)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> down(id, event.getX(index), event.getY(index), event.eventTime)
            MotionEvent.ACTION_MOVE -> for (i in 0 until event.pointerCount) {
                presses[event.getPointerId(i)]?.let {
                    if (it === tracer) trace(it, event, i)
                    move(it, event.getX(i), event.getY(i))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> presses[id]?.let {
                if (it.gliding) trace(it, event, index)
                release(it, event.getX(index), event.getY(index))
                presses.remove(id)
            }
            MotionEvent.ACTION_CANCEL -> cancelAll()
        }
        settle()
        return true
    }

    private fun cancelAll() {
        dropGlide()
        presses.values.forEach { it.action?.let(::removeCallbacks); it.done = true }
        presses.clear()
        settle()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelAll()
        morph?.cancel()
    }

    private fun down(id: Int, px: Float, py: Float, at: Long) {
        // Lo primero, que se note: lo que viene ahora puede ser escribir en la app la letra del otro pulgar.
        if (vibrate) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        flush()
        val x = painter.toUnitX(px)
        val y = painter.toUnitY(py)
        onRawTap?.let {
            leavePrint(x, y)
            it(x, y)
            return
        }
        // Después de lo anterior: el espacio pendiente puede haber devuelto el teclado a las letras.
        val geometry = targetGeometry ?: return
        val key = if (enterAction == EnterAction.NEW_LINE) geometry.hitTest(x, y, odds) else geometry.hitTestWary(x, y, odds)
        val press = Press(key, x, y, px, py)
        presses[id] = press
        light(press)
        when (key.kind) {
            KeyKind.CHAR -> {
                if (footprints) leavePrint(x, y)
                if (glides && lettersShown && key.char!!.isLetter()) startTrail(press, at)
                later(press, LONG_PRESS_MS) {
                    // Si ya va camino de otra letra, a lo mejor solo es que desliza despacio.
                    if (press === tracer && press.far > SLIP) later(press, SLOW_MS) { openPopup(press) } else openPopup(press)
                }
            }
            KeyKind.SPACE -> {
                if (footprints) leavePrint(x, y)
                press.dragFrom = px
                later(press, 550) {
                    if (!press.dragging) {
                        press.done = true
                        listener?.onSwitchKeyboard()
                    }
                }
            }
            KeyKind.BACKSPACE -> {
                if (glides && lettersShown && x < key.left + EDGE) startTrail(press, at)
                listener?.onBackspace(false)
                later(press, 400) { repeatBackspace(press) }
            }
            KeyKind.SHIFT -> {
                val now = SystemClock.uptimeMillis()
                val next = when {
                    shift == Shift.LOCK -> Shift.OFF
                    now - lastShiftAt < 350 -> Shift.LOCK
                    shift == Shift.ON -> Shift.OFF
                    else -> Shift.ON
                }
                lastShiftAt = now
                shiftHeldTyped = false
                shift = next
                listener?.onShift(next)
            }
            KeyKind.ENTER -> later(press, ENTER_HOLD_MS) {
                if (!press.away) press.held = enterHeld
                if (press.held != null) {
                    options.put(press)
                    options.show()
                    if (vibrate) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                }
            }
            KeyKind.PAGE, KeyKind.EMOJI -> Unit
        }
    }

    private fun leavePrint(x: Float, y: Float) {
        prints += Footprint(x, y, SystemClock.uptimeMillis())
        marks.invalidate()
    }

    /** Escribe ya lo que está a medio pulsar: el otro pulgar ha bajado en otro sitio. */
    fun flush() {
        for (other in presses.values) {
            if (other.done) continue
            when (other.key.kind) {
                KeyKind.CHAR, KeyKind.SPACE -> if (other.gliding) endGlide(other) else commit(other)
                KeyKind.BACKSPACE -> if (other.gliding) endGlide(other) else if (other.swept >= 0) {
                    other.done = true
                    listener?.onSweepDone()
                }
                KeyKind.PAGE -> {
                    other.done = true
                    listener?.onKey(other.key)
                }
                // Lo que se teclee ahora es del mensaje siguiente.
                KeyKind.ENTER -> enter(other)
                else -> Unit
            }
        }
        settle()
    }

    private fun later(press: Press, delay: Long, block: () -> Unit) {
        press.action?.let(::removeCallbacks)
        val action = Runnable { if (!press.done) { block(); settle() } }
        press.action = action
        postDelayed(action, delay)
    }

    private fun repeatBackspace(press: Press) {
        press.repeats++
        // Primero letra a letra; si se insiste, palabra a palabra.
        val words = press.repeats > 14
        if (words) listener?.onDeleteWord() else listener?.onBackspace(true)
        if (vibrate) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        later(press, if (words) 160 else 55) { repeatBackspace(press) }
    }

    private fun openPopup(press: Press) {
        val key = press.key
        // Con el dedo puesto, la app puede haber pasado a otro campo y las teclas ser ya otras.
        if (painter.keys.none { it.key === key }) return
        if (key.id == "," && emojiOnComma) {
            press.done = true
            listener?.onEmoji()
            return
        }
        if (key.alternates.isEmpty()) return
        val texts = if (shift == Shift.OFF) key.alternates else key.alternates.map(::upper).distinct()
        val cell = cellWidth(texts.size)
        val total = cell * texts.size
        val edge = 6 * density
        val cx = painter.toPxX(key.cx)
        // La primera opción queda siempre bajo el dedo; si no caben hacia la derecha, la lista
        // crece hacia la izquierda.
        val reversed = cx - cell / 2 + total > width - edge
        press.popup = if (reversed) texts.reversed() else texts
        press.popupLeft = if (reversed) max(edge, min(cx + cell / 2, width - edge) - total) else max(cx - cell / 2, edge)
        press.selected = if (reversed) texts.size - 1 else 0
        press.dragFrom = press.px - (press.popupLeft + cell * (press.selected + 0.5f))
        options.put(press)
        options.show()
        if (vibrate) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    private fun move(press: Press, px: Float, py: Float) {
        if (press.done || press.gliding) return
        if (press.key.kind == KeyKind.ENTER) {
            val away = strays(press, px, py)
            if (away != press.away) { press.away = away; options.invalidate() }
            return
        }
        press.popup?.let {
            val selected = ((px - press.dragFrom - press.popupLeft) / cellWidth(it.size)).toInt().coerceIn(0, it.size - 1)
            if (selected != press.selected) { press.selected = selected; options.invalidate() }
            return
        }
        if (press.key.kind == KeyKind.SPACE) {
            if (!press.dragging && abs(px - press.px) > 16f * density) {
                press.dragging = true
                press.dragFrom = px
            }
            if (press.dragging) {
                val steps = ((px - press.dragFrom) / (9f * density)).toInt()
                if (steps != 0) {
                    press.dragFrom += steps * 9f * density
                    press.moved = true
                    if (vibrate) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    listener?.onMoveCursor(steps)
                }
            }
        }
        if (press.key.kind == KeyKind.BACKSPACE && sweeps && press.repeats == 0) sweep(press, px)
    }

    /** Deslizar desde borrar hacia la izquierda va cogiendo palabras; hacia la derecha, las suelta. */
    private fun sweep(press: Press, px: Float) {
        val keys = (press.px - px) / painter.unitX
        if (press.swept < 0 && keys < GLIDE_FROM) return
        val words = if (keys < GLIDE_FROM) 0 else 1 + ((keys - GLIDE_FROM) / SWEEP_STEP).toInt()
        if (words == press.swept) return
        press.action?.let(::removeCallbacks)
        press.swept = words
        if (vibrate) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        listener?.onSweep(words)
    }

    // --- Escribir deslizando ------------------------------------------------------------------

    /** Se puede escribir deslizando en este campo; ver también [sweeps]. */
    var glides = false
        set(value) { if (field != value) { field = value; guardEdges() } }
    /** Deslizar desde borrar se lleva palabras enteras. */
    private var sweeps = false
    /** El trazo se dibuja. */
    private var inked = false
    private val ink = Ink(density)

    /** La pulsación que puede acabar en trazo, y por dónde ha ido desde que bajó. */
    private var tracer: Press? = null
    private var trail = Trail()
    private var trailStart = 0L
    private var lastLetterAt = NEVER
    private val lettersShown get() = targetGeometry?.layout?.keys?.any { it.id == "q" } == true

    private fun startTrail(press: Press, at: Long) {
        tracer = press
        trail.clear()
        trail.add(press.x, press.y, 0)
        trailStart = at
        // Tecleando seguido, también al empezar palabra, un dedo que resbala no puede pasar por un trazo corto.
        press.reach = if (press.key.kind == KeyKind.BACKSPACE) Float.MAX_VALUE else if (at - lastLetterAt < TYPING_MS) GLIDE_FROM_TYPING else GLIDE_FROM
    }

    /**
     * Quien apunta a la «m» y cae en el borde de borrar sube enseguida hacia otra letra: no quería llevarse
     * lo escrito, sino empezar palabra. Lo que ya se haya borrado vuelve.
     */
    private fun missed(press: Press, y: Float): Boolean {
        if (press.key.kind != KeyKind.BACKSPACE || press.repeats > 0 || y > press.key.row - RISE) return false
        listener?.onSweep(0)
        listener?.onSweepDone()
        press.swept = -1
        return true
    }

    /** Con las variantes a la vista, irse lejos de ellas es que se estaba pensando la palabra con el dedo ya puesto. */
    private fun strayed(press: Press, px: Float, py: Float): Boolean {
        val x = px - press.dragFrom - press.popupLeft
        val width = press.popup!!.size.let { it * cellWidth(it) }
        return x < -painter.unitX || x > width + painter.unitX || py > painter.toPxY(press.key.row + 2f)
    }

    /** Sigue el dedo [i] de [event], con los puntos que Android ha juntado desde el último aviso. */
    private fun trace(press: Press, event: MotionEvent, i: Int) {
        // El campo puede haber cambiado a una contraseña con el dedo ya puesto.
        if (press.done || !press.gliding && !glides) return
        val before = press.gliding
        for (h in 0 until event.historySize) trace(press, event.getHistoricalX(i, h), event.getHistoricalY(i, h), event.getHistoricalEventTime(h))
        trace(press, event.getX(i), event.getY(i), event.eventTime)
        if (!press.gliding) return
        if (inked) marks.invalidate()
        // Desde aquí, cada punto según llega y no todos juntos al empezar el fotograma, que es cuando hay que dibujar.
        if (!before) requestUnbufferedDispatch(event)
    }

    private fun trace(press: Press, px: Float, py: Float, at: Long) {
        val x = painter.toUnitX(px)
        val y = painter.toUnitY(py)
        val ms = (at - trailStart).toInt()
        val n = trail.size - 1
        if (trail.x[n] == x && trail.y[n] == y && trail.at[n] == ms) return
        trail.add(x, y, ms)
        press.far = max(press.far, hypot(px - press.px, py - press.py) / painter.unitX)
        if (press.gliding) {
            if (inked) ink.add(px, py, at)
            peekSoon()
        } else if (if (press.popup == null) press.far >= press.reach || missed(press, y) else strayed(press, px, py)) {
            press.gliding = true
            press.popup = null
            press.action?.let(::removeCallbacks)
            if (inked) {
                ink.clear()
                for (k in 0 until trail.size) ink.add(painter.toPxX(trail.x[k]), painter.toPxY(trail.y[k]), trailStart + trail.at[k])
            }
            listener?.onGlideStart()
            peekAfter = SystemClock.uptimeMillis() + PEEK_MS
            peekSoon()
        }
    }

    /** Mientras se desliza se lee de vez en cuando, y tanto menos cuanto más le cueste al móvil. */
    private val peek = Runnable {
        peeking = false
        if (tracer?.gliding == true) {
            val start = System.nanoTime()
            listener?.onGliding(trail)
            peekAfter = SystemClock.uptimeMillis() + max(PEEK_MS, (System.nanoTime() - start) / 1_000_000 * 4)
        }
    }
    private var peeking = false
    private var peekAfter = 0L

    private fun peekSoon() {
        if (peeking) return
        peeking = true
        postDelayed(peek, max(0, peekAfter - SystemClock.uptimeMillis()))
    }

    private fun endGlide(press: Press) {
        val done = trail
        // Quien lo recibe se lo queda para aprender de él.
        trail = Trail()
        stopTracing()
        lastShiftAt = NEVER
        if (shiftHeld) shiftHeldTyped = true
        val short = press.far < 1f
        if (listener?.onGlide(done, short) != true && short && press.key.char != null) commit(press)
        press.done = true
    }

    /**
     * Tira lo que se esté deslizando, y la Intro que siga pulsada: se ha cambiado de campo o se va el teclado, y
     * enviaría otra cosa.
     */
    fun dropGlide() {
        for (press in presses.values) if (press.key.kind == KeyKind.ENTER) press.done = true else if (press.swept >= 0 && !press.done) {
            press.done = true
            // Si lo cogido se quedara seleccionado, la siguiente letra se lo llevaría.
            listener?.onSweep(0)
            listener?.onSweepDone()
        }
        tracer?.takeIf { it.gliding }?.let {
            it.done = true
            stopTracing()
            listener?.onGlideCancel()
        }
        settle()
    }

    private fun stopTracing() {
        tracer = null
        peeking = false
        removeCallbacks(peek)
        ink.lift(SystemClock.uptimeMillis())
        marks.invalidate()
    }

    private val letterArea = Rect()

    /** Sobre las letras manda el dedo: sin esto, una palabra que empieza en la «a» sería el gesto de volver atrás. */
    private fun guardEdges() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val rows = targetGeometry?.layout?.keys?.filter { it.char?.isLetter() == true }?.map { it.row }.orEmpty()
        val area = if (!glides || !lettersShown) Rect() else
            Rect(0, painter.toPxY(rows.min().toFloat()).toInt(), width, painter.toPxY(rows.max() + 1f).toInt())
        if (area == letterArea) return
        letterArea.set(area)
        systemGestureExclusionRects = if (area.isEmpty) emptyList() else listOf(area)
    }

    private fun release(press: Press, px: Float, py: Float) {
        press.action?.let(::removeCallbacks)
        if (press.done) return
        val key = press.key
        when (key.kind) {
            KeyKind.CHAR, KeyKind.SPACE -> if (press.gliding) endGlide(press) else commit(press)
            KeyKind.ENTER -> {
                press.away = strays(press, px, py)
                enter(press)
            }
            KeyKind.PAGE, KeyKind.EMOJI -> {
                press.done = true
                if (targetGeometry?.hitTest(painter.toUnitX(px), painter.toUnitY(py)) === key) listener?.onKey(key)
            }
            KeyKind.SHIFT -> {
                press.done = true
                // Mayúsculas mantenidas mientras se escribe: al soltar, vuelve a minúsculas.
                if (shiftHeldTyped && shift != Shift.LOCK) { shift = Shift.OFF; listener?.onShift(shift) }
            }
            KeyKind.BACKSPACE -> if (press.gliding) endGlide(press) else {
                press.done = true
                if (press.swept >= 0) listener?.onSweepDone()
            }
        }
    }

    private fun enter(press: Press) {
        press.action?.let(::removeCallbacks)
        press.done = true
        if (press.away) return
        if (press.held != null) listener?.onEnterHeld() else listener?.onKey(press.key)
    }

    private fun commit(press: Press) {
        press.action?.let(::removeCallbacks)
        press.done = true
        if (press.moved) return
        val key = press.key
        if (key.char!!.isLetter()) lastLetterAt = SystemClock.uptimeMillis()
        lastShiftAt = NEVER // Bloquear mayúsculas son dos pulsaciones seguidas, sin letras en medio.
        if (presses.values.any { it.key.kind == KeyKind.SHIFT && !it.done }) shiftHeldTyped = true
        val chosen = press.popup?.get(press.selected)
        val text = chosen ?: key.char!!.toString()
        listener?.onChar(key, cased(text), press.x, press.y, chosen != null)
    }

    val shiftHeld get() = presses.values.any { it.key.kind == KeyKind.SHIFT && !it.done }

    companion object {
        private const val NEVER = -10_000L
        /** Teclas que pueden verse encendidas a la vez, contando las que ya se apagan. */
        private const val FLASHES = 4
        /** Alto de los globos y sitio para su sombra, en dp. */
        private const val BUBBLE = 46f
        private const val SHADOW = 10f
        /** Lo que el rastro del dedo puede salirse de las teclas, en dp. */
        private const val OVER = 64f
        private const val LONG_PRESS_MS = 330L
        /** Más que las letras: a quien pulsa despacio no se le puede cambiar enviar por otra cosa, ni al revés. */
        private const val ENTER_HOLD_MS = 450L

        /**
         * Lo que hay que alejarse, en anchos de tecla, para que un toque pase a ser un trazo. De los trazos
         * reales de swipe.futo.org lo supera el 99,6 % antes de la pulsación larga, y no lo hace el 98 % de los
         * toques de una letra; casi todos resbalan menos de 0,25.
         */
        private const val GLIDE_FROM = 0.6f
        private const val GLIDE_FROM_TYPING = 1.2f
        /** Si se ha tocado otra letra hace menos de esto, se está tecleando. */
        private const val TYPING_MS = 1200L
        private const val SLIP = 0.25f
        private const val SLOW_MS = 150L
        /** Cada cuánto se lee, como mucho, un trazo a medias. */
        private const val PEEK_MS = 70L
        /** Anchos de tecla que hay que deslizar desde borrar por cada palabra. */
        private const val SWEEP_STEP = 0.5f
        /** Hasta dónde se cuela en borrar un dedo que iba a la letra de al lado, y lo que sube cuando iba a ella. */
        private const val EDGE = 0.35f
        private const val RISE = 0.3f
        private const val FOOTPRINT_MS = 420L
        private const val CONFESSION_MS = 1300L
        /** Dónde se apoyan la coma y el punto, bajo el centro de la tecla. */
        private const val LOW = 0.188f
        private val SETTLE = PathInterpolator(0.2f, 0.9f, 0.25f, 1f)

        /** Mayúscula de una tecla; la ß y los ordinales se quedan como están. */
        fun upper(text: String): String = text.uppercase().takeIf { it.length == text.length } ?: text
    }
}
