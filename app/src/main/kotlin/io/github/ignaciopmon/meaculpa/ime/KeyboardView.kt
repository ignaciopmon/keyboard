package io.github.ignaciopmon.meaculpa.ime

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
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
import kotlin.math.abs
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
        var done = false
        var action: Runnable? = null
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
            val pressed = presses.values.any { it.key === painted.key && !it.done }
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
        if (press.done || key.kind != KeyKind.CHAR) return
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
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> down(id, event.getX(index), event.getY(index))
            MotionEvent.ACTION_MOVE -> for (i in 0 until event.pointerCount) {
                presses[event.getPointerId(i)]?.let { move(it, event.getX(i)) }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> presses[id]?.let {
                release(it, event.getX(index), event.getY(index))
                presses.remove(id)
            }
            MotionEvent.ACTION_CANCEL -> cancelAll()
        }
        invalidate()
        return true
    }

    private fun cancelAll() {
        presses.values.forEach { it.action?.let(::removeCallbacks) }
        presses.clear()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelAll()
        morph?.cancel()
    }

    private fun down(id: Int, px: Float, py: Float) {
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
                later(press, LONG_PRESS_MS) { openPopup(press) }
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
                KeyKind.CHAR, KeyKind.SPACE -> commit(other)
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
        if (press.done) return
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
                    if (vibrate) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    listener?.onMoveCursor(steps)
                }
            }
        }
    }

    private fun release(press: Press, px: Float, py: Float) {
        press.action?.let(::removeCallbacks)
        if (press.done) return
        val key = press.key
        when (key.kind) {
            KeyKind.CHAR, KeyKind.SPACE -> commit(press)
            KeyKind.PAGE, KeyKind.EMOJI, KeyKind.ENTER -> {
                press.done = true
                if (targetGeometry?.hitTest(painter.toUnitX(px), painter.toUnitY(py)) === key) listener?.onKey(key)
            }
            KeyKind.SHIFT -> {
                press.done = true
                // Mayúsculas mantenidas mientras se escribe: al soltar, vuelve a minúsculas.
                if (shiftHeldTyped && shift != Shift.LOCK) { shift = Shift.OFF; listener?.onShift(shift) }
            }
            KeyKind.BACKSPACE -> press.done = true
        }
    }

    private fun commit(press: Press) {
        press.action?.let(::removeCallbacks)
        press.done = true
        if (press.dragging) return
        val key = press.key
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
        private const val FOOTPRINT_MS = 420L
        private const val CONFESSION_MS = 1300L
        /** Lo que baja la coma para dejar sitio a la carita. */
        private const val LOW = 0.085f
        private val SETTLE = PathInterpolator(0.2f, 0.9f, 0.25f, 1f)

        /** Mayúscula de una tecla; la ß y los ordinales se quedan como están. */
        fun upper(text: String): String = text.uppercase().takeIf { it.length == text.length } ?: text
    }
}
