package io.github.ignaciopmon.meaculpa.ime

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.core.Blame
import io.github.ignaciopmon.meaculpa.core.Geometry
import io.github.ignaciopmon.meaculpa.core.Key
import io.github.ignaciopmon.meaculpa.core.KeyKind
import io.github.ignaciopmon.meaculpa.core.Trail
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Las teclas. Los globos de la fila de arriba se salen de la vista por encima, sobre la tira: quien
 * la contenga no debe recortarla.
 */
class KeyboardView(context: Context, palette: Palette) : View(context) {
    interface Listener {
        /** [x] e [y] en unidades de tecla; [direct] si se eligió de la lista de variantes. */
        fun onChar(key: Key, text: String, x: Float, y: Float, direct: Boolean)
        fun onBackspace(repeating: Boolean)
        fun onDeleteWord()
        fun onShift(shift: Shift)
        fun onKey(key: Key)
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
        set(value) { if (field != value) { field = value; invalidate() } }
    var enterAction = EnterAction.NEW_LINE
        set(value) { if (field != value) { field = value; invalidate() } }
    var spaceLabel = ""
        set(value) { if (field != value) { field = value; invalidate() } }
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

    init {
        isHapticFeedbackEnabled = true
        contentDescription = context.getString(R.string.app_name)
    }

    // --- Medidas -----------------------------------------------------------------------

    private val sidePad get() = 1.9f * density

    /**
     * Alto de todas las filas con [width] píxeles de ancho. Cada una mide 1,6 veces el ancho de una
     * letra, sin comerse la pantalla en móviles bajos ni con el móvil apaisado.
     */
    fun heightFor(width: Int): Float {
        val rows = targetGeometry?.layout?.rowCount ?: 4
        val screen = resources.configuration
        val landscape = screen.screenWidthDp > screen.screenHeightDp
        val most = if (landscape) 42f else min(66f, screen.screenHeightDp * 0.079f)
        val base = min((width - 2 * sidePad) / 10f * 1.6f, most * density)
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
        painter.place(geometry, sidePad, 0f, (width - 2 * sidePad) / geometry.layout.columns, height.toFloat() / geometry.layout.rowCount)
        guardEdges()
        invalidate()
    }

    /** Cambia la forma de las teclas; si es la misma página, la transición se ve. */
    fun setGeometry(geometry: Geometry, animate: Boolean) {
        val from = shownGeometry
        val rowsChanged = targetGeometry?.layout?.rowCount != geometry.layout.rowCount
        targetGeometry = geometry
        morph?.cancel()
        if (animate && from != null && from.layout === geometry.layout && isAttachedToWindow && from.distanceTo(geometry) > 0.004f) {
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
        invalidate()
    }

    // --- Dibujo --------------------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val p = painter.palette
        var animating = false
        while (confessions.isNotEmpty() && now - confessions.first().at > CONFESSION_MS) confessions.removeFirst()
        while (prints.isNotEmpty() && now - prints.first().at > FOOTPRINT_MS) prints.removeFirst()

        for (painted in painter.keys) {
            val pressed = presses.values.any { it.key === painted.key && !it.done && !it.gliding }
            var color = painter.baseColor(painted.key)
            var ink = painter.ink(painted.key)
            if (!borders && color == p.key && painted.key.kind != KeyKind.SPACE) color = alpha(color, 0f)
            if (pressed) color = if (color == p.special) mix(color, ink, 0.16f) else p.keyPressed
            confessions.lastOrNull { it.keyId == painted.key.id }?.let {
                val t = (now - it.at) / CONFESSION_MS.toFloat()
                val glow = if (t < 0.15f) t / 0.15f else 1f - (t - 0.15f) / 0.85f
                color = mix(color, p.blame, glow)
                if (glow > 0.45f) ink = p.onBlame
                animating = true
            }
            painter.shape(canvas, painted, color)
            face(canvas, painted, ink)
        }

        for (c in confessions) {
            // El toque malo viaja hasta la letra que de verdad se buscaba.
            val target = painter.keys.firstOrNull { it.key.id == c.keyId } ?: continue
            val t = SETTLE.getInterpolation(min(1f, (now - c.at) / 520f))
            val x0 = painter.toPxX(c.blame.tap.x); val y0 = painter.toPxY(c.blame.tap.y)
            val fade = 1f - max(0f, (now - c.at - 500f) / (CONFESSION_MS - 500f))
            val tx = painter.toPxX(min(max(c.blame.tap.x, target.key.left + 0.5f), target.key.right - 0.5f))
            val x = x0 + (tx - x0) * t; val y = y0 + (target.cy + painter.unitY * 0.3f - y0) * t
            painter.line(canvas, x0, y0, x, y, 2.5f * density, alpha(p.blame, 0.7f * fade))
            painter.dot(canvas, x, y, 5f * density, alpha(p.blame, fade))
            animating = true
        }
        for (print in prints) {
            val t = (now - print.at) / FOOTPRINT_MS.toFloat()
            painter.dot(canvas, painter.toPxX(print.x), painter.toPxY(print.y), (4f + 5f * t) * density, alpha(p.accent, 0.45f * (1 - t)))
            animating = true
        }

        if (ink.draw(canvas, p.accent, now)) animating = true
        for (press in presses.values) overlay(canvas, press)
        if (animating) postInvalidateOnAnimation()
    }

