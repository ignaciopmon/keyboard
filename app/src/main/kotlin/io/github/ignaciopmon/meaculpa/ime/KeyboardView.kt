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
import io.github.ignaciopmon.meaculpa.core.Suggestions
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** El teclado: tira de sugerencias arriba y teclas moldeables debajo, todo en un solo lienzo. */
class KeyboardView(context: Context, palette: Palette) : View(context) {
    interface Listener {
        /** [x] e [y] en unidades de tecla; [direct] si se eligió de la lista de variantes. */
        fun onChar(key: Key, text: String, x: Float, y: Float, direct: Boolean)
        fun onBackspace(repeating: Boolean)
        fun onDeleteWord()
        fun onShift(shift: Shift)
        fun onKey(key: Key)
        fun onPick(word: String)
        fun onSettings()
        fun onMoveCursor(by: Int)
        fun onSwitchKeyboard()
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
    var suggestions = Suggestions.NONE
        set(value) { field = value; invalidate() }
    var showStrip = true
        set(value) { if (field != value) { field = value; requestLayout() } }
    var showSettings = true
    var spaceLabel = ""
    var vibrate = true
    var footprints = true
    var heightPercent = 100
        set(value) { if (field != value) { field = value; requestLayout() } }

    /**
     * Margen inferior para la barra de navegación. Llega con la ventana ya medida, y en esa pasada
     * el sistema no la deja crecer: hay que volver a pedirlo después o las teclas saldrían aplastadas.
     */
    /** Píxeles de más por abajo; ver `MeaCulpaService.nudge`. */
    var slack = 0
        set(value) { if (field != value) { field = value; requestLayout() } }

    var bottomInset = 0
        set(value) { if (field != value) { field = value; requestLayout(); post { requestLayout() } } }

    private var message: String? = null
    private var messageUntil = 0L

    private class Footprint(val x: Float, val y: Float, val at: Long)
    private class Confession(val blame: Blame, val keyId: String, val at: Long)
    private val prints = ArrayDeque<Footprint>()
    private val confessions = ArrayDeque<Confession>()

    private class Press(val key: Key?, val x: Float, val y: Float, val px: Float, val py: Float) {
        var popup: List<String>? = null
        var popupLeft = 0f
        var selected = 0
        var repeats = 0
        var dragFrom = 0f
        var dragging = false
        var done = false
        var stripSlot = -1
        var word: String? = null
        var action: Runnable? = null
    }

    private val presses = HashMap<Int, Press>()
    private var lastShiftAt = NEVER
    private var shiftHeldTyped = false

    init {
        setBackgroundColor(palette.background)
        isHapticFeedbackEnabled = true
        contentDescription = context.getString(R.string.app_name)
    }

    // --- Medidas -----------------------------------------------------------------------

    private val stripHeight get() = if (showStrip) 44f * density else 4f * density
    private val padTop get() = 2f * density
    private val padBottom get() = 5f * density
    private val sidePad get() = 3f * density

