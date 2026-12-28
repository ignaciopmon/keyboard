package io.github.ignaciopmon.meaculpa.ime

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.app.Ui
import io.github.ignaciopmon.meaculpa.core.Graphemes
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** La lista de idiomas se abre en el sitio de las teclas; con null, se cierra. */
typealias OpenPanel = (Panel?) -> Unit

/**
 * La barra de traducir mientras se escribe: arriba los idiomas, debajo la frase original y, si hace
 * falta bajar un idioma, el aviso. Lo que hace está en [Interpreter]; esto solo lo enseña.
 */
@SuppressLint("ViewConstructor")
class TranslateBar(context: Context, private val desk: Desk, private val interpreter: Interpreter, private val open: OpenPanel) : ViewGroup(context) {
    private val ui = Ui(context, desk.palette)
    private val palette = desk.palette
    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = (value * density).toInt()

    private val back = round(R.drawable.ic_back, R.string.translate_close, palette.text, palette.key) { interpreter.close() }
    private val swap = round(R.drawable.ic_swap, R.string.translate_swap, palette.text, 0) { interpreter.swap() }
    private val from = pill { choose(true) }
    private val to = pill { choose(false) }
    private val phrase = PhraseView(context, desk, interpreter)
    private val note = NoteView(ui, desk, interpreter)
    private var panel: LanguagePanel? = null
    /** Se avisa de los toques en la barra: puede haber una letra a medias bajo otro dedo. */
    var onTouched: () -> Unit = {}

    init {
        setBackgroundColor(palette.background)
        for (view in listOf(back, from, swap, to, phrase, note)) addView(view)
        refresh()
    }

    private fun tap(view: View) { if (desk.settings.vibrate) view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }

    private fun round(icon: Int, label: Int, ink: Int, fill: Int, run: () -> Unit) = ImageView(context).apply {
        setImageResource(icon)
        setColorFilter(ink)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val inset = dp((34f - if (fill == 0) 21f else 24f) / 2)
        setPadding(inset, inset, inset, inset)
        background = RippleDrawable(ColorStateList.valueOf(alpha(ink, 0.16f)), ui.rounded(fill, 17), ui.rounded(-1, 17))
        contentDescription = context.getString(label)
        setOnClickListener { tap(this); run() }
    }

    private fun pill(run: () -> Unit) = ui.text("", 14f, medium = true).apply {
        gravity = Gravity.CENTER
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
        background = RippleDrawable(ColorStateList.valueOf(alpha(palette.text, 0.16f)), ui.rounded(palette.key, 17), ui.rounded(-1, 17))
        setOnClickListener { tap(this); run() }
    }

    private fun choose(source: Boolean) {
        val same = panel?.takeIf { it.isOpen && it.source == source }
        panel = if (same != null) null else LanguagePanel(ui, desk, interpreter, source, open)
        open(panel)
    }

