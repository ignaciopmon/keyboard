package io.github.ignaciopmon.meaculpa.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.core.LocalField
import kotlin.math.min

/**
 * Buscador de emojis: va encima de la tira mientras las teclas escriben en él, y enseña en una fila lo
 * que encuentra. No queda historial de lo buscado.
 */
@SuppressLint("ViewConstructor")
class EmojiSearchBar(context: Context, private val desk: Desk, private val listener: Listener) : LinearLayout(context) {
    interface Listener {
        fun onFound(emoji: String)
        /** El campo se ha vaciado de golpe: hay que empezar palabra. */
        fun onClearSearch()
        fun onCloseSearch()
    }

    /** Lo que se teclea mientras se busca. */
    val field = LocalField { update() }

    /** Lo que se ve ahora en la fila. */
    var results: List<String> = emptyList(); private set

    private val palette = desk.palette
    private val pieces = Pieces(context, palette)
    private val painter = KeyboardPainter(context, palette)
    private val habits = EmojiHabits(desk.settings.prefs)
    private val chosen = habits.chosen
    private var emojis: Emojis? = null

    private val entry = Entry()
    private val clear = pieces.button(R.drawable.ic_close, context.getString(R.string.voice_clear), 20, 34, palette.muted, 0).apply {
        visibility = View.INVISIBLE
        setOnClickListener { tick(); field.set(""); listener.onClearSearch() }
    }
    private val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val rowScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        isFillViewport = true
        setPadding(pieces.dp(5), 0, pieces.dp(5), 0)
        clipToPadding = false
        addView(row, LayoutParams(WRAP_CONTENT, MATCH_PARENT))
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(palette.background)
        field.capitals = false
        // Intro escribe el primero, que casi siempre es el que se busca.
        field.onEnter = { results.firstOrNull()?.let(::pick); false }
        val back = pieces.button(R.drawable.ic_back, context.getString(R.string.voice_back_emoji), 24, 34, palette.onAccent, palette.accent)
        back.setOnClickListener { tick(); listener.onCloseSearch() }
        val pill = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = pieces.shape(palette.key, 17)
            addView(entry, LayoutParams(0, MATCH_PARENT, 1f))
            addView(clear, pieces.at(34, 34))
        }
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(back, pieces.at(34, 34, left = 9.7, right = 10))
            addView(pill, LayoutParams(0, pieces.dp(34), 1f).apply { rightMargin = pieces.dp(8) })
        }, LayoutParams(MATCH_PARENT, pieces.dp(48)))
        addView(rowScroll, LayoutParams(MATCH_PARENT, pieces.dp(45)))
        Emojis.load(context) { emojis = it; update() }
    }

    private fun tick() { if (desk.settings.vibrate) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }

    private fun update() {
        entry.contentDescription = field.text.ifEmpty { context.getString(R.string.voice_search_emoji) }
        entry.invalidate()
        clear.visibility = if (field.text.isEmpty()) View.INVISIBLE else View.VISIBLE
        val source = emojis ?: return
        val found = source.find(field.text).map { chosen[it] ?: it }
        val now = if (field.text.isBlank()) (habits.recents + found).distinct().take(found.size) else found
        if (now == results && row.childCount > 0) return
        results = now
        row.removeAllViews()
        for (emoji in now) {
            val cell = pieces.text(emoji, 29.5, palette.text)
            cell.background = pieces.shape(0, 12)
            cell.setOnClickListener { pick(emoji) }
            row.addView(cell, pieces.at(44.5, 44.5))
        }
        if (now.isEmpty()) row.addView(pieces.text(context.getString(R.string.voice_nothing_found), 15, palette.muted), LayoutParams(0, MATCH_PARENT, 1f))
        rowScroll.scrollTo(0, 0)
    }

    private fun pick(emoji: String) {
        tick()
        listener.onFound(emoji)
        if (desk.remembers) habits.used(emoji)
    }

    /** El texto con su cursor; si no cabe, se ve siempre el trozo en el que se escribe. */
    private inner class Entry : View(context) {
        private val since = System.currentTimeMillis()

        override fun onDraw(canvas: Canvas) {
            val d = pieces.density
            val size = 16 * d
            val left = 36.5f * d
            val cy = height / 2f
            painter.icon(canvas, R.drawable.ic_search, 16.5f * d, cy, 24 * d, palette.muted)
            val text = field.text
            val before = painter.measure(text.substring(0, field.cursor), size)
            val shift = min(0f, width - left - 6 * d - before)
            canvas.save()
            canvas.clipRect(left - 2 * d, 0f, width.toFloat(), height.toFloat())
            val x = left + before + shift
            if (text.isEmpty()) {
                val hint = context.getString(R.string.voice_search_emoji)
                painter.text(canvas, hint, left + 3 * d + painter.measure(hint, size) / 2, cy, size, palette.muted)
            } else {
                painter.text(canvas, text, left + shift + painter.measure(text, size) / 2, cy, size, palette.text)
            }
            if ((System.currentTimeMillis() - since) / BLINK % 2 == 0L) painter.line(canvas, x + d / 2, cy - 9 * d, x + d / 2, cy + 9 * d, 1.6f * d, palette.accent)
            canvas.restore()
            postInvalidateDelayed(BLINK)
        }
    }

    private companion object { const val BLINK = 530L }
}
