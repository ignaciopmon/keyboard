package io.github.ignaciopmon.meaculpa.ime

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.OverScroller
import android.widget.TextView
import io.github.ignaciopmon.meaculpa.R
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Las piezas de las cabeceras de emojis, con los colores del teclado y en dp: no crecen con la letra del sistema. */
internal class Pieces(val context: Context, val palette: Palette) {
    val density = context.resources.displayMetrics.density
    fun dp(value: Number) = (value.toFloat() * density).roundToInt()

    fun shape(color: Int, radius: Number, ink: Int = palette.text): Drawable {
        fun rounded(fill: Int) = GradientDrawable().apply { setColor(fill); cornerRadius = radius.toFloat() * density }
        return RippleDrawable(ColorStateList.valueOf(alpha(ink, 0.18f)), rounded(color), rounded(Color.WHITE))
    }

    /** Botón de [side] dp con el icono en el centro. */
    fun button(icon: Int, label: String, size: Number, side: Number, ink: Int, back: Int, radius: Number = side.toFloat() / 2) = ImageView(context).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(ink)
        contentDescription = label
        background = shape(back, radius, ink)
        val pad = dp((side.toFloat() - size.toFloat()) / 2)
        setPadding(0, pad, 0, pad)
    }

    fun text(value: String, size: Number, color: Int, medium: Boolean = false) = TextView(context).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, size.toFloat())
        setTextColor(color)
        typeface = Fonts.of(context).let { if (medium) it.medium else it.regular }
        gravity = Gravity.CENTER
        maxLines = 1
        includeFontPadding = false
    }

    fun at(width: Number, height: Number, left: Number = 0, right: Number = 0) = LinearLayout.LayoutParams(size(width), size(height)).apply {
        leftMargin = dp(left)
        rightMargin = dp(right)
    }

    private fun size(value: Number) = if (value.toFloat() < 0) value.toInt() else dp(value)
}

/**
 * Panel de emojis: buscador y categorías arriba, todos los emojis en una lista continua y, abajo, el
 * paso a los emoticonos, borrar y volver a las letras.
 */
@SuppressLint("ViewConstructor")
class EmojiView(context: Context, private val palette: Palette, private val settings: Settings) : FrameLayout(context) {
    interface Listener {
        fun onEmoji(emoji: String)
        fun onBackspace(repeating: Boolean)
        fun onLetters()
        fun onSearch() = Unit
    }

    var listener: Listener? = null
    /** En contraseñas y campos privados no se apunta qué emojis se usan. */
    var remembers = true
    private val habits = EmojiHabits(settings.prefs)
    private var emojis: Emojis? = null
    val isReady get() = emojis != null
    private var kaomoji = false
    /** Categoría en la que se está. */
    private var current = -1
    /** Los nombres de las que hay ahora en la cabecera: al reabrir el panel suelen ser las mismas. */
    private var tabbed = emptyList<String>()
    private var erasing: Runnable? = null

    private val pieces = Pieces(context, palette)
    private val painter = KeyboardPainter(context, palette)
    private val paper = if (palette.dark) mix(palette.background, Color.BLACK, 0.72f) else mix(palette.background, Color.WHITE, 0.6f)