    fun refresh() {
        val names = interpreter.languages.associate { it.code to it.name }
        from.text = names[interpreter.from] ?: interpreter.from
        to.text = names[interpreter.to] ?: interpreter.to
        from.contentDescription = "${context.getString(R.string.translate_from)}: ${from.text}"
        to.contentDescription = "${context.getString(R.string.translate_to)}: ${to.text}"
        phrase.refresh()
        note.refresh()
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) onTouched()
        return false
    }

    // --- Medidas, tomadas de Gboard -----------------------------------------------------------------

    private val single = dp(34f)

    /** En horizontal la frase va al lado de los idiomas: no hay alto que gastar. */
    private fun inline(width: Int) = width >= dp(560f)

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        val inline = inline(width)
        fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
        back.measure(exactly(single), exactly(single))
        swap.measure(exactly(single), exactly(single))
        measureNames(width, inline, exactly(single))
        phrase.measure(exactly(width - dp(6.4f) - if (inline) phraseLeft() else dp(6.4f)), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        note.measure(exactly(width), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val rows = if (inline) dp(6.5f) + phrase.measuredHeight else dp(FIELD_TOP) + phrase.measuredHeight
        setMeasuredDimension(width, rows + dp(3.4f) + if (note.visibility == GONE) 0 else note.measuredHeight)
    }

    private var gap = 0

    /** A una mano o flotando, antes de cortar el nombre de un idioma se gasta el aire que tiene alrededor. */
    private fun measureNames(width: Int, inline: Boolean, high: Int) {
        val pills = listOf(from, to)
        val names = pills.sumOf { it.paint.measureText(it.text.toString()).toInt() + 1 }
        var room = (if (inline) dp(330f) else width) - 2 * dp(46f)
        val tight = !inline && names + 4 * dp(15.5f) + dp(GAP) > room
        if (tight) room = width - dp(46f) - dp(6.4f)
        gap = dp(if (tight) 36f else GAP)
        room = max(0, room - gap)
        val pad = dp(if (tight) 8f else 15.5f)
        for (pill in pills) {
            pill.setPadding(pad, 0, pad, 0)
            pill.measure(MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST), high)
        }
        // Si aun así no caben, el corto le cede al largo lo que le sobra.
        val (a, b) = pills.map { it.measuredWidth }
        from.measure(MeasureSpec.makeMeasureSpec(max(room / 2, room - b), MeasureSpec.AT_MOST), high)
        to.measure(MeasureSpec.makeMeasureSpec(max(room / 2, room - a), MeasureSpec.AT_MOST), high)
    }

    private fun phraseLeft() = dp(46f) + from.measuredWidth + gap + to.measuredWidth + dp(10f)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        val inline = inline(width)
        val center = if (inline) dp(6.5f) + single / 2 else dp(28f)
        fun put(view: View, x: Int, y: Int) = view.layout(x, y, x + view.measuredWidth, y + view.measuredHeight)
        val top = center - single / 2
        put(back, dp(22.8f) - single / 2, top)
        val group = from.measuredWidth + gap + to.measuredWidth
        val x = if (inline) dp(46f) else max(dp(46f), (width - group) / 2)
        put(from, x, top)
        put(swap, x + from.measuredWidth + (gap - single) / 2, top)
        put(to, x + from.measuredWidth + gap, top)
        if (inline) put(phrase, phraseLeft(), top) else put(phrase, dp(6.4f), dp(FIELD_TOP))
        put(note, 0, phrase.bottom + dp(3.4f))
    }

    private companion object {
        const val GAP = 45.5f
        const val FIELD_TOP = 56.7f
    }
}

/**
 * La frase original, con su cursor. No es un EditText porque pediría el foco, que es de la app.
 * Crece hasta dos líneas y a partir de ahí se desplaza.
 */
