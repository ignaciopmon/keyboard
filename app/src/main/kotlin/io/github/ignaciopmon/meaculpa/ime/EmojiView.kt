package io.github.ignaciopmon.meaculpa.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.OverScroller
import io.github.ignaciopmon.meaculpa.R
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

/** Panel de emojis: recientes y todas las categorías en una lista continua. */
class EmojiView(context: Context, palette: Palette, private val settings: Settings) : View(context) {
    interface Listener {
        fun onEmoji(emoji: String)
        fun onBackspace(repeating: Boolean)
        fun onLetters()
    }

    var listener: Listener? = null
    private val painter = KeyboardPainter(context, palette)
    private val density = resources.displayMetrics.density
    private var recents = settings.prefs.getString("emoji", "")!!.split(' ').filter { it.isNotEmpty() }
    private var sections: List<List<String>> = emptyList()
    private val scroller = OverScroller(context)
    private var scroll = 0f
    var bottomInset = 0
        set(value) { field = value; invalidate() }

    private val barHeight get() = 48f * density
    private val columns get() = max(6, (width / (44f * density)).toInt())
    private val cell get() = width / columns.toFloat()
    private val rowHeight get() = 46f * density
    private val gap get() = 14f * density
    private val viewport get() = height - barHeight - bottomInset
    private var pressedEmoji: Pair<Int, Int>? = null

    init {
        setBackgroundColor(palette.background)
        contentDescription = context.getString(R.string.emoji_panel)
        val app = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        thread(name = "emoji") {
            val list = catalogue(app)
            main.post { sections = list; invalidate() }
        }
    }

    /** Al volver a abrirlo se empieza por los recientes. */
    fun open() {
        scroller.forceFinished(true)
        scroll = 0f
        recents = settings.prefs.getString("emoji", "")!!.split(' ').filter { it.isNotEmpty() }
        invalidate()
    }

    private fun all() = if (recents.isEmpty()) sections else listOf(recents) + sections
    private fun rows(section: List<String>) = (section.size + columns - 1) / columns

    private fun sectionTop(index: Int): Float {
        var y = 6f * density
        all().take(index).forEach { y += rows(it) * rowHeight + gap }
        return y
    }

    private fun maxScroll() = max(0f, sectionTop(all().size) - viewport)

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scroll = scroller.currY.toFloat().coerceIn(0f, maxScroll())
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val p = painter.palette
        canvas.save()
        canvas.clipRect(0f, 0f, width.toFloat(), viewport)
        var y = 6f * density - scroll
        var current = 0
        all().forEachIndexed { s, section ->
            if (y <= gap * 2) current = s
            val h = rows(section) * rowHeight
            if (y + h > 0 && y < viewport) {
                val from = max(0, (-y / rowHeight).toInt())
                val to = min(rows(section) - 1, ((viewport - y) / rowHeight).toInt())
                for (r in from..to) for (c in 0 until columns) {
                    val i = r * columns + c
                    if (i >= section.size) break
                    val cx = cell * (c + 0.5f)
                    val cy = y + rowHeight * (r + 0.5f)
                    if (pressedEmoji == s to i) painter.dot(canvas, cx, cy, 21f * density, p.keyPressed)
                    painter.text(canvas, section[i], cx, cy, 27f * density, p.text)
                }
            }
            y += h + gap
            if (y < viewport) painter.line(canvas, 16 * density, y - gap / 2, width - 16 * density, y - gap / 2, density, alpha(p.muted, 0.18f))
        }
        canvas.restore()
        bar(canvas, current)
    }

    private fun bar(canvas: Canvas, current: Int) {
        val p = painter.palette
        val cy = viewport + barHeight / 2
        val side = 56f * density
        painter.text(canvas, "abc", side / 2, cy, 16f * density, p.text, KeyboardPainter.MEDIUM)
        painter.icon(canvas, R.drawable.ic_backspace, width - side / 2, cy, 21f * density, p.text)
        val list = all()
        val w = (width - 2 * side) / max(1, list.size)
        list.forEachIndexed { i, section ->
            val x = side + w * (i + 0.5f)
            val icon = if (i == 0 && recents.isNotEmpty()) "🕘" else section.first()
            if (i == current) painter.dot(canvas, x, cy, 16f * density, p.key)
            painter.text(canvas, icon, x, cy, 17f * density, if (i == current) p.text else alpha(p.text, 0.55f))
        }
    }

    private fun emojiAt(x: Float, y: Float): Pair<Int, Int>? {
        if (y > viewport) return null
        var top = 6f * density - scroll
        all().forEachIndexed { s, section ->
            val h = rows(section) * rowHeight
            if (y >= top && y < top + h) {
                val i = ((y - top) / rowHeight).toInt() * columns + (x / cell).toInt()
                return if (i in section.indices) s to i else null
            }
            top += h + gap
        }
        return null
    }

    private var erasing = false
    private val erase = object : Runnable {
        override fun run() {
            listener?.onBackspace(true)
            postDelayed(this, 60)
        }
    }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true)
            if (e.y > viewport && e.x > width - 56f * density) {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                listener?.onBackspace(false)
                erasing = true
                postDelayed(erase, 400)
            }
            return true
        }

        override fun onShowPress(e: MotionEvent) { pressedEmoji = emojiAt(e.x, e.y); invalidate() }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (erasing || (e1 != null && e1.y > viewport)) return true
            pressedEmoji = null
            scroll = (scroll + dy).coerceIn(0f, maxScroll())
            invalidate()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (erasing || (e1 != null && e1.y > viewport)) return true
            scroller.fling(0, scroll.toInt(), 0, -vy.toInt(), 0, 0, 0, maxScroll().toInt())
            postInvalidateOnAnimation()
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val side = 56f * density
            if (e.y > viewport) {
                if (e.x < side) listener?.onLetters()
                else if (e.x < width - side) {
                    val i = ((e.x - side) / ((width - 2 * side) / max(1, all().size))).toInt().coerceIn(0, max(0, all().size - 1))
                    val to = min(sectionTop(i) - 6f * density, maxScroll())
                    scroller.startScroll(0, scroll.toInt(), 0, (to - scroll).toInt(), 260)
                    postInvalidateOnAnimation()
                }
                return true
            }
            emojiAt(e.x, e.y)?.let { (s, i) ->
                val emoji = all()[s][i]
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                listener?.onEmoji(emoji)
                remember(emoji)
            }
            return true
        }
    })

    /** Se guarda ya, pero la lista no se reordena bajo el dedo hasta volver a abrir el panel. */
    private fun remember(emoji: String) {
        val saved = settings.prefs.getString("emoji", "")!!.split(' ').filter { it.isNotEmpty() && it != emoji }
        settings.prefs.edit().putString("emoji", (listOf(emoji) + saved).take(24).joinToString(" ")).apply()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            removeCallbacks(erase)
            erasing = false
            pressedEmoji = null
            invalidate()
        }
        gestures.onTouchEvent(event)
        return true
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(erase)
    }

    companion object {
        private var cached: List<List<String>>? = null

        /** Solo los emojis que este Android sabe dibujar. */
        @Synchronized
        private fun catalogue(context: Context): List<List<String>> = cached ?: run {
            val paint = Paint()
            context.assets.open("emoji.txt").bufferedReader().readLines()
                .map { line -> line.split(' ').filter { it.isNotEmpty() && paint.hasGlyph(it) } }
                .filter { it.isNotEmpty() }
                .also { cached = it }
        }
    }
}
