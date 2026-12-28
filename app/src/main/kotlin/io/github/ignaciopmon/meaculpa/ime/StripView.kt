package io.github.ignaciopmon.meaculpa.ime

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import android.os.SystemClock
import android.os.Trace
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.AnimationUtils
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.core.Suggestions
import kotlin.math.max
import kotlin.math.min

/** Botón con texto que aparece un rato en la tira: lo recién copiado, deshacer y rehacer… */
class Chip(val icon: Int, val text: String, val run: () -> Unit)

/**
 * La tira de encima de las teclas: a la izquierda el menú, a la derecha el micrófono y en medio lo
 * que toque: sugerencias, un mensaje, fichas o los accesos elegidos.
 */
class StripView(context: Context, palette: Palette) : View(context) {
    interface Listener {
        /** Un dedo ha bajado en la tira: hay que escribir ya la letra que el otro tenga a medias. */
        fun onStripTouched()
        fun onMenu()
        fun onMic()
        fun onShortcut(shortcut: Shortcut)
        fun onPick(word: String)
        /** Palabra mantenida pulsada. */
        fun onHoldWord(word: String)
        fun onHoldShortcut(shortcut: Shortcut)
    }

    var listener: Listener? = null
    private val painter = KeyboardPainter(context, palette)
    private val density = resources.displayMetrics.density

    var suggestions = Suggestions.NONE
        set(value) {
            field = value
            val before = slots
            slots = lay(value)
            // Con cada letra llegan otras, y muchas veces son las mismas.
            if (slots != before || corrected != (value.correction != null) || content != contentNow()) refresh()
            corrected = value.correction != null
        }
    /** Las tres palabras de la tira, de izquierda a derecha. */
    private var slots: List<String?> = NOTHING
    /** La del centro es una corrección. */
    private var corrected = false
    var shortcuts: List<Shortcut> = emptyList()
        set(value) { if (field != value) { field = value; refresh() } }
    /** Fichas que sustituyen a los accesos hasta que se escriba algo. */
    var chips: List<Chip> = emptyList()
        set(value) { if (field != value) { field = value; refresh() } }
    /** Hay un panel abierto: el menú se convierte en la equis de cerrar. */
    var closing = false
        set(value) { if (field != value) { field = value; refresh() } }
    var listening = false
        set(value) { if (field != value) { field = value; invalidate() } }
    /** Accesos que ahora mismo están puestos (traducir, incógnito…). */
    var active: Set<Shortcut> = emptySet()
        set(value) { if (field != value) { field = value; invalidate() } }
    var vibrate = true

    private var message: String? = null
    private var messageUntil = 0L

    fun say(text: String, millis: Long = 3200) {
        message = text
        messageUntil = SystemClock.uptimeMillis() + millis
        refresh()
    }

    private enum class Content { ICONS, MESSAGE, CHIPS, WORDS }

    /** Lo que hay en medio, y desde cuándo: al cambiar por otra cosa entra fundiéndose. Entre palabras no, que parpadearía. */
    private var content = Content.ICONS
    private var since = 0L

    private fun contentNow() = when {
        closing -> Content.ICONS
        message != null && SystemClock.uptimeMillis() < messageUntil && suggestions.typed.length < 3 -> Content.MESSAGE
        // Al escribir se quitan, así que si las hay van por delante de las sugerencias.
        chips.isNotEmpty() -> Content.CHIPS
        suggestions.typed.isNotEmpty() || suggestions.words.isNotEmpty() -> Content.WORDS
        else -> Content.ICONS
    }

    private fun refresh() {
        turn()
        invalidate()
    }

    private fun turn() {
        val now = contentNow()
        if (now == content) return
        content = now
        since = AnimationUtils.currentAnimationTimeMillis() - (FADE_MS * GLIMPSE).toLong()
    }