    private fun rowHeight(): Float {
        val rows = targetGeometry?.layout?.rowCount ?: 4
        val landscape = resources.configuration.screenWidthDp > resources.configuration.screenHeightDp
        val base = if (landscape) (if (rows > 4) 34f else 40f) else (if (rows > 4) 48f else 55f)
        return base * density * heightPercent / 100f
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val rows = targetGeometry?.layout?.rowCount ?: 4
        val wanted = stripHeight + padTop + rows * rowHeight() + padBottom + bottomInset + slack
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), resolveSize(wanted.toInt(), heightSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = place()

    private fun place() {
        val geometry = shownGeometry ?: return
        if (width == 0) return
        val rows = geometry.layout.rowCount
        val space = height - stripHeight - padTop - padBottom - bottomInset - slack
        painter.place(geometry, sidePad, stripHeight + padTop, (width - 2 * sidePad) / geometry.layout.columns, space / rows)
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
        if (rowsChanged) requestLayout()
    }

    fun confess(blames: List<Blame>, text: String?) {
        val layout = targetGeometry?.layout ?: return
        val now = SystemClock.uptimeMillis()
        for (blame in blames.takeLast(3)) {
            layout.keyFor(blame.meant)?.let { confessions += Confession(blame, it.id, now) }
        }
        if (text != null) say(text)
        invalidate()
    }

    fun say(text: String, millis: Long = 3200) {
        message = text
        messageUntil = SystemClock.uptimeMillis() + millis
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
            var ink = if (painted.key.kind == KeyKind.ENTER) p.onAccent else p.text
            if (painted.key.kind == KeyKind.SHIFT && shift != Shift.OFF) color = mix(p.special, p.accent, 0.35f)
            if (pressed) color = mix(color, p.keyPressed, 0.9f)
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

        if (showStrip) strip(canvas, now)
        for (press in presses.values) overlay(canvas, press)

        if (animating) postInvalidateOnAnimation()
        else if (message != null) postInvalidateDelayed(max(16, messageUntil - now + 16))
    }

    private fun face(canvas: Canvas, painted: PaintedKey, ink: Int) {
        val key = painted.key
        val p = painter.palette
        val size = painter.labelSize
        when (key.kind) {
            KeyKind.CHAR -> {
                painter.text(canvas, cased(key.label), painted.cx, painted.cy, size, ink)
                key.hint?.let { painter.text(canvas, it, painted.hintX, painted.hintY, size * 0.38f, p.muted) }
            }
            KeyKind.SPACE -> if (key.width > 2f) {
                painter.text(canvas, spaceLabel, painted.cx, painted.cy, size * 0.52f, p.muted)
            } else {
                val w = 9f * density; val h = 4f * density; val y = painted.cy + h
                painter.line(canvas, painted.cx - w, y - h, painted.cx - w, y, 1.8f * density, ink)
                painter.line(canvas, painted.cx - w, y, painted.cx + w, y, 1.8f * density, ink)
                painter.line(canvas, painted.cx + w, y, painted.cx + w, y - h, 1.8f * density, ink)
            }
            KeyKind.SHIFT -> painter.icon(
                canvas,
                when (shift) { Shift.OFF -> R.drawable.ic_shift; Shift.ON -> R.drawable.ic_shift_on; Shift.LOCK -> R.drawable.ic_shift_lock },
                painted.cx, painted.cy, 22f * density, ink,
            )
            KeyKind.BACKSPACE -> painter.icon(canvas, R.drawable.ic_backspace, painted.cx, painted.cy, 21f * density, ink)
            KeyKind.EMOJI -> painter.icon(canvas, R.drawable.ic_emoji, painted.cx, painted.cy, 22f * density, ink)
            KeyKind.ENTER -> painter.icon(canvas, KeyboardPainter.enterIcon(enterAction), painted.cx, painted.cy, 22f * density, ink)
            KeyKind.PAGE -> painter.text(canvas, key.label, painted.cx, painted.cy, size * 0.66f, ink, KeyboardPainter.MEDIUM)
        }
    }

    private fun cased(text: String) = if (shift == Shift.OFF) text else upper(text)

    private val slots = arrayOfNulls<String>(3)

    private fun gearWidth() = if (showSettings) 46f * density else 0f

    private fun strip(canvas: Canvas, now: Long) {
        val p = painter.palette
        val h = stripHeight
        val cy = h / 2f + 1f * density
        if (showSettings) painter.icon(canvas, R.drawable.ic_settings, gearWidth() / 2f + 2 * density, cy, 21f * density, p.muted)

        val text = message
        if (text != null && now < messageUntil && suggestions.typed.length < 3) {
            slots.fill(null)
            var size = 15f * density
            val room = width - gearWidth() - 24f * density
            val w = painter.measure(text, size, KeyboardPainter.MEDIUM)
            if (w > room) size *= room / w
            painter.text(canvas, text, gearWidth() + (width - gearWidth()) / 2f, cy, size, p.blame, KeyboardPainter.MEDIUM)
            return
        }
        message = null

        val words = suggestions.words
        slots.fill(null)
        if (suggestions.typed.isEmpty()) return
        // En el centro, siempre lo que saldrá al pulsar espacio. Si es una corrección, a la
        // izquierda queda lo tecleado por si se prefiere tal cual.
        slots[1] = suggestions.correction ?: suggestions.typed
        slots[0] = if (suggestions.correction != null) suggestions.typed else words.getOrNull(0)
        slots[2] = words.getOrNull(1)
        val w = (width - gearWidth()) / 3f
        for (i in 0..2) {
            val word = slots[i] ?: continue
            val x = gearWidth() + w * (i + 0.5f)
            val strong = i == 1 && suggestions.correction != null
            if (presses.values.any { it.stripSlot == i && !it.done }) {
                painter.bubble(canvas, RectF(x - w / 2 + 3 * density, 5 * density, x + w / 2 - 3 * density, h - 3 * density), 12 * density, p.key, false)
            }
            var size = 17f * density
            val face = if (strong) KeyboardPainter.MEDIUM else KeyboardPainter.REGULAR
            val quoted = if (i == 0 && suggestions.correction != null) "«$word»" else word
            val need = painter.measure(quoted, size, face)
            if (need > w - 10 * density) size *= (w - 10 * density) / need
            painter.text(canvas, quoted, x, cy, size, if (strong) p.accent else if (i == 1) p.text else p.muted, face)
            if (i > 0 && slots[i - 1] != null) {
                painter.line(canvas, x - w / 2, h * 0.34f, x - w / 2, h * 0.72f, 1f * density, alpha(p.muted, 0.35f))
            }
        }
    }

    private fun overlay(canvas: Canvas, press: Press) {
        val key = press.key ?: return
        if (press.done || key.kind != KeyKind.CHAR) return
        val p = painter.palette
        val options = press.popup
        val cx = painter.toPxX(key.cx)
        val rowTop = painter.toPxY(key.row.toFloat())
        val h = 50f * density
        val y = max(2f * density, rowTop - h - 2f * density)
        if (options == null) {
            val w = max(painter.unitX * 1.15f, 44f * density)
            val x = min(max(cx, w / 2 + 2 * density), width - w / 2 - 2 * density)
            painter.bubble(canvas, RectF(x - w / 2, y, x + w / 2, y + h), 14f * density, p.popup)
            painter.text(canvas, cased(key.label), x, y + h / 2, 30f * density, p.text)
            return
        }
        val cell = cellWidth(options.size)
        painter.bubble(canvas, RectF(press.popupLeft - 4 * density, y, press.popupLeft + cell * options.size + 4 * density, y + h), 14f * density, p.popup)
        options.forEachIndexed { i, text ->
            val x = press.popupLeft + cell * (i + 0.5f)
            val chosen = i == press.selected
            if (chosen) painter.bubble(canvas, RectF(x - cell / 2, y + 4 * density, x + cell / 2, y + h - 4 * density), 11f * density, p.accent, false)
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
        // La palabra que se ve bajo el dedo, antes de que la letra pendiente cambie la tira.
        val inStrip = showStrip && py < stripHeight - 3f * density
        val slot = if (px < gearWidth()) GEAR else ((px - gearWidth()) / ((width - gearWidth()) / 3f)).toInt().coerceIn(0, 2)
        val word = slots.getOrNull(slot)
        // Al escribir deprisa el segundo pulgar baja antes de que suba el primero.
        for (other in presses.values) {
            if (other.done) continue
            when (other.key?.kind) {
                KeyKind.CHAR, KeyKind.SPACE -> commit(other)
                KeyKind.PAGE -> {
                    other.done = true
                    listener?.onKey(other.key)
                }
                else -> Unit
            }
        }
        if (inStrip) {
            presses[id] = Press(null, 0f, 0f, px, py).also { it.stripSlot = slot; it.word = word }
            return
        }
        val x = painter.toUnitX(px)
        val y = painter.toUnitY(py)
        onRawTap?.let {
            if (vibrate) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            prints += Footprint(x, y, SystemClock.uptimeMillis())
            it(x, y)
            return
        }
        // Después de lo anterior: el espacio pendiente puede haber devuelto el teclado a las letras.
        val key = (targetGeometry ?: return).hitTest(x, y)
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
        val key = press.key ?: return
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
        if (press.key?.kind == KeyKind.SPACE) {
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
        if (key == null) {
            press.done = true
            if (py > stripHeight * 1.8f) return
            if (press.stripSlot == GEAR) listener?.onSettings() else press.word?.let { listener?.onPick(it) }
            return
        }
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
        val key = press.key ?: return
        lastShiftAt = NEVER // Bloquear mayúsculas son dos pulsaciones seguidas, sin letras en medio.
        if (presses.values.any { it.key?.kind == KeyKind.SHIFT && !it.done }) shiftHeldTyped = true
        val chosen = press.popup?.get(press.selected)
        val text = chosen ?: key.char!!.toString()
        listener?.onChar(key, cased(text), press.x, press.y, chosen != null)
    }

    val shiftHeld get() = presses.values.any { it.key?.kind == KeyKind.SHIFT && !it.done }

    companion object {
        private const val NEVER = -10_000L
        private const val LONG_PRESS_MS = 330L
        private const val FOOTPRINT_MS = 420L
        private const val CONFESSION_MS = 1300L
        private const val GEAR = 9
        private val SETTLE = PathInterpolator(0.2f, 0.9f, 0.25f, 1f)

        /** Mayúscula de una tecla; la ß y los ordinales se quedan como están. */
        fun upper(text: String): String = text.uppercase().takeIf { it.length == text.length } ?: text
    }
}