@SuppressLint("ViewConstructor")
private class PhraseView(context: Context, private val desk: Desk, private val interpreter: Interpreter) : View(context) {
    private val palette = desk.palette
    private val painter = KeyboardPainter(context, palette)
    private val density = resources.displayMetrics.density
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = painter.regular
        textSize = 14f * resources.displayMetrics.scaledDensity
        color = palette.text
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.3f * density
        color = palette.accent
    }
    private val field get() = interpreter.field
    private val hint = context.getString(R.string.translate_hint)
    private var lines: StaticLayout? = null
    private var scroll = 0
    private var changedAt = 0L
    private var seen: Any? = null
    private var clearing = false

    private val padding = 15.6f * density
    private val end = 36f * density
    private fun room(width: Int) = max(1, (width - padding - end).toInt())

    private fun layout(width: Int): StaticLayout {
        val text = field.text
        lines?.takeIf { it.text.toString() == text && it.width == room(width) }?.let { return it }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, room(width))
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).setIncludePad(false).build().also { lines = it }
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        setMeasuredDimension(width, tall(layout(width)))
    }

    private fun tall(layout: StaticLayout) =
        (34f * density).toInt() + if (layout.lineCount > 1) layout.getLineBottom(1) - layout.getLineBottom(0) else 0

    /** Lo que queda libre encima del texto cuando es una sola línea. */
    private fun top(layout: StaticLayout) = ((34f * density - layout.getLineBottom(0)) / 2).toInt()

    fun refresh() {
        val now = field.text to field.cursor
        if (now != seen) {
            seen = now
            changedAt = SystemClock.uptimeMillis()
            if (width > 0) {
                val layout = layout(width)
                if (tall(layout) != height) requestLayout()
                // El cursor, siempre a la vista.
                val line = layout.getLineForOffset(field.cursor)
                val visible = min(2, layout.lineCount)
                val first = layout.getLineForVertical(scroll)
                scroll = layout.getLineTop(first.coerceIn(line - visible + 1, line).coerceIn(0, max(0, layout.lineCount - visible)))
            }
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        val inset = stroke.strokeWidth / 2
        val box = RectF(inset, inset, width - inset, h - inset)
        painter.bubble(canvas, box, 17f * density, palette.key, false)
        canvas.drawRoundRect(box, 17f * density, 17f * density, stroke)

        val layout = layout(width)
        val empty = field.text.isEmpty()
        if (empty) {
            val baseline = top(layout) + layout.getLineBaseline(0).toFloat()
            paint.color = alpha(palette.text, 0.62f)
            canvas.drawText(TextUtils.ellipsize(hint, paint, width - 2 * padding, TextUtils.TruncateAt.END).toString(), padding, baseline, paint)
            paint.color = palette.text
            val credit = context.getString(R.string.translate_credit_short)
            val size = 11f * density
            val wide = painter.measure(credit, size)
            if (padding + paint.measureText(hint) + 12 * density + wide < width - 14 * density) {
                painter.text(canvas, credit, width - 14 * density - wide / 2, h / 2, size, alpha(palette.muted, 0.8f))
            }
        } else {
            canvas.save()
            // Desplazado, que no asome un trozo de la línea de arriba.
            canvas.clipRect(0f, top(layout).toFloat(), width.toFloat(), h - top(layout))
            canvas.translate(padding, (top(layout) - scroll).toFloat())
            layout.draw(canvas)
            canvas.restore()
            if (clearing) painter.dot(canvas, width - 18f * density, 17f * density, 13f * density, palette.keyPressed)
            painter.icon(canvas, R.drawable.ic_close, width - 18f * density, 17f * density, 18f * density, palette.muted)
        }

        val age = (SystemClock.uptimeMillis() - changedAt) % (2 * BLINK)
        if (age < BLINK) {
            val line = layout.getLineForOffset(field.cursor)
            val x = padding + layout.getPrimaryHorizontal(field.cursor)
            val y = (top(layout) - scroll).toFloat()
            painter.line(canvas, x, y + layout.getLineTop(line) + density, x, y + layout.getLineBottom(line) - density, 1.8f * density, palette.accent)
        }
        postInvalidateDelayed(BLINK - age % BLINK + 1)
    }

    // --- Tocar ---------------------------------------------------------------------------------------

    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var scrolling = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val layout = layout(width)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x; downY = event.y; lastY = event.y
                scrolling = false
                clearing = field.text.isNotEmpty() && event.x > width - end
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val hidden = layout.height + 2 * top(layout) - height
                if (!clearing && hidden > 0 && (scrolling || abs(event.y - downY) > slop)) {
                    scrolling = true
                    scroll = (scroll + lastY - event.y).toInt().coerceIn(0, hidden)
                    invalidate()
                }
                lastY = event.y
            }
            MotionEvent.ACTION_UP -> {
                if (clearing) {
                    if (event.x > width - end * 1.5f) {
                        if (desk.settings.vibrate) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        interpreter.clear()
                    }
                } else if (!scrolling) {
                    val line = layout.getLineForVertical((event.y - top(layout) + scroll).toInt())
                    interpreter.moveTo(whole(layout.getOffsetForHorizontal(line, event.x - padding)))
                    performClick()
                }
                clearing = false
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { clearing = false; invalidate() }
        }
        return true
    }

    /** El sitio más cercano a [offset] que no parte un emoji por la mitad. */
    private fun whole(offset: Int): Int {
        var at = 0
        while (at < offset) {
            val next = at + Graphemes.first(field.text.substring(at))
            if (next > offset) return if (next - offset < offset - at) next else at
            at = next
        }
        return at
    }

    // --- Para quien no ve la pantalla -----------------------------------------------------------------

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.text = field.text.ifEmpty { hint }
        info.hintText = hint
        info.isShowingHintText = field.text.isEmpty()
        if (field.text.isNotEmpty()) info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, context.getString(R.string.translate_clear)))
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        if (action == AccessibilityNodeInfo.ACTION_DISMISS && field.text.isNotEmpty()) { interpreter.clear(); return true }
        return super.performAccessibilityAction(action, arguments)
    }

    private companion object { const val BLINK = 530L }
}