    private val tabs = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val tabScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        addView(tabs, LayoutParams(WRAP_CONTENT, MATCH_PARENT))
    }
    private val searchPill = pieces.text(context.getString(R.string.voice_search_short), 16, palette.muted).apply {
        contentDescription = context.getString(R.string.voice_search_emoji)
        gravity = Gravity.CENTER_VERTICAL
        background = pieces.shape(palette.background, 17)
        val glass = context.getDrawable(R.drawable.ic_search)!!.mutate().apply { setTint(palette.muted); setBounds(0, 0, pieces.dp(24), pieces.dp(24)) }
        setCompoundDrawablesRelative(glass, null, null, null)
        compoundDrawablePadding = pieces.dp(8.5)
        setPadding(pieces.dp(4.5), 0, pieces.dp(6), 0)
        setOnClickListener { tick(); listener?.onSearch() }
    }
    private val modeButtons = ArrayList<View>()
    private val grid = Grid()
    private val flyout = Flyout()

    init {
        setBackgroundColor(paper)
        contentDescription = context.getString(R.string.emoji_panel)
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.addView(header(), LinearLayout.LayoutParams(MATCH_PARENT, pieces.dp(HEADER)))
        column.addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        column.addView(bar(), LinearLayout.LayoutParams(MATCH_PARENT, pieces.dp(BAR)))
        addView(column)
        addView(flyout)
        Emojis.load(context) { emojis = it; fill() }
    }

    // --- Cabecera y barra --------------------------------------------------------------------

    private fun header() = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        val back = pieces.button(R.drawable.ic_back, context.getString(R.string.voice_back), 24, 34, palette.onAccent, palette.accent)
        back.setOnClickListener { tick(); listener?.onLetters() }
        addView(back, pieces.at(34, 34, left = 9.7, right = 10))
        addView(searchPill, pieces.at(110, 34, right = 0.5))
        addView(tabScroll, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        tabs.setPadding(pieces.dp(9), 0, pieces.dp(6), 0)
    }

    private fun bar() = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(palette.background)
        val letters = pieces.text("ABC", 16, palette.muted).apply {
            contentDescription = context.getString(R.string.voice_letters)
            background = pieces.shape(palette.key, 19)
        }
        // Al bajar el dedo: el otro pulgar puede ir ya camino de la primera letra.
        onPress(letters) { grid.flush(); listener?.onLetters() }
        addView(letters, pieces.at(52, 38, left = 5, right = 5))
        addView(View(context).apply { setBackgroundColor(alpha(palette.muted, 0.35f)) }, pieces.at(1, 22, right = 5))
        val faces = pieces.button(R.drawable.ic_emoji, context.getString(R.string.emoji_panel), 24, 38, palette.muted, palette.key, 12)
        val smileys = pieces.text(":-)", 21, palette.muted).apply { contentDescription = context.getString(R.string.voice_kaomojis) }
        for ((button, on) in listOf(faces to false, smileys to true)) {
            modeButtons += button
            button.setOnClickListener { tick(); show(on) }
            addView(button, LinearLayout.LayoutParams(0, pieces.dp(38), 1f).apply { rightMargin = pieces.dp(5) })
        }
        val erase = pieces.button(R.drawable.ic_backspace, context.getString(R.string.voice_erase), 24, 38, palette.muted, palette.key, 19)
        onPress(erase, repeats = true) { repeating -> grid.flush(); listener?.onBackspace(repeating) }
        addView(erase, pieces.at(52, 38, right = 5))
    }

    /** Botón que actúa al tocarlo, no al soltarlo; con [repeats], una y otra vez mientras se mantiene. */
    @SuppressLint("ClickableViewAccessibility")
    private fun onPress(button: View, repeats: Boolean = false, action: (Boolean) -> Unit) {
        button.setOnClickListener { action(false) }
        button.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    button.isPressed = true
                    tick()
                    if (repeats) erasing = object : Runnable {
                        override fun run() { action(true); postDelayed(this, 60) }
                    }.also { postDelayed(it, 400) }
                    action(false)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    button.isPressed = false
                    if (repeats) stopErasing()
                }
            }
            true
        }
    }

    private fun stopErasing() {
        erasing?.let(::removeCallbacks)
        erasing = null
    }

    private fun tick(kind: Int = HapticFeedbackConstants.KEYBOARD_TAP) { if (settings.vibrate) performHapticFeedback(kind) }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopErasing()
        flyout.close()
    }

    // --- Contenido ---------------------------------------------------------------------------

    /** Al volver a abrirlo se empieza por los emojis, y por los recientes. */
    fun open() = show(false)

    private fun show(kaomoji: Boolean) {
        grid.flush()
        this.kaomoji = kaomoji
        flyout.close()
        fill()
    }

    private fun fill() {
        searchPill.visibility = if (kaomoji) GONE else VISIBLE
        modeButtons.forEachIndexed { i, button ->
            val on = (i == 1) == kaomoji
            val ink = if (on) palette.onAccent else palette.muted
            button.background = pieces.shape(if (on) palette.accent else palette.key, 12, ink)
            button.isSelected = on
            if (button is ImageView) button.imageTintList = ColorStateList.valueOf(ink) else (button as TextView).setTextColor(ink)
        }
        val source = emojis ?: return
        val recents = if (kaomoji) habits.recentKaomojis else habits.recents
        val names = resources.getStringArray(if (kaomoji) R.array.voice_kaomoji_groups else R.array.voice_emoji_groups)
        val sections = (if (kaomoji) source.kaomojis else source.groups).mapIndexed { i, list -> Section(names[i], if (kaomoji) 0 else ICONS[i], list) }
        val recent = Section(context.getString(R.string.voice_recents), R.drawable.ic_cat_recent, recents)
        grid.fill(if (recents.isEmpty()) sections else listOf(recent) + sections)
        if (grid.sections.map { it.name } != tabbed) dressTabs(recent)
        tabScroll.scrollTo(0, 0)
        highlight(0)
    }

    private fun dressTabs(recent: Section) {
        tabbed = grid.sections.map { it.name }
        tabs.removeAllViews()
        grid.sections.forEachIndexed { i, section ->
            val label = kaomoji && section !== recent
            val tab = if (label) pieces.text(section.name, 16, palette.muted).apply { setPadding(pieces.dp(8.4), 0, pieces.dp(8.4), 0) }
            else pieces.button(section.icon, section.name, 18, 34, palette.muted, 0)
            tab.setOnClickListener { tick(); grid.goTo(i) }
            tabs.addView(tab, pieces.at(if (label) WRAP_CONTENT else 34, 34, right = 0.7))
        }
        current = -1
    }

    private fun highlight(index: Int) {
        if (index == current) return
        fun paint(at: Int, on: Boolean) {
            val tab = tabs.getChildAt(at) ?: return
            val ink = if (on) palette.onTonal else palette.muted
            tab.background = pieces.shape(if (on) palette.tonal else 0, 17, ink)
            tab.isSelected = on
            if (tab is ImageView) tab.imageTintList = ColorStateList.valueOf(ink) else (tab as TextView).setTextColor(ink)
        }
        paint(current, false)
        paint(index, true)
        current = index
        // La categoría en la que se está queda siempre a la vista, con la siguiente asomando.
        val tab = tabs.getChildAt(index) ?: return
        val margin = pieces.dp(44)
        if (tab.left - margin < tabScroll.scrollX) tabScroll.smoothScrollTo(max(0, tab.left - margin), 0)
        else if (tab.right + margin > tabScroll.scrollX + tabScroll.width) tabScroll.smoothScrollTo(tab.right + margin - tabScroll.width, 0)
    }

    private fun pick(text: String) {
        tick()
        listener?.onEmoji(text)
        // Se guarda ya, pero la lista no se reordena bajo el dedo hasta volver a abrir el panel.
        if (remembers) if (kaomoji) habits.usedKaomoji(text) else habits.used(text)
    }

    private class Section(val name: String, val icon: Int, val items: List<String>)

    // --- La lista --------------------------------------------------------------------------------

    private inner class Grid : View(context) {
        var sections: List<Section> = emptyList(); private set
        private var tops = FloatArray(0)
        private var chosen: Map<String, String> = emptyMap()
        private val density = resources.displayMetrics.density
        private val scroller = OverScroller(context)
        private var scroll = 0f
        private var pressed: Pair<Int, Int>? = null
        private val fitted = HashMap<String, Float>()
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = painter.medium
            textSize = 13 * density
            letterSpacing = 0.08f
            color = alpha(palette.muted, 0.85f)
        }
        private val corner = Path()
        private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = alpha(palette.muted, 0.7f) }

        init { hasten() }

        private val side get() = (if (kaomoji) 0f else 5f) * density
        private val columns get() = max(if (kaomoji) 3 else 5, ((width - 2 * side) / ((if (kaomoji) 103f else 44.5f) * density)).roundToInt())
        private val cell get() = (width - 2 * side) / columns
        private val rowHeight get() = (if (kaomoji) 60.4f else 44.8f) * density
        /** Los emoticonos no llevan títulos: sus nombres ya se leen en la cabecera. */
        private val titleHeight get() = if (kaomoji) 0f else 25.6f * density

        private fun rows(section: Section) = (section.items.size + columns - 1) / columns

        fun fill(list: List<Section>) {
            sections = list
            chosen = habits.chosen
            scroller.forceFinished(true)
            scroll = 0f
            place()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            fitted.clear()
            place()
            scroll = scroll.coerceIn(0f, maxScroll())
        }

        private fun place() {
            tops = FloatArray(sections.size + 1)
            if (width > 0) sections.forEachIndexed { i, section -> tops[i + 1] = tops[i] + titleHeight + rows(section) * rowHeight }
            invalidate()
        }

        private fun maxScroll() = max(0f, (tops.lastOrNull() ?: 0f) + 6 * density - height)

        fun goTo(section: Int) {
            flush()
            scroller.forceFinished(true)
            scroller.startScroll(0, scroll.toInt(), 0, (min(tops[section], maxScroll()) - scroll).roundToInt(), 260)
            postInvalidateOnAnimation()
        }

        override fun computeScroll() {
            if (scroller.computeScrollOffset()) {
                scroll = scroller.currY.toFloat().coerceIn(0f, maxScroll())
                moved()
                postInvalidateOnAnimation()
            }
        }

        private fun moved() = highlight(max(0, sections.indices.lastOrNull { tops[it] <= scroll + rowHeight / 2 } ?: 0))

        private fun shown(section: Int, item: Int) = sections[section].items[item].let { if (sections[section].icon == R.drawable.ic_cat_recent) it else chosen[it] ?: it }

        private fun cellOf(section: Int, item: Int): RectF {
            val x = side + cell * (item % columns)
            val y = tops[section] + titleHeight + rowHeight * (item / columns) - scroll
            return RectF(x, y, x + cell, y + rowHeight)
        }

        override fun onDraw(canvas: Canvas) {
            for (s in sections.indices) {
                val top = tops[s] - scroll
                if (top > height || tops[s + 1] < scroll) continue
                if (titleHeight > 0) {
                    canvas.drawText(sections[s].name, 12.2f * density, top + titleHeight / 2 + titlePaint.textSize * 0.36f, titlePaint)
                }
                val from = max(0, ((-top - titleHeight) / rowHeight).toInt())
                val to = min(rows(sections[s]) - 1, ((height - top - titleHeight) / rowHeight).toInt())
                for (i in from * columns until min((to + 1) * columns, sections[s].items.size)) {
                    val box = cellOf(s, i)
                    val text = shown(s, i)
                    if (pressed == s to i) painter.bubble(canvas, box.apply { inset(density, density) }, 12 * density, alpha(palette.text, 0.12f), false)
                    painter.text(canvas, text, box.centerX(), box.centerY(), size(text), palette.text)
                    if (!kaomoji && emojis?.hasVariants(text) == true) mark(canvas, box)
                }
            }
        }

        /** Los emoticonos largos se encogen hasta caber. */
        private fun size(text: String) = if (!kaomoji) min(29.5f * density, cell * 0.68f) else fitted.getOrPut(text) {
            val size = 23f * density
            max(9 * density, size * min(1f, (cell - 10 * density) / painter.measure(text, size)))
        }

        /** Esquina que avisa de que hay variantes al mantener pulsado. */
        private fun mark(canvas: Canvas, box: RectF) {
            val x = box.centerX() + 18.5f * density
            val y = box.centerY() + 18.5f * density
            corner.rewind()
            corner.moveTo(x, y); corner.lineTo(x - 4.5f * density, y); corner.lineTo(x, y - 4.5f * density); corner.close()
            canvas.drawPath(corner, cornerPaint)
        }

        private fun itemAt(x: Float, y: Float): Pair<Int, Int>? {
            val at = y + scroll
            val s = sections.indices.firstOrNull { at >= tops[it] + titleHeight && at < tops[it + 1] } ?: return null
            if (x < side || x >= width - side) return null
            val i = ((at - tops[s] - titleHeight) / rowHeight).toInt() * columns + ((x - side) / cell).toInt()
            return if (i in sections[s].items.indices) s to i else null
        }

        /** Toque que aún puede acabar en pulsación: ni se ha movido ni frenaba la lista. */
        private var pending: Pair<Float, Float>? = null

        /** Mantener pulsado abre las variantes; en un emoji que no las tiene sigue siendo un toque. */
        private val hold = Runnable {
            val (x, y) = pending ?: return@Runnable
            val (s, i) = itemAt(x, y) ?: return@Runnable
            if (kaomoji) return@Runnable
            val rows = emojis?.variantsOf(sections[s].items[i]).orEmpty()
            if (rows.isEmpty()) return@Runnable
            pending = null
            pressed = null
            tick(HapticFeedbackConstants.LONG_PRESS)
            flyout.open(rows, cellOf(s, i).apply { offset(0f, top.toFloat()) }, shown(s, i), x to y + top)
            invalidate()
        }

        private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                val stopping = !scroller.isFinished
                scroller.forceFinished(true)
                pending = if (stopping) null else e.x to e.y
                postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                return true
            }

            override fun onShowPress(e: MotionEvent) { if (pending != null) { pressed = itemAt(e.x, e.y); invalidate() } }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                pending = null
                if (flyout.isOpen) return true
                pressed = null
                scroll = (scroll + dy).coerceIn(0f, maxScroll())
                moved()
                invalidate()
                return true
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (flyout.isOpen) return true
                scroller.fling(0, scroll.toInt(), 0, -vy.toInt(), 0, 0, 0, maxScroll().toInt())
                postInvalidateOnAnimation()
                return true
            }

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                flush()
                return true
            }
        }).apply {
            // Dos emojis seguidos no son una doble pulsación, y las variantes se abren aparte.
            setOnDoubleTapListener(null)
            setIsLongpressEnabled(false)
        }

        /** Escribe ya el emoji que está bajo el dedo: el otro pulgar ha bajado en otro sitio. */
        fun flush() {
            val (x, y) = pending ?: return
            pending = null
            itemAt(x, y)?.let { (s, i) -> pick(shown(s, i)) }
        }

        private var finger = -1
        private var downAt = 0L

        /** Se sigue solo el último dedo; al bajar el segundo, el primero ya ha elegido. */
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val index = event.actionIndex
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    if (finger >= 0) {
                        flush()
                        feed(event, MotionEvent.ACTION_CANCEL, index)
                        lift()
                    }
                    finger = event.getPointerId(index)
                    downAt = event.eventTime
                    feed(event, MotionEvent.ACTION_DOWN, index)
                }
                MotionEvent.ACTION_MOVE -> event.findPointerIndex(finger).let {
                    if (it >= 0) {
                        feed(event, MotionEvent.ACTION_MOVE, it)
                        flyout.follow(event.getX(it), event.getY(it) + top)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> if (event.getPointerId(index) == finger) {
                    feed(event, MotionEvent.ACTION_UP, index)
                    flyout.drop()
                    lift()
                }
                MotionEvent.ACTION_CANCEL -> {
                    feed(event, MotionEvent.ACTION_CANCEL, 0)
                    lift()
                }
            }
            return true
        }

        private fun feed(event: MotionEvent, action: Int, index: Int) {
            val single = MotionEvent.obtain(downAt, event.eventTime, action, event.getX(index), event.getY(index), event.metaState)
            gestures.onTouchEvent(single)
            single.recycle()
        }

        private fun lift() {
            finger = -1
            pending = null
            pressed = null
            removeCallbacks(hold)
            invalidate()
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            removeCallbacks(hold)
        }

        /** La variante recién elegida pasa a ser la que se ve en la lista. */
        fun refresh() { chosen = habits.chosen; invalidate() }
    }

    // --- Tonos de piel -----------------------------------------------------------------------------

    /**
     * Globo con las variantes de un emoji. Se elige deslizando el dedo sin levantarlo o, si se
     * levanta sin moverlo, con otro toque; tocar fuera lo cierra.
     */
    private inner class Flyout : View(context) {
        private var rows: List<List<String>> = emptyList()
        private val bubble = RectF()
        private var cell = 0f
        private var over: Pair<Int, Int>? = null
        private var current = ""
        private var start = 0f to 0f
        private var slid = false
        val isOpen get() = rows.isNotEmpty()

        init { visibility = GONE }

        fun open(rows: List<List<String>>, anchor: RectF, current: String, finger: Pair<Float, Float>) {
            val d = pieces.density
            this.rows = rows
            this.current = current
            over = null
            start = finger
            slid = false
            val columns = rows.maxOf { it.size }
            val pad = 6 * d
            val room = this@EmojiView
            cell = min(44 * d, min((room.width - 4 * pad) / columns, (room.height - 4 * pad) / rows.size))
            val w = cell * columns + 2 * pad
            val h = cell * rows.size + 2 * pad
            // Cuando ocupa todo el ancho, el redondeo puede dejar el tope una pizca por debajo del margen.
            val x = (anchor.centerX() - cell / 2 - pad).coerceIn(pad, max(pad, room.width - pad - w))
            // Encima del dedo; si no cabe, donde quepa.
            val y = (anchor.top - h - 2 * d).coerceIn(pad, max(pad, room.height - pad - h))
            bubble.set(x, y, x + w, y + h)
            visibility = VISIBLE
            invalidate()
        }

        fun close() {
            rows = emptyList()
            visibility = GONE
        }

        /** El dedo que abrió el globo se mueve: hasta que no se aparta de donde estaba no elige nada. */
        fun follow(x: Float, y: Float) {
            if (!isOpen) return
            if (!slid && hypot(x - start.first, y - start.second) < 12 * pieces.density) return
            slid = true
            hover(x, y)
        }

        fun drop() {
            if (isOpen && slid) finish()
        }

        private fun hover(x: Float, y: Float) {
            val pad = 6 * pieces.density
            val r = floor((y - bubble.top - pad) / cell).toInt()
            val c = floor((x - bubble.left - pad) / cell).toInt()
            val now = if (rows.getOrNull(r)?.getOrNull(c).isNullOrEmpty()) null else r to c
            if (now != over) { over = now; if (now != null) tick(HapticFeedbackConstants.CLOCK_TICK); invalidate() }
        }

        private fun finish() {
            val picked = over?.let { (r, c) -> rows[r][c] }
            close()
            if (picked == null) return
            if (remembers) emojis?.let { habits.choose(it.baseOf(picked), picked) }
            grid.refresh()
            pick(picked)
        }

        override fun onDraw(canvas: Canvas) {
            val d = pieces.density
            val pad = 6 * d
            painter.bubble(canvas, bubble, 16 * d, palette.popup)
            rows.forEachIndexed { r, row ->
                row.forEachIndexed { c, emoji ->
                    val x = bubble.left + pad + cell * (c + 0.5f)
                    val y = bubble.top + pad + cell * (r + 0.5f)
                    val back = if (over == r to c) palette.accent else if (over == null && emoji == current && emoji.isNotEmpty()) palette.tonal else 0
                    if (back != 0) painter.bubble(canvas, RectF(x - cell / 2 + d, y - cell / 2 + d, x + cell / 2 - d, y + cell / 2 - d), 12 * d, back, false)
                    if (emoji.isNotEmpty()) painter.text(canvas, emoji, x, y, cell * 0.67f, palette.text)
                }
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> if (bubble.contains(event.x, event.y)) hover(event.x, event.y) else close()
                MotionEvent.ACTION_MOVE -> if (isOpen) hover(event.x, event.y)
                MotionEvent.ACTION_UP -> if (isOpen) finish()
                MotionEvent.ACTION_CANCEL -> close()
            }
            return true
        }
    }

    private companion object {
        const val HEADER = 48f
        const val BAR = 51f
        val ICONS = listOf(
            R.drawable.ic_cat_people, R.drawable.ic_cat_body, R.drawable.ic_cat_nature, R.drawable.ic_cat_food, R.drawable.ic_cat_travel,
            R.drawable.ic_cat_activity, R.drawable.ic_cat_objects, R.drawable.ic_cat_symbols, R.drawable.ic_cat_flags,
        )
    }
}

/** El panel de emojis dentro del teclado. */
class EmojiPanel(context: Context, private val desk: Desk, private val search: () -> Unit) : Panel, EmojiView.Listener {
    override val view = EmojiView(context, desk.palette, desk.settings)
    override val coversStrip = true

    init { view.listener = this }

    override fun onOpen() {
        view.remembers = desk.remembers
        view.open()
    }

    override fun onEmoji(emoji: String) = desk.insert(emoji)
    override fun onBackspace(repeating: Boolean) = desk.backspace(repeating)
    override fun onLetters() = desk.show(Place.KEYS)
    override fun onSearch() = search()
}
