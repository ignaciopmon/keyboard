package io.github.ignaciopmon.meaculpa.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.app.Ui
import kotlin.math.max
import kotlin.math.min

/** El historial del portapapeles, en el sitio de la tira y las teclas. */
@SuppressLint("ViewConstructor")
class ClipboardPanel(context: Context, private val desk: Desk, private val clips: ClipStore) : FrameLayout(context), Panel {
    override val view get() = this
    override val coversStrip = true

    private val p = desk.palette
    private val ui = Ui(context, p)
    private val painter = KeyboardPainter(context, p)
    private fun dp(value: Number) = ui.dp(value)

    /** Textos elegidos con el lápiz; null si no se está eligiendo. */
    private var chosen: Set<String>? = null

    private val title = ui.text("", TITLE).apply {
        maxLines = 1
        gravity = Gravity.CENTER_VERTICAL
        // La letra queda baja dentro de su línea: así se centran las mayúsculas con los iconos.
        setPadding(0, 0, 0, dp(4))
        setAutoSizeTextTypeUniformWithConfiguration(13, TITLE.toInt(), 1, TypedValue.COMPLEX_UNIT_DIP)
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val header = ui.row()
    private val board = Board()
    private val scroll = ScrollView(context).apply {
        hasten()
        isVerticalScrollBarEnabled = false
        addView(board, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    /** Lo que se pone encima de los recortes: el menú de uno o el aviso de que está apagado. */
    private var cover: View? = null
    private val refresh = {
        chosen = chosen?.intersect(clips.clips.map { it.text }.toSet())
        fill()
    }

    init {
        setBackgroundColor(p.background)
        // Que un toque en un hueco no llegue a las teclas de debajo.
        isClickable = true
        isSoundEffectsEnabled = false
        addView(scroll, LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { topMargin = dp(HEADER) })
        addView(header, LayoutParams(MATCH_PARENT, dp(HEADER)))
    }

    override fun onOpen() {
        chosen = null
        clips.observe(refresh)
        clips.look()
        fill()
        scroll.scrollTo(0, 0)
    }

    override fun onClose() {
        clips.ignore(refresh)
        uncover()
    }

    private fun tick() { if (desk.settings.vibrate) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }

    private fun View.press(action: () -> Unit) {
        isSoundEffectsEnabled = false
        setOnClickListener { tick(); action() }
    }

    // --- Contenido --------------------------------------------------------------------------------

    private fun fill() {
        val on = desk.settings.clipboard
        uncover()
        dressHeader()
        board.removeAllViews()
        val recent = if (on) clips.recent else emptyList()
        val pinned = if (on) clips.pinned else emptyList()
        val note = context.getString(if (desk.remembers) R.string.clip_life else R.string.clip_private)
        if (recent.isNotEmpty()) section(R.string.clip_recent, note)
        recent.forEach { board.addView(card(it)) }
        if (pinned.isNotEmpty()) section(R.string.clip_pinned, note.takeIf { recent.isEmpty() && !desk.remembers })
        pinned.forEach { board.addView(card(it)) }
        if (pinned.isEmpty() && recent.size < 3) {
            section(R.string.clip_tips, note.takeIf { on && recent.isEmpty() && !desk.remembers })
            tip(R.drawable.ic_toggle_on, R.string.clip_tip_save)
            tip(R.drawable.ic_paste, R.string.clip_tip_paste)
            tip(R.drawable.ic_pin, R.string.clip_tip_pin)
            tip(R.drawable.ic_pencil, R.string.clip_tip_edit)
        }
        board.alpha = if (on) 1f else 0.4f
        board.importantForAccessibility = if (on) IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (!on) offer()
    }

    private fun section(name: Int, note: String?) = board.addView(ui.row().apply {
        setPadding(dp(4.4), 0, dp(4.4), dp(2))
        minimumHeight = dp(27)
        addView(ui.text(context.getString(name), 12f, p.muted, medium = true).apply {
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (note != null) addView(ui.text(note, 12f, p.muted))
        tag = WIDE
    })

    private fun body(text: String, color: Int = p.text) = ui.text(text, 14f, color).apply {
        // 21 dp de línea a línea.
        setLineSpacing(1.5f * textSize - paint.getFontMetricsInt(null), 1f)
    }

    private fun card(clip: Clip) = body(clip.text.trim().head(PREVIEW)).apply {
        tag = clip
        setPadding(dp(12), dp(14), dp(12), dp(14))
        maxLines = 4
        ellipsize = TextUtils.TruncateAt.END
        isHapticFeedbackEnabled = desk.settings.vibrate
        press { if (chosen == null) desk.insert(clip.text) else choose(clip) }
        setOnLongClickListener { if (chosen == null) menu(clip) else choose(clip); true }
        mark(this)
    }

    /** Pinta una tarjeta según esté elegida o no. */
    private fun mark(card: TextView) {
        val on = chosen?.contains((card.tag as Clip).text) == true
        card.setTextColor(if (on) p.onTonal else p.text)
        card.background = pressable(if (on) p.tonal else p.key, CARD, if (on) p.accent else 0)
        card.isSelected = on
    }

    private fun tip(icon: Int, text: Int) = board.addView(ui.column().apply {
        setPadding(dp(12), dp(12), dp(12), dp(14))
        background = ui.rounded(p.key, CARD)
        addView(Round(icon, null, p.special, p.onSpecial, 15.6f, 20f), LinearLayout.LayoutParams(dp(31.2), dp(31.2)))
        addView(body(context.getString(text)), Ui.params(top = dp(11)))
    })

    private fun pressable(color: Int, radius: Float, border: Int = 0) = StateListDrawable().apply {
        fun shape(fill: Int) = ui.rounded(fill, radius).apply { if (border != 0) setStroke(dp(2), border) }
        addState(intArrayOf(android.R.attr.state_pressed), shape(p.keyPressed))
        addState(intArrayOf(), shape(color))
    }

    // --- Cabecera ---------------------------------------------------------------------------------

    private fun dressHeader() {
        val chosen = chosen
        val on = desk.settings.clipboard
        header.removeAllViews()
        if (chosen == null) {
            button(R.drawable.ic_back, R.string.clip_back, EDGE, strong = true) { desk.show(Place.KEYS) }
            title(context.getString(R.string.clip_title))
            button(if (on) R.drawable.ic_toggle_on else R.drawable.ic_toggle_off, if (on) R.string.clip_turn_off else R.string.clip_turn_on, NEXT_EDGE) { switch() }
            button(R.drawable.ic_pencil, R.string.clip_edit, EDGE, enabled = on && clips.clips.isNotEmpty()) { edit(emptySet()) }
            return
        }
        button(R.drawable.ic_close, R.string.clip_done, EDGE, strong = true) { edit(null) }
        title(if (chosen.isEmpty()) context.getString(R.string.clip_choose) else resources.getQuantityString(R.plurals.clip_chosen, chosen.size, chosen.size))
        val all = clips.clips.map { it.text }.toSet()
        button(R.drawable.ic_select_all, R.string.clip_all, MIDDLE) { edit(if (chosen == all) emptySet() else all) }
        val pinned = chosen.isNotEmpty() && clips.pinned.map { it.text }.containsAll(chosen)
        button(if (pinned) R.drawable.ic_pin_on else R.drawable.ic_pin, if (pinned) R.string.clip_unpin else R.string.clip_pin, NEXT_EDGE, enabled = chosen.isNotEmpty()) {
            if (pin(chosen, !pinned)) edit(null)
        }
        button(R.drawable.ic_delete, R.string.clip_delete, EDGE, enabled = chosen.isNotEmpty()) { clips.delete(chosen); edit(null) }
    }

    private fun title(text: String) {
        title.text = text
        header.addView(title, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { leftMargin = dp(6.4); rightMargin = dp(4) })
    }

    private fun button(icon: Int, label: Int, width: Float, strong: Boolean = false, enabled: Boolean = true, action: () -> Unit) {
        val ink = if (strong) p.onAccent else if (enabled) p.text else alpha(p.muted, 0.5f)
        val round = Round(icon, context.getString(label), if (strong) p.accent else if (enabled) p.key else 0, ink, 17f, 23f)
        round.press(action)
        round.isEnabled = enabled
        header.addView(round, LinearLayout.LayoutParams(dp(width), MATCH_PARENT))
    }

    /** Un icono en su círculo, centrado a la altura de los de la tira. */
    private inner class Round(
        private val icon: Int, label: String?, private val fill: Int, private val ink: Int,
        private val radius: Float, private val size: Float,
    ) : View(context) {
        init { contentDescription = label }

        override fun onDraw(canvas: Canvas) {
            val d = resources.displayMetrics.density
            // Los de los lados tienen el centro a 22,8 dp del borde; los de en medio, en su mitad.
            val y = if (height > 40 * d) CENTER * d else height / 2f
            painter.dot(canvas, width / 2f, y, radius * d, if (isPressed && fill == p.key) p.keyPressed else fill)
            painter.icon(canvas, icon, width / 2f, y, size * d, ink)
        }

        override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }
        override fun getAccessibilityClassName() = "android.widget.Button"
    }

    // --- Acciones ---------------------------------------------------------------------------------

    private fun switch() {
        desk.settings.clipboard = !desk.settings.clipboard
        fill()
    }

    private fun edit(texts: Set<String>?) {
        chosen = texts
        dressHeader()
        for (i in 0 until board.childCount) board.getChildAt(i).let { if (it.tag is Clip) mark(it as TextView) }
    }

    private fun choose(clip: Clip) = edit(chosen!!.let { if (clip.text in it) it - clip.text else it + clip.text })

    private fun pin(texts: Set<String>, on: Boolean) = clips.pin(texts, on).also { fits ->
        if (!fits) {
            title.text = context.getString(R.string.clip_full, ClipStore.LIMIT)
            postDelayed({ dressHeader() }, 2500)
        }
    }

    // --- Encima de los recortes -------------------------------------------------------------------

    private fun cover(view: View, params: LayoutParams) {
        uncover()
        cover = view
        addView(view, params)
        view.alpha = 0f
        view.animate().alpha(1f).setDuration(120)
    }

    private fun uncover() {
        cover?.let { it.animate().cancel(); removeView(it) }
        cover = null
        scroll.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
        header.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }

    /** Icono a la izquierda del texto, a la altura de sus mayúsculas. */
    private fun TextView.icon(id: Int, color: Int, size: Int, gap: Int) {
        val drawable = context.getDrawable(id)!!.mutate()
        drawable.setTint(color)
        drawable.setBounds(0, dp(1.5), dp(size), dp(size + 1.5))
        setCompoundDrawables(drawable, null, null, null)
        compoundDrawablePadding = dp(gap)
    }

    /** El recorte más grande y, al lado, lo que se puede hacer con él. */
    private fun menu(clip: Clip) {
        val panel = this
        val tall = min(dp(55), (height - dp(20)) / 3)
        val list = ui.column().apply {
            background = ui.rounded(p.popup, 12)
            clipToOutline = true
        }
        fun item(icon: Int, label: Int, action: () -> Unit) {
            if (list.childCount > 0) list.addView(View(context).apply { setBackgroundColor(p.background) }, LinearLayout.LayoutParams(MATCH_PARENT, dp(1)))
            list.addView(ui.text(context.getString(label), 14f, medium = true).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), 0, dp(12), dp(3))
                icon(icon, p.text, 22, 16)
                background = pressable(Color.TRANSPARENT, 0f)
                press { uncover(); action() }
            }, LinearLayout.LayoutParams(MATCH_PARENT, tall))
        }
        item(R.drawable.ic_paste, R.string.clip_paste) { desk.insert(clip.text) }
        val name = if (clip.pinned) R.string.clip_unpin else R.string.clip_pin
        item(if (clip.pinned) R.drawable.ic_pin_on else R.drawable.ic_pin, name) { pin(setOf(clip.text), !clip.pinned) }
        item(R.drawable.ic_delete, R.string.clip_delete) { clips.delete(setOf(clip.text)) }

        val whole = body(clip.text.trim().head(4 * PREVIEW)).apply {
            setPadding(dp(12), dp(14), dp(12), dp(14))
            maxLines = ((panel.height - dp(48)) / (1.5f * textSize).toInt()).coerceIn(2, 10)
            ellipsize = TextUtils.TruncateAt.END
            background = ui.rounded(p.key, CARD)
        }
        val row = LinearLayout(context).apply {
            isBaselineAligned = false
            addView(whole, LinearLayout.LayoutParams(min(board.column, panel.width - dp(MENU + 16 + 24)), WRAP_CONTENT))
            addView(list, LinearLayout.LayoutParams(dp(MENU), WRAP_CONTENT).apply { leftMargin = dp(16) })
        }
        cover(FrameLayout(context).apply {
            setBackgroundColor(alpha(p.background, 0.94f))
            press { uncover() }
            contentDescription = context.getString(R.string.clip_close)
            addView(row, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        }, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // Con un lector de pantalla, solo se debe poder llegar al menú.
        scroll.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        header.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    /** Está apagado: qué es y cómo encenderlo, con un pico que señala el interruptor. */
    private fun offer() {
        val ink = p.onTonal
        val balloon = object : LinearLayout(context) {
            private val path = Path()
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.tonal }

            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                val top = dp(BEAK).toFloat()
                val x = w - dp(EDGE + NEXT_EDGE / 2 - SIDE).toFloat()
                path.rewind()
                path.addRoundRect(RectF(0f, top, w.toFloat(), h.toFloat()), dp(22).toFloat(), dp(22).toFloat(), Path.Direction.CW)
                path.moveTo(x - dp(10), top); path.lineTo(x, 0f); path.lineTo(x + dp(10), top); path.close()
            }

            override fun onDraw(canvas: Canvas) = canvas.drawPath(path, paint)
        }.apply {
            // Si hay sitio, el botón va al lado, como en las pantallas anchas de Gboard.
            val wide = this@ClipboardPanel.width >= dp(WIDE_SCREEN)
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = if (wide) Gravity.CENTER_VERTICAL else Gravity.END
            isBaselineAligned = false
            setWillNotDraw(false)
            setPadding(dp(20), dp(BEAK + 18), dp(20), dp(18))
            // Flotando o con el teclado bajo no cabe todo: se desplaza el texto, y el botón está siempre a la vista.
            addView(ScrollView(context).apply {
                isVerticalScrollBarEnabled = false
                isVerticalFadingEdgeEnabled = true
                addView(ui.column().apply {
                    addView(ui.text(context.getString(R.string.clip_off_title), 17f, ink, medium = true).apply { icon(R.drawable.ic_clipboard, ink, 23, 10) })
                    addView(body(context.getString(R.string.clip_off_text), ink), Ui.params(top = dp(8)))
                })
            }, if (wide) LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) else LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(ui.text(context.getString(R.string.clip_turn_on), 14f, p.onAccent, medium = true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(24), 0, dp(24), dp(2))
                background = pressable(p.accent, 17f)
                press { switch() }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, dp(34)).apply { if (wide) leftMargin = dp(24) else topMargin = dp(14) })
       }
        cover(balloon, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(HEADER - 2.5f); leftMargin = dp(SIDE); rightMargin = dp(SIDE) })
    }