    private fun face(canvas: Canvas, painted: PaintedKey, ink: Int) {
        val key = painted.key
        val p = painter.palette
        val size = painter.labelSize
        val icon = painter.unitY * 0.4f
        when (key.kind) {
            KeyKind.CHAR -> when {
                key.id == "," && emojiOnComma -> {
                    painter.icon(canvas, R.drawable.ic_emoji, painted.cx, painted.bounds.top + painter.unitY * 0.255f, painter.unitY * 0.19f, ink)
                    painter.text(canvas, key.label, painted.cx, painted.cy + painter.unitY * LOW, size, ink)
                }
                // A la altura de la coma, que con la carita encima está más abajo.
                key.id == "." && emojiOnComma -> painter.text(canvas, key.label, painted.cx, painted.cy + painter.unitY * LOW, size, ink)
                key.char?.isLetterOrDigit() == true || key.width > 1f -> {
                    painter.letter(canvas, cased(key.label), painted.cx, painted.cy - density, size, ink)
                    key.hint?.let {
                        painter.letter(canvas, it, painted.bounds.right - 5.5f * density, painted.bounds.top + painter.unitY * 0.115f, size * 0.44f, p.muted, painter.medium)
                    }
                }
                else -> painter.text(canvas, key.label, painted.cx, painted.cy, size, ink)
            }
            KeyKind.SPACE -> if (key.width > 2f) {
                painter.text(canvas, spaceLabel, painted.cx, painted.cy, size * 0.5f, p.muted)
            } else {
                painter.icon(canvas, R.drawable.ic_space, painted.cx, painted.cy, icon, ink)
            }
            KeyKind.SHIFT -> painter.icon(
                canvas,
                when (shift) { Shift.OFF -> R.drawable.ic_shift; Shift.ON -> R.drawable.ic_shift_on; Shift.LOCK -> R.drawable.ic_shift_lock },
                painted.cx, painted.cy, icon, ink,
            )
            KeyKind.BACKSPACE -> painter.icon(canvas, R.drawable.ic_backspace, painted.cx, painted.cy, icon, ink)
            KeyKind.EMOJI -> painter.icon(canvas, R.drawable.ic_emoji, painted.cx, painted.cy, icon, ink)
            KeyKind.ENTER -> painter.icon(canvas, KeyboardPainter.enterIcon(enterAction), painted.cx, painted.cy, icon, ink)
            KeyKind.PAGE -> if (key.id == "pad") {
                key.label.split('\n').forEachIndexed { i, line ->
                    painter.letter(canvas, line, painted.cx, painted.cy + (i - 0.5f) * size * 0.56f, size * 0.52f, ink, painter.medium)
                }
            } else {
                painter.letter(canvas, key.label, painted.cx, painted.cy, size * 0.66f, ink, painter.medium)
            }
        }
    }

    /** Sin tecla de emojis, su carita va encima de la coma y salen al mantenerla pulsada. */
    private val emojiOnComma get() = targetGeometry?.layout?.keys.orEmpty().let { keys -> keys.any { it.id == "q" } && keys.none { it.kind == KeyKind.EMOJI } }

    private fun cased(text: String) = if (shift == Shift.OFF) text else upper(text)

    private fun overlay(canvas: Canvas, press: Press) {
        val key = press.key
        if (press.done || press.gliding || key.kind != KeyKind.CHAR) return
        val p = painter.palette
        val options = press.popup
        val cx = painter.toPxX(key.cx)
        val rowTop = painter.toPxY(key.row.toFloat())
        // Justo lo que mide la tira: el globo de la primera fila no puede salirse de la ventana.
        val h = 46f * density
        val y = rowTop - h
        if (options == null) {
            if (!popups) return
            val w = max(painter.unitX * 1.22f, 44f * density)
            val x = min(max(cx, w / 2 + 2 * density), width - w / 2 - 2 * density)
            painter.bubble(canvas, RectF(x - w / 2, y, x + w / 2, y + h), 14f * density, p.popup)
            painter.text(canvas, cased(key.label), x, y + h / 2, 32f * density, p.text)
            return
        }
        val cell = cellWidth(options.size)
        painter.bubble(canvas, RectF(press.popupLeft - 5 * density, y, press.popupLeft + cell * options.size + 5 * density, y + h), h / 2, p.popup)
        options.forEachIndexed { i, text ->
            val x = press.popupLeft + cell * (i + 0.5f)
            val chosen = i == press.selected
            if (chosen) painter.dot(canvas, x, y + h / 2, min(cell / 2 + 2 * density, 21f * density), p.accent)
            painter.text(canvas, cased(text), x, y + h / 2, 23f * density, if (chosen) p.onAccent else p.text)
        }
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
                    move(it, event.getX(i))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> presses[id]?.let {
                if (it.gliding) trace(it, event, index)
                release(it, event.getX(index), event.getY(index))
                presses.remove(id)
            }
            MotionEvent.ACTION_CANCEL -> cancelAll()
        }
        invalidate()
        return true
    }