/** El aviso de que falta un idioma, cómo va su descarga o qué ha fallado. */
@SuppressLint("ViewConstructor")
private class NoteView(private val ui: Ui, private val desk: Desk, private val interpreter: Interpreter) : ViewGroup(ui.context) {
    /** Sin tope de líneas: lo que se cortaría es cuánto se va a gastar. */
    private val text = ui.text("", 13.5f, desk.palette.text)
    private val second = button(false)
    private val main = button(true)
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = ui.dp(3).toFloat(); strokeCap = Paint.Cap.ROUND }
    /** De 0 a 1; negativo si no hay nada que medir. */
    private var progress = -1f
    private val poll = Runnable { refresh() }

    init {
        setPadding(ui.dp(22), ui.dp(5), ui.dp(6.4f), ui.dp(7))
        setWillNotDraw(false)
        for (view in listOf(text, second, main)) addView(view)
    }

    /** Los botones no dejan sitio para el texto, así que van debajo. */
    private var below = false

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        val room = width - paddingLeft - paddingRight
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        var left = room
        for (button in listOf(main, second)) if (button.visibility != GONE) {
            button.measure(MeasureSpec.makeMeasureSpec(max(0, left), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(ui.dp(34), MeasureSpec.EXACTLY))
            left -= button.measuredWidth + ui.dp(6)
        }
        text.measure(MeasureSpec.makeMeasureSpec(max(0, left), MeasureSpec.EXACTLY), free)
        // Por la altura: al repetir una medida Android la recuerda, pero las líneas del texto son las de la última.
        below = left < room && text.measuredHeight > (LINES + 0.5f) * text.lineHeight
        if (below) text.measure(MeasureSpec.makeMeasureSpec(room, MeasureSpec.EXACTLY), free)
        val content = if (below) text.measuredHeight + ui.dp(40) else text.measuredHeight
        setMeasuredDimension(width, max(ui.dp(48), content + paddingTop + paddingBottom))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val inside = b - t - paddingTop - paddingBottom
        val high = if (below) paddingTop else paddingTop + (inside - text.measuredHeight) / 2
        text.layout(paddingLeft, high, paddingLeft + text.measuredWidth, high + text.measuredHeight)
        val top = if (below) b - t - paddingBottom - ui.dp(34) else paddingTop + (inside - ui.dp(34)) / 2
        var right = r - l - paddingRight
        for (button in listOf(main, second)) if (button.visibility != GONE) {
            button.layout(right - button.measuredWidth, top, right, top + ui.dp(34))
            right -= button.measuredWidth + ui.dp(6)
        }
    }

    private fun button(primary: Boolean) = ui.text("", 13.5f, medium = true).apply {
        gravity = Gravity.CENTER
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
        setPadding(ui.dp(14), 0, ui.dp(14), 0)
        val ink = if (primary) desk.palette.onAccent else desk.palette.text
        setTextColor(ink)
        background = RippleDrawable(ColorStateList.valueOf(alpha(ink, 0.16f)), ui.rounded(if (primary) desk.palette.accent else desk.palette.key, 17), ui.rounded(-1, 17))
    }

    private fun TextView.offer(label: Int?, run: () -> Unit = {}) {
        visibility = if (label == null) GONE else VISIBLE
        if (label == null) return
        setText(label)
        setOnClickListener {
            if (desk.settings.vibrate) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            run()
        }
    }

    fun refresh() {
        removeCallbacks(poll)
        progress = -1f
        val state = interpreter.state
        val names = interpreter.languages.associate { it.code to it.name.lowercase(Locale.forLanguageTag("es")) }
        // Con espacios que no se parten: van siempre en la misma línea.
        val pair = "${names[interpreter.from]}\u00A0↔\u00A0${names[interpreter.to]}"
        val shown = when (state) {
            is Interpreter.State.Missing -> {
                val size = interpreter.size(state.models)
                val network = interpreter.network
                second.offer(R.string.translate_only_wifi.takeIf { network == Network.METERED }) { interpreter.download(true) }
                main.offer(if (network == Network.NONE) R.string.translate_retry else R.string.translate_download) {
                    // Si entretanto se ha ido el wifi, la pregunta ya es otra.
                    if (interpreter.network != network || network == Network.NONE) interpreter.retry() else interpreter.download(false)
                }
                when (network) {
                    Network.FREE -> context.getString(R.string.translate_get, pair, size)
                    Network.METERED -> context.getString(R.string.translate_get_metered, pair, size)
                    Network.NONE -> context.getString(R.string.translate_get_offline, pair, size)
                }
            }
            is Interpreter.State.Downloading -> {
                second.offer(R.string.translate_cancel) { interpreter.cancel() }
                main.offer(null)
                val done = interpreter.progress()
                progress = done ?: 0f
                postDelayed(poll, POLL)
                when {
                    done == null && state.onlyWifi -> context.getString(R.string.translate_waiting_wifi)
                    done == null -> context.getString(R.string.translate_waiting, pair)
                    done >= 1f -> context.getString(R.string.translate_installing, pair)
                    else -> context.getString(R.string.translate_downloading, pair, (done * 100).toInt())
                }
            }
            is Interpreter.State.Failed -> {
                second.offer(null)
                main.offer(R.string.translate_retry) { interpreter.retry() }
                when {
                    state.models == null -> context.getString(R.string.translate_failed)
                    state.trouble == Trouble.NETWORK -> context.getString(R.string.translate_no_network)
                    state.trouble == Trouble.SPACE -> context.getString(R.string.translate_no_space, interpreter.size(state.models) * 3)
                    else -> context.getString(R.string.translate_not_downloaded)
                }
            }
            else -> null
        }
        visibility = if (shown == null) GONE else VISIBLE
        // Lo que falta o falla se lee en voz alta; el porcentaje, no, que cambia sin parar.
        text.accessibilityLiveRegion = if (progress < 0) ACCESSIBILITY_LIVE_REGION_POLITE else ACCESSIBILITY_LIVE_REGION_NONE
        if (shown != null && text.text.toString() != shown) text.text = shown
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (progress < 0) return
        val y = height - ui.dp(4).toFloat()
        val left = ui.dp(22).toFloat()
        val right = width - ui.dp(22).toFloat()
        track.color = alpha(desk.palette.accent, 0.24f)
        canvas.drawLine(left, y, right, y, track)
        track.color = desk.palette.accent
        if (progress > 0) canvas.drawLine(left, y, left + (right - left) * progress, y, track)
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); refresh() }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(poll) }

    private companion object {
        const val POLL = 700L
        /** Con más, al lado de los botones quedaría una columna de palabras partidas. */
        const val LINES = 3
    }
}