    /** Qué palabra va en cada sitio. Las de los lados siguen en el que ya tenían: con el dedo de camino, cambiarlas es escribir otra. */
    private fun lay(s: Suggestions): List<String?> {
        if (s.typed.isEmpty() && s.words.isEmpty()) return NOTHING
        // En el centro, siempre lo que saldrá al pulsar espacio. Si es una corrección, a la
        // izquierda queda lo tecleado por si se prefiere tal cual.
        if (s.correction != null) return listOf(s.typed, s.correction, s.words.getOrNull(1))
        // Si aún no se ha tecleado nada, en el centro la siguiente palabra más probable.
        val next = s.typed.isEmpty()
        val a = s.words.getOrNull(if (next) 1 else 0)
        val b = s.words.getOrNull(if (next) 2 else 1)
        val swap = a != null && a == slots[2] || b != null && b == slots[0]
        return listOf(if (swap) b else a, if (next) s.words[0] else s.typed, if (swap) a else b)
    }

    /** Lo que hay en cada sitio; se recalcula al dibujar y es lo que se pulsa. */
    private class Item(val left: Float, val right: Float, val word: String? = null, val run: () -> Unit, val hold: (() -> Unit)? = null)
    private val items = ArrayList<Item>()

    private class Press(val item: Item, val x: Float) { var done = false; var action: Runnable? = null }
    private val presses = HashMap<Int, Press>()