    /** Tarjetas en columnas, cada una bajo la que acabe antes; los títulos ocupan todo el ancho. */
    private inner class Board : ViewGroup(context) {
        var column = 0
            private set

        init { setPadding(dp(SIDE), 0, dp(SIDE), dp(8)) }

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val room = MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight
            val gap = dp(8)
            val tall = IntArray(max(2, (room + gap) / dp(MIN_COLUMN)))
            column = (room - gap * (tall.size - 1)) / tall.size
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                val wide = child.tag == WIDE
                child.measure(MeasureSpec.makeMeasureSpec(if (wide) room else column, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                val c = if (wide) 0 else tall.indices.minBy { tall[it] }
                val y = if (wide) tall.max() else tall[c]
                val at = child.layoutParams as MarginLayoutParams
                at.leftMargin = paddingLeft + c * (column + gap)
                at.topMargin = y
                if (wide) tall.fill(y + child.measuredHeight) else tall[c] = y + child.measuredHeight + gap
            }
            setMeasuredDimension(MeasureSpec.getSize(widthSpec), tall.max() + paddingBottom)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            for (i in 0 until childCount) getChildAt(i).let {
                val at = it.layoutParams as MarginLayoutParams
                it.layout(at.leftMargin, at.topMargin, at.leftMargin + it.measuredWidth, at.topMargin + it.measuredHeight)
            }
        }

        override fun generateDefaultLayoutParams() = MarginLayoutParams(WRAP_CONTENT, WRAP_CONTENT)
        override fun generateLayoutParams(params: ViewGroup.LayoutParams) = MarginLayoutParams(params)
        override fun checkLayoutParams(params: ViewGroup.LayoutParams) = params is MarginLayoutParams
    }

    /** Medidas en dp, tomadas de capturas de Gboard. */
    private companion object {
        const val TITLE = 21f
        const val HEADER = 47f
        const val CENTER = 23.3f
        const val SIDE = 5.8f
        const val CARD = 11f
        const val MENU = 148
        const val BEAK = 8.4f
        /** Anchos de los botones de la cabecera: el del borde tiene el centro a 22,8 y los demás van cada 50. */
        const val EDGE = 45.6f
        const val NEXT_EDGE = 54.4f
        const val MIDDLE = 45.6f
        const val MIN_COLUMN = 190f
        const val WIDE_SCREEN = 560
        /** Con cuatro líneas no se ven más letras que estas. */
        const val PREVIEW = 300
        const val WIDE = "wide"
    }
}