/** Los idiomas: arriba los últimos usados y debajo, todos. */
class LanguagePanel(
    private val ui: Ui, private val desk: Desk, private val interpreter: Interpreter,
    val source: Boolean, private val open: OpenPanel,
) : Panel {
    override val coversStrip = true
    var isOpen = false; private set
    override fun onOpen() { isOpen = true }
    override fun onClose() { isOpen = false }

    private val palette = desk.palette
    private fun tap(view: View) { if (desk.settings.vibrate) view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }

    private val list = ui.column().apply { setPadding(ui.dp(10), 0, ui.dp(10), ui.dp(10)) }

    override val view: View = ui.column().apply {
        setBackgroundColor(palette.background)
        // Las teclas de debajo siguen ahí: que no reciban los toques.
        isClickable = true
        addView(header(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(47)))
        addView(ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(ui.dp(16))
            addView(list)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    init {
        fill()
    }

    private fun header() = android.widget.FrameLayout(ui.context).apply {
        val back = ImageView(context).apply {
            setImageResource(R.drawable.ic_back)
            setColorFilter(palette.onAccent)
            setPadding(ui.dp(5), ui.dp(5), ui.dp(5), ui.dp(5))
            background = RippleDrawable(ColorStateList.valueOf(alpha(palette.onAccent, 0.16f)), ui.rounded(palette.accent, 17), ui.rounded(-1, 17))
            contentDescription = context.getString(R.string.translate_back)
            setOnClickListener { tap(this); open(null) }
        }
        addView(back, android.widget.FrameLayout.LayoutParams(ui.dp(34), ui.dp(34)).apply { leftMargin = ui.dp(5.8f); topMargin = ui.dp(6.3f) })
        addView(ui.text(context.getString(if (source) R.string.translate_from else R.string.translate_to), 18f).apply { gravity = Gravity.CENTER },
            android.widget.FrameLayout.LayoutParams(-1, -1))
    }

    private fun fill() {
        val chosen = if (source) interpreter.from else interpreter.to
        val names = interpreter.languages.associateBy { it.code }
        val recent = (listOf(chosen) + (interpreter.recent - chosen)).mapNotNull { names[it] }
        val rows = HashMap<String, MutableList<View>>()
        fun row(language: Language) = list.addView(row(language, language.code == chosen).also { rows.getOrPut(language.code) { ArrayList() } += it })
        recent.forEach(::row)
        list.addView(View(ui.context).apply { background = ui.rounded(palette.accent, 1) },
            LinearLayout.LayoutParams(ui.dp(122), ui.dp(1.6f)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = ui.dp(14); bottomMargin = ui.dp(14) })
        interpreter.languages.forEach(::row)
        list.addView(ui.text(ui.context.getString(R.string.translate_credit), 12f, palette.muted).apply { gravity = Gravity.CENTER; setPadding(0, ui.dp(14), 0, ui.dp(8)) })
        interpreter.absent { models ->
            for (code in models) for (row in rows[code].orEmpty()) {
                (row as LinearLayout).getChildAt(2).visibility = View.VISIBLE
                row.contentDescription = ui.context.getString(R.string.translate_to_get, names.getValue(code).name)
            }
        }
    }

    private fun row(language: Language, on: Boolean) = ui.row().apply {
        val ink = if (on) palette.onTonal else palette.text
        minimumHeight = ui.dp(52)
        setPadding(ui.dp(20), 0, ui.dp(20), 0)
        background = RippleDrawable(ColorStateList.valueOf(alpha(ink, 0.14f)), ui.rounded(if (on) palette.tonal else 0, 22), ui.rounded(-1, 22))
        fun icon(id: Int, color: Int) = ImageView(context).apply { setImageResource(id); setColorFilter(color) }
        addView(icon(R.drawable.ic_check, ink).apply { visibility = if (on) View.VISIBLE else View.INVISIBLE }, LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)))
        addView(ui.text(language.name, 17f, ink), LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = ui.dp(14) })
        addView(icon(R.drawable.ic_download, palette.muted).apply { visibility = View.GONE }, LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)))
        contentDescription = language.name
        isSelected = on
        setOnClickListener { tap(this); interpreter.choose(source, language.code); open(null) }
    }
}