    init {
        contentDescription = context.getString(R.string.strip)
        hasten()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), resolveSize((HEIGHT * density).toInt(), heightSpec))

    private fun isPressed(left: Float) = presses.values.any { !it.done && it.item.left == left }

    override fun onDraw(canvas: Canvas) {
        Trace.beginSection("MC tira")
        val p = painter.palette
        val cy = CENTER * density
        val end = 22.8f * density
        items.clear()

        // Menú.
        val side = 46f * density
        items += Item(0f, side, run = { listener?.onMenu() })
        if (closing) painter.dot(canvas, end, cy, 17f * density, p.accent)
        else if (isPressed(0f)) painter.dot(canvas, end, cy, 17f * density, p.keyPressed)
        painter.icon(canvas, if (closing) R.drawable.ic_close else R.drawable.ic_grid, end, cy, 23.6f * density, if (closing) p.onAccent else p.text)

        // Micrófono.
        val mic = width - side
        items += Item(mic, width.toFloat(), run = { listener?.onMic() })
        painter.dot(canvas, width - end, cy, 17f * density, if (listening) p.accent else if (isPressed(mic)) p.keyPressed else p.key)
        painter.icon(canvas, R.drawable.ic_mic, width - end, cy, 22f * density, if (listening) p.onAccent else p.text)

        val now = SystemClock.uptimeMillis()
        if (now >= messageUntil) message = null
        turn()
        val t = if (ValueAnimator.areAnimatorsEnabled()) (AnimationUtils.currentAnimationTimeMillis() - since) / FADE_MS else 1f
        val fading = t < 1f
        if (fading) canvas.saveLayerAlpha(side, 0f, mic, height.toFloat(), (255 * max(0f, t)).toInt())
        when (content) {
            Content.ICONS -> icons(canvas, cy, end)
            Content.MESSAGE -> {
                val text = message!!
                var size = 15f * density
                val room = width - 2 * side - 8 * density
                val w = painter.measure(text, size)
                if (w > room) size *= room / w
                painter.text(canvas, text, width / 2f, cy, size, p.text)
                postInvalidateDelayed(max(16, messageUntil - now + 16))
            }
            Content.CHIPS -> chips(canvas, cy, side)
            Content.WORDS -> words(canvas, side)
        }
        if (fading) {
            canvas.restore()
            postInvalidateOnAnimation()
        }
        Trace.endSection()
    }

    /** Accesos repartidos a distancias iguales entre el menú y el micrófono. */
    private fun icons(canvas: Canvas, cy: Float, end: Float) {
        val p = painter.palette
        val step = (width - 2 * end) / (shortcuts.size + 1)
        shortcuts.forEachIndexed { i, shortcut ->
            val x = end + step * (i + 1)
            val left = x - step / 2
            items += Item(left, x + step / 2, run = { listener?.onShortcut(shortcut) }, hold = { listener?.onHoldShortcut(shortcut) })
            val on = shortcut in active
            if (on || isPressed(left)) painter.dot(canvas, x, cy, 17f * density, if (on) p.tonal else p.keyPressed)
            painter.icon(canvas, shortcut.icon, x, cy, 23f * density, if (on) p.onTonal else p.text)
        }
    }

    private fun words(canvas: Canvas, side: Float) {
        val p = painter.palette
        val h = height.toFloat()
        // La del centro, un poco más ancha.
        val start = side - 3 * density
        val all = width - side + density - start
        slots.forEachIndexed { i, word ->
            val w = all * if (i == 1) 0.36f else 0.32f
            val left = start + all * (if (i == 0) 0f else if (i == 1) 0.32f else 0.68f)
            if (i > 0) painter.line(canvas, left, h / 2 - 13 * density, left, h / 2 + 11 * density, density, p.outline)
            if (word == null) return@forEachIndexed
            items += Item(left, left + w, word, { listener?.onPick(word) }, { listener?.onHoldWord(word) })
            if (isPressed(left)) {
                painter.bubble(canvas, RectF(left + 3 * density, 6 * density, left + w - 3 * density, h - 6 * density), 17 * density, p.keyPressed, false)
            }
            val strong = i == 1 && corrected
            val face = if (strong) painter.medium else painter.regular
            var size = 18f * density
            val shown = if (i == 0 && corrected) "«$word»" else word
            val need = painter.measure(shown, size, face)
            val room = w - 12 * density
            if (need > room) size *= max(0.72f, room / need)
            painter.letter(canvas, painter.fit(shown, size, room, face), left + w / 2, (CENTER - 0.6f) * density, size, p.text, face)
        }
    }

    private fun chips(canvas: Canvas, cy: Float, side: Float) {
        val p = painter.palette
        val gap = 8f * density
        val full = 14.5f * density
        val extra = 42f * density
        val needs = chips.map { painter.measure(it.text, full, painter.medium) + extra }
        // Lo que le sobra a la corta es para la larga: «No proponer «casa»» no puede perder justo la palabra.
        var free = width - 2 * side - gap * (chips.size + 1)
        val widths = FloatArray(chips.size)
        needs.indices.sortedBy(needs::get).forEachIndexed { n, i ->
            widths[i] = min(needs[i], free / (chips.size - n))
            free -= widths[i]
        }
        var x = (width - widths.sum() - gap * (chips.size - 1)) / 2
        chips.forEachIndexed { i, chip ->
            val w = widths[i]
            items += Item(x, x + w, run = chip.run)
            painter.bubble(canvas, RectF(x, cy - 17 * density, x + w, cy + 17 * density), 9 * density, if (isPressed(x)) p.keyPressed else p.key, false)
            painter.icon(canvas, chip.icon, x + 18 * density, cy, 19f * density, p.text)
            val size = full * min(1f, max(0.8f, (w - extra) / (needs[i] - extra)))
            val label = painter.fit(chip.text, size, w - extra, painter.medium)
            painter.text(canvas, label, x + 30 * density + painter.measure(label, size, painter.medium) / 2, cy, size, p.text, painter.medium)
            x += w + gap
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val index = event.actionIndex
        val id = event.getPointerId(index)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                // La palabra que se ve bajo el dedo, antes de que la letra pendiente cambie la tira.
                val x = event.getX(index)
                val item = items.lastOrNull { x >= it.left && x < it.right }
                if (item != null && vibrate) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                listener?.onStripTouched()
                if (item != null) {
                    val press = Press(item, x)
                    presses[id] = press
                    if (item.hold != null) {
                        val action = Runnable {
                            press.done = true
                            invalidate()
                            if (vibrate) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            item.hold.invoke()
                        }
                        press.action = action
                        postDelayed(action, ViewConfiguration.getLongPressTimeout().toLong())
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> presses.remove(id)?.let { press ->
                press.action?.let(::removeCallbacks)
                if (!press.done && event.getY(index) < height * 1.8f) press.item.run()
            }
            MotionEvent.ACTION_CANCEL -> release()
        }
        if (event.actionMasked != MotionEvent.ACTION_MOVE) invalidate()
        return true
    }

    private fun release() {
        presses.values.forEach { it.action?.let(::removeCallbacks) }
        presses.clear()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        release()
    }

    companion object {
        /** Medidas en dp, que también usan los paneles que la tapan. */
        const val HEIGHT = 50f
        const val CENTER = 23.7f
        private const val FADE_MS = 90f
        private val NOTHING = listOf<String?>(null, null, null)
    }
}