    private fun cancelAll() {
        dropGlide()
        presses.values.forEach { it.action?.let(::removeCallbacks) }
        presses.clear()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelAll()
        morph?.cancel()
    }

    private fun down(id: Int, px: Float, py: Float, at: Long) {
        flush()
        val x = painter.toUnitX(px)
        val y = painter.toUnitY(py)
        onRawTap?.let {
            if (vibrate) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            prints += Footprint(x, y, SystemClock.uptimeMillis())
            it(x, y)
            return
        }
        // Después de lo anterior: el espacio pendiente puede haber devuelto el teclado a las letras.
        val key = (targetGeometry ?: return).hitTest(x, y, odds)
        val press = Press(key, x, y, px, py)
        presses[id] = press
        if (vibrate) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        when (key.kind) {
            KeyKind.CHAR -> {
                if (footprints) prints += Footprint(x, y, SystemClock.uptimeMillis())
                if (glides && lettersShown && key.char!!.isLetter()) startTrail(press, at)
                later(press, LONG_PRESS_MS) {
                    // Si ya va camino de otra letra, a lo mejor solo es que desliza despacio.
                    if (press === tracer && press.far > SLIP) later(press, SLOW_MS) { openPopup(press) } else openPopup(press)
                }
            }
            KeyKind.SPACE -> {
                if (footprints) prints += Footprint(x, y, SystemClock.uptimeMillis())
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
            KeyKind.PAGE, KeyKind.EMOJI, KeyKind.ENTER -> Unit
        }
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
                else -> Unit
            }
        }
    }

    private fun later(press: Press, delay: Long, block: () -> Unit) {
        press.action?.let(::removeCallbacks)
        val action = Runnable { if (!press.done) { block(); invalidate() } }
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
        if (key.id == "," && emojiOnComma) {
            press.done = true
            listener?.onEmoji()
            return
        }
        if (key.alternates.isEmpty()) return
        val options = if (shift == Shift.OFF) key.alternates else key.alternates.map(::upper).distinct()
        val cell = cellWidth(options.size)
        val total = cell * options.size
        val edge = 6 * density
        val cx = painter.toPxX(key.cx)
        // La primera opción queda siempre bajo el dedo; si no caben hacia la derecha, la lista
        // crece hacia la izquierda.
        val reversed = cx - cell / 2 + total > width - edge
        press.popup = if (reversed) options.reversed() else options
        press.popupLeft = if (reversed) max(edge, min(cx + cell / 2, width - edge) - total) else max(cx - cell / 2, edge)
        press.selected = if (reversed) options.size - 1 else 0
        press.dragFrom = press.px - (press.popupLeft + cell * (press.selected + 0.5f))
        if (vibrate) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    private fun move(press: Press, px: Float) {
        if (press.done || press.gliding) return
        press.popup?.let {
            press.selected = ((px - press.dragFrom - press.popupLeft) / cellWidth(it.size)).toInt().coerceIn(0, it.size - 1)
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
        for (h in 0 until event.historySize) trace(press, event.getHistoricalX(i, h), event.getHistoricalY(i, h), event.getHistoricalEventTime(h))
        trace(press, event.getX(i), event.getY(i), event.eventTime)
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

    /** Tira lo que se esté deslizando: se ha cambiado de campo o se va el teclado. */
    fun dropGlide() {
        for (press in presses.values) if (press.swept >= 0 && !press.done) {
            press.done = true
            // Si lo cogido se quedara seleccionado, la siguiente letra se lo llevaría.
            listener?.onSweep(0)
            listener?.onSweepDone()
        }
        val press = tracer?.takeIf { it.gliding } ?: return
        press.done = true
        stopTracing()
        listener?.onGlideCancel()
    }

    private fun stopTracing() {
        tracer = null
        peeking = false
        removeCallbacks(peek)
        ink.lift(SystemClock.uptimeMillis())
        invalidate()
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
            KeyKind.PAGE, KeyKind.EMOJI, KeyKind.ENTER -> {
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
        private const val LONG_PRESS_MS = 330L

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
        /** Lo que baja la coma para dejar sitio a la carita. */
        private const val LOW = 0.085f
        private val SETTLE = PathInterpolator(0.2f, 0.9f, 0.25f, 1f)

        /** Mayúscula de una tecla; la ß y los ordinales se quedan como están. */
        fun upper(text: String): String = text.uppercase().takeIf { it.length == text.length } ?: text
    }
}
