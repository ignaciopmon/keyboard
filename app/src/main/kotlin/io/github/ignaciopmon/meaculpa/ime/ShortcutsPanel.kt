package io.github.ignaciopmon.meaculpa.ime

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.AnimationUtils
import io.github.ignaciopmon.meaculpa.R
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * El menú de accesos: dos columnas de píldoras, por páginas, que se pueden reordenar.
 *
 * Al personalizar crece hasta tapar la tira y dibuja también los accesos que hay en ella, en el
 * mismo sitio, para poder arrastrar de una a otro.
 */
@SuppressLint("ViewConstructor")
class ShortcutsPanel(context: Context, private val desk: Desk) : ViewGroup(context), Panel {
    override val view get() = this
    override val coversStrip get() = customizing

    private val painter = KeyboardPainter(context, desk.palette)
    private val palette get() = painter.palette
    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    /** Todos los accesos; los [Settings.STRIP_SIZE] primeros son los de la tira. */
    private var order = desk.settings.shortcuts
    var customizing = false
        private set
    /** El panel está a punto de crecer o encoger por arriba al empezar o acabar de personalizar. */
    private var turning = false

    // --- Movimiento -------------------------------------------------------------------------------

    /** Muelle que llega a [goal] sin pasarse, aunque se cambie de destino a medio camino. */
    private class Spring(private val quickness: Float) {
        var value = 0f
        var goal = 0f
        var speed = 0f
        val still get() = value == goal

        fun jump(to: Float) { value = to; goal = to; speed = 0f }
        fun shift(by: Float) { value += by; goal += by }

        /** Sale hacia [goal] con la velocidad del dedo; más deprisa se pasaría de largo. */
        fun slide(from: Float) {
            val top = quickness * abs(goal - value)
            speed = from.coerceIn(-top, top)
        }

        fun advance(seconds: Float) {
            if (still) return
            val from = value - goal
            val push = speed + quickness * from
            val fade = exp(-quickness * seconds)
            value = goal + (from + push * seconds) * fade
            speed = (push - quickness * (from + push * seconds)) * fade
            if (abs(value - goal) < 0.4f && abs(speed) < 12f) jump(goal)
        }
    }

    private val page = Spring(15f)
    private val list = Spring(6f)
    private var lastFrame = 0L
    private var running = false
    private val frame = Runnable { step() }

    private fun wake() {
        if (running || !isAttachedToWindow) return
        running = true
        lastFrame = AnimationUtils.currentAnimationTimeMillis()
        postOnAnimation(frame)
    }

    private fun step() {
        // Mientras el panel no haya cambiado de alto, las posiciones no cuadran.
        if (turning) return postOnAnimation(frame)
        val now = AnimationUtils.currentAnimationTimeMillis()
        val dt = min(0.05f, (now - lastFrame) / 1000f)
        scroll(page) { advance(dt) }
        scroll(list) { advance(dt) }
        val creeping = held != null && creep(dt)
        held?.let(::follow)
        tiles.forEach { it.advance(dt) }
        place()
        lastFrame = now
        running = creeping || !page.still || !list.still || tiles.any { !it.still }
        if (running) postOnAnimation(frame)
    }

    /** Las píldoras van con la lista: se desplazan a la vez que ella, no con el retraso del muelle. */
    private fun scroll(axis: Spring, change: Spring.() -> Unit) {
        val before = axis.value
        axis.change()
        val by = before - axis.value
        if (by != 0f) for (tile in tiles) if (tile !== held && !tile.inStrip) (if (axis === page) tile.atX else tile.atY).shift(by)
    }

    // --- Píldoras ---------------------------------------------------------------------------------

    private inner class Tile(val shortcut: Shortcut) : View(context) {
        val atX = Spring(20f)
        val atY = Spring(20f)
        val wide = Spring(20f)
        val tall = Spring(20f)
        /** 0, píldora con su nombre; 100, la compacta de la tira. */
        val compact = Spring(20f)
        /** De 0 a 100, cuánto la ha levantado el dedo. */
        val lift = Spring(24f)
        var inStrip = false
        private val springs = listOf(atX, atY, wide, tall, compact, lift)
        val still get() = springs.all { it.still }

        init {
            contentDescription = context.getString(shortcut.label)
            isSoundEffectsEnabled = false
            hasten()
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, view.height / 2f)
            }
            setOnClickListener {
                if (customizing) return@setOnClickListener
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                desk.run(shortcut)
            }
            setOnLongClickListener {
                customize()
                // Con TalkBack se mantiene pulsado sin que haya un dedo al que seguir.
                if (finger >= 0) grab(this)
                true
            }
        }

        fun advance(seconds: Float) = springs.forEach { it.advance(seconds) }

        fun aim(box: RectF, strip: Boolean, jump: Boolean) {
            inStrip = strip
            val goals = floatArrayOf(box.left, box.top, box.width(), box.height(), if (strip) 100f else 0f, if (this === held) 100f else 0f)
            springs.forEachIndexed { i, spring ->
                // La que se lleva el dedo solo cambia de forma: el sitio lo pone él.
                if (this === held && i < 2) return@forEachIndexed
                if (jump) spring.jump(goals[i]) else spring.goal = goals[i]
            }
        }

        fun settle() {
            layout(0, 0, wide.value.roundToInt(), tall.value.roundToInt())
            translationX = atX.value
            translationY = atY.value
            translationZ = lift.value / 100 * 8f * density
            scaleX = 1f + lift.value / 100 * 0.04f
            scaleY = scaleX
            // Mover una píldora no obliga a repintarla; cambiar de forma, sí.
            val look = compact.value to (lift.value > 0)
            if (look != drawn) invalidate()
            drawn = look
        }

        private var drawn: Pair<Float, Boolean>? = null

        override fun drawableStateChanged() {
            super.drawableStateChanged()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val p = palette
            val on = isSelected
            val fill = if (on) p.tonal else p.key
            val ink = if (on) p.onTonal else p.text
            val small = compact.value / 100
            val cy = height / 2f
            painter.bubble(canvas, RectF(0f, 0f, width.toFloat(), height.toFloat()), cy, if (isPressed || lift.value > 0) mix(fill, ink, 0.12f) else fill, false)
            val icon = 29.7f * density
            painter.icon(canvas, shortcut.icon, icon + (width / 2f - icon) * small, cy, 24f * density, ink)
            if (small > 0.5f) return
            val shown = alpha(ink, 1 - 2 * small)
            val arrow = 28f * density
            if (shortcut.opens) painter.icon(canvas, R.drawable.ic_chevron_right, width - arrow, cy, 24f * density, shown)
            val left = 56.7f * density
            val room = width - left - if (shortcut.opens) arrow + 10f * density else 14f * density
            // «Edición de texto» no cabe con la flecha detrás.
            val name = context.getString(if (shortcut == Shortcut.EDIT) R.string.panels_menu_edit else shortcut.label)
            var size = TEXT * density
            var need = painter.measure(name, size)
            if (need > room) max(0.84f, room / need).let { size *= it; need *= it }
            if (need <= room) painter.text(canvas, name, left + need / 2, cy, size, shown)
            else parade(canvas, name, size, need, left, room, fill, shown)
        }

        private var since = 0L

        /** Un nombre que no cabe pasa despacio un par de veces y se queda por el principio. */
        private fun parade(canvas: Canvas, name: String, size: Float, need: Float, left: Float, room: Float, fill: Int, ink: Int) {
            val lap = need + 26f * density
            val gone = max(0f, (SystemClock.uptimeMillis() - since - 1200) / 1000f * 32f * density)
            val offset = if (gone < 2 * lap && !customizing) gone % lap else 0f
            canvas.save()
            canvas.clipRect(left, 0f, left + room, height.toFloat())
            painter.text(canvas, name, left - offset + need / 2, height / 2f, size, ink)
            if (offset > 0) painter.text(canvas, name, left - offset + lap + need / 2, height / 2f, size, ink)
            // Los bordes se desvanecen; el izquierdo, solo si hay letras saliendo por él.
            fun fade(from: Float, to: Float) {
                veil.shader = LinearGradient(from, 0f, to, 0f, fill and 0xFFFFFF, fill, Shader.TileMode.CLAMP)
                canvas.drawRect(min(from, to), height / 2f - size, max(from, to), height / 2f + size, veil)
            }
            fade(left + room - 12f * density, left + room)
            if (offset > 0) fade(left + 12f * density, left)
            canvas.restore()
            if (gone < 2 * lap && !customizing) postInvalidateDelayed(if (gone > 0) 16 else 200)
        }

        /** Vuelve a pasar el nombre: el menú se acaba de abrir o se ha cambiado de página. */
        fun announce() {
            since = SystemClock.uptimeMillis()
            invalidate()
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            if (!customizing) return
            // Arrastrar no se puede con TalkBack: se mueve de uno en uno desde su menú de acciones.
            val i = order.indexOf(shortcut)
            if (i > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.panels_before, context.getString(R.string.panels_move_before)))
            if (i < order.lastIndex) info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.panels_after, context.getString(R.string.panels_move_after)))
        }

        override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
            val by = when (action) {
                R.id.panels_before -> -1
                R.id.panels_after -> 1
                else -> return super.performAccessibilityAction(action, arguments)
            }
            val from = order.indexOf(shortcut)
            if (!customizing || from + by !in order.indices) return false
            order = order.toMutableList().apply { add(from + by, removeAt(from)) }
            save()
            arrange()
            return true
        }
    }

    private val veil = Paint()
    private val tiles = Shortcut.entries.map(::Tile)

    private val pencil = object : View(context) {
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

        override fun drawableStateChanged() {
            super.drawableStateChanged()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val ink = alpha(palette.muted, 0.62f)
            stroke.color = ink
            stroke.strokeWidth = 1.1f * density
            val edge = stroke.strokeWidth / 2
            val h = PENCIL * density
            val top = (height - h) / 2
            val rect = RectF(edge, top + edge, width - edge, top + h - edge)
            if (isPressed) painter.bubble(canvas, rect, h / 2, alpha(palette.muted, 0.14f), false)
            canvas.drawRoundRect(rect, h / 2, h / 2, stroke)
            painter.icon(canvas, R.drawable.ic_pencil, width / 2f, height / 2f, 23f * density, ink)
        }
    }.apply {
        contentDescription = context.getString(R.string.panels_customize)
        isSoundEffectsEnabled = false
        setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            customize()
        }
    }

    private val done = CircleButton(context, painter, R.drawable.ic_check, R.string.panels_customize_done, ::finish)

    init {
        setBackgroundColor(palette.background)
        clipChildren = false
        tiles.forEach(::addView)
        addView(pencil)
        addView(done)
    }

    // --- Medidas ----------------------------------------------------------------------------------

    private val strip get() = StripView.HEIGHT * density
    private val gapX get() = 8.6f * density
    private val gapY get() = 8f * density
    private val side get() = min(24.4f * density, width * 0.0594f)
    /** Dos en un móvil de pie; con el teclado muy ancho, las que quepan sin que se estiren. */
    private val columns get() = if (width < 600 * density) 2 else ((width - 2 * side + gapX) / (190f * density + gapX)).toInt()
    private val pillWidth get() = (width - 2 * side - gapX * (columns - 1)) / columns
    private val menuSize get() = order.size - Settings.STRIP_SIZE
    private val rowsNeeded get() = (menuSize + columns - 1) / columns

    /** Lo que ocupan las filas de una página: del margen de arriba al botón del lápiz. */
    private val room get() = height - (10f + 9f + PENCIL + 2f) * density
    private val rows get() = ((room + gapY) / (40f * density + gapY)).toInt().coerceIn(1, rowsNeeded)
    private val pillHeight get() = min(56f * density, (room - gapY * (rows - 1)) / rows)
    private val perPage get() = rows * columns
    val pages get() = (menuSize + perPage - 1) / perPage

    /** Al personalizar, las filas miden siempre lo mismo y la lista se desplaza hacia arriba y abajo. */
    private val listTop get() = strip + (if (height < 230 * density) 38f else 52f) * density
    private val listPill get() = 46f * density
    private val listPad get() = 8.4f * density
    private val maxList get() = max(0f, listTop + 2 * listPad + rowsNeeded * (listPill + gapY) - gapY - height)

    /** Sitio del acceso número [i] de la tira, alrededor de donde la tira dibuja su icono. */
    private fun slot(i: Int): RectF {
        val step = slotStep()
        val x = EDGE * density + step * (i + 1)
        val w = min(58f * density, step - 6f * density) / 2
        val h = 31.6f * density / 2
        val y = StripView.CENTER * density
        return RectF(x - w, y - h, x + w, y + h)
    }

    private fun slotStep() = (width - 2 * EDGE * density) / (Settings.STRIP_SIZE + 1)

    /** Sitio de la píldora número [i] del menú, contando con lo desplazado. */
    private fun pill(i: Int): RectF {
        val x: Float
        val y: Float
        val h: Float
        if (customizing) {
            h = listPill
            x = 0f
            y = listTop + listPad + i / columns * (h + gapY) - list.value
        } else {
            h = pillHeight
            val spare = room - rows * (h + gapY) + gapY
            x = i / perPage * width - page.value
            y = (10f * density) + min(16f * density, spare * 0.6f) + i % perPage / columns * (h + gapY)
        }
        val left = x + side + i % columns * (pillWidth + gapX)
        return RectF(left, y, left + pillWidth, y + h)
    }

    override fun shouldDelayChildPressedState() = pages > 1

    override fun onMeasure(widthSpec: Int, heightSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec))

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val grown = h - oldh
        val smooth = turning && oldh > 0 && w == oldw
        if (smooth) {
            // Ha crecido por arriba: lo que hay dibujado, y el dedo, siguen donde estaban en la pantalla.
            tiles.forEach { it.atY.shift(grown.toFloat()) }
            fingerY += grown
        } else {
            page.jump(0f)
        }
        list.jump(list.value.coerceIn(0f, maxList))
        arrange(jump = !smooth)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        // El lápiz mide 32 dp, pero se deja pulsar un poco más allá.
        val h = (40f * density).toInt()
        val right = (width - side).toInt()
        pencil.layout(right - (71.6f * density).toInt(), height - h, right, height)
        pencil.translationY = -2f * density + (h - PENCIL * density) / 2
        done.layout(0, 0, (46f * density).toInt(), strip.toInt())
        turning = false
        place()
    }

    private fun place() {
        tiles.forEach { it.settle() }
        invalidate()
    }

    /** Manda cada acceso a su sitio; con [jump], sin animación. */
    private fun arrange(jump: Boolean = false) {
        if (width == 0) return
        val still = jump || !ValueAnimator.areAnimatorsEnabled()
        for (tile in tiles) {
            val i = order.indexOf(tile.shortcut)
            val inStrip = i < Settings.STRIP_SIZE
            val visible = customizing || !inStrip
            // Lo que no se veía aparece ya en su sitio.
            val appears = visible && tile.visibility != VISIBLE
            tile.visibility = if (visible) VISIBLE else INVISIBLE
            tile.isSelected = tile.shortcut in desk.active
            tile.aim(if (inStrip) slot(i) else pill(i - Settings.STRIP_SIZE), inStrip, still || appears)
        }
        pencil.visibility = if (customizing) INVISIBLE else VISIBLE
        done.visibility = if (customizing) VISIBLE else INVISIBLE
        place()
        wake()
    }

    // --- Abrir, personalizar, cerrar --------------------------------------------------------------

    override fun onOpen() {
        order = desk.settings.shortcuts
        for (i in 0 until childCount) getChildAt(i).isHapticFeedbackEnabled = desk.settings.vibrate
        isHapticFeedbackEnabled = desk.settings.vibrate
        turning = false
        page.jump(0f)
        arrange(jump = true)
        tiles.forEach { it.announce() }
    }

    override fun onClose() {
        if (held != null) drop()
        removeCallbacks(pick)
        finger = -1
        sliding = false
        customizing = false
        turning = false
    }

    /** Abre directamente en modo de personalizar. */
    fun customize() {
        if (customizing) return
        customizing = true
        turning = true
        page.jump(0f)
        list.jump(0f)
        requestLayout()
        arrange()
    }

    private fun finish() {
        if (!customizing) return
        customizing = false
        turning = true
        page.jump(0f)
        list.jump(0f)
        requestLayout()
        arrange()
    }

    private fun save() {
        if (order != desk.settings.shortcuts) desk.settings.shortcuts = order
    }

    private fun turn(to: Int) {
        page.goal = to.coerceIn(0, pages - 1) * width.toFloat()
        tiles.forEach { it.announce() }
        wake()
    }

    // --- Dedos ------------------------------------------------------------------------------------

    private var finger = -1
    private var fingerX = 0f
    private var fingerY = 0f
    private var downX = 0f
    private var downY = 0f
    /** Se está deslizando la página o la lista. */
    private var sliding = false
    private val tracker by lazy { VelocityTracker.obtain() }

    /** La píldora que se lleva el dedo, de dónde salió y por qué punto (de 0 a 1) la tiene cogida. */
    private var held: Tile? = null
    private var before = order
    private var gripX = 0f
    private var gripY = 0f
    private var touched: Tile? = null
    private val pick = Runnable { touched?.let(::grab) }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            tracker.clear()
            finger = event.getPointerId(0)
            downX = event.x
            downY = event.y
        }
        tracker.addMovement(event)
        val i = event.findPointerIndex(finger)
        if (i >= 0) {
            fingerX = event.getX(i)
            fingerY = event.getY(i)
        }
        val handled = super.dispatchTouchEvent(event)
        val up = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL
        if (up || event.actionMasked == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.actionIndex) == finger) {
            release(cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL)
        }
        return handled
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> when {
            customizing -> fingerY > strip || fingerX > 46f * density
            // Tocar frena la página que aún se movía, y no pulsa nada.
            !page.still && abs(page.goal - page.value) > slop -> { sliding = true; true }
            else -> false
        }
        MotionEvent.ACTION_MOVE -> held != null || sliding || startsPage()
        else -> held != null || sliding
    }

    private fun startsPage(): Boolean {
        if (customizing || pages < 2 || finger < 0 || abs(fingerX - downX) <= slop || abs(fingerX - downX) < abs(fingerY - downY)) return false
        sliding = true
        // Desde aquí, para que la página no dé un salto.
        downX = fingerX
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            slideFrom = if (customizing) list.value else page.value
            if (sliding) page.jump(page.value)
            if (customizing) {
                sliding = !list.still
                list.jump(list.value)
                touched = if (sliding) null else tiles.firstOrNull { fingerX - it.atX.value in 0f..it.wide.value && fingerY - it.atY.value in 0f..it.tall.value }
                if (touched != null) postDelayed(pick, PICK_MS)
            }
            return true
        }
        if (event.actionMasked != MotionEvent.ACTION_MOVE || finger < 0) return true
        when {
            held != null -> {
                held?.let(::follow)
                wake()
            }
            sliding && customizing -> scroll(list) { jump(rubber(slideFrom + downY - fingerY, maxList)) }
            sliding || startsPage() -> {
                if (slideFrom.isNaN()) slideFrom = page.value
                scroll(page) { jump(rubber(slideFrom + downX - fingerX, (pages - 1f) * width)) }
            }
            customizing && hypot(fingerX - downX, fingerY - downY) > slop -> {
                removeCallbacks(pick)
                val tile = touched
                // En la tira no hay nada que desplazar: se arrastra sin esperar.
                if (tile != null && tile.inStrip) grab(tile) else {
                    sliding = true
                    downY = fingerY
                }
            }
        }
        place()
        return true
    }

    private var slideFrom = Float.NaN

    /** Más allá de los extremos cuesta el triple. */
    private fun rubber(to: Float, end: Float) = when {
        to < 0 -> to / 3
        to > end -> end + (to - end) / 3
        else -> to
    }

    /** Se levanta el dedo. */
    private fun release(cancelled: Boolean) {
        finger = -1
        removeCallbacks(pick)
        touched = null
        slideFrom = Float.NaN
        if (held != null) {
            if (cancelled) order = before
            drop()
        } else if (sliding) {
            tracker.computeCurrentVelocity(1000)
            if (customizing) {
                val speed = -tracker.yVelocity
                list.goal = (list.value + speed / 6f).coerceIn(0f, maxList)
                list.slide(speed)
            } else {
                val speed = -tracker.xVelocity
                val at = page.value / width
                turn((if (speed > FLING * density) ceil(at) else if (speed < -FLING * density) floor(at) else at).roundToInt())
                page.slide(speed)
            }
            if (!ValueAnimator.areAnimatorsEnabled()) {
                scroll(page) { jump(goal) }
                scroll(list) { jump(goal) }
            }
            wake()
        }
        sliding = false
    }

    private fun grab(tile: Tile) {
        removeCallbacks(pick)
        held = tile
        before = order
        gripX = ((fingerX - tile.atX.value) / max(1f, tile.wide.value)).coerceIn(0f, 1f)
        gripY = ((fingerY - tile.atY.value) / max(1f, tile.tall.value)).coerceIn(0f, 1f)
        tile.lift.goal = 100f
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        wake()
    }

    private fun drop() {
        held = null
        save()
        arrange()
    }

    /** La píldora cogida va bajo el dedo, y las demás se apartan. */
    private fun follow(tile: Tile) {
        if (turning) return
        tile.atX.jump(fingerX - gripX * tile.wide.value)
        tile.atY.jump(fingerY - gripY * tile.tall.value)
        val next = rearranged(before, before.indexOf(tile.shortcut), target())
        if (next == order) return
        order = next
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        arrange()
    }

    /** El sitio que hay bajo el dedo. */
    private fun target(): Int {
        if (fingerY < (strip + listTop) / 2) {
            return ((fingerX - EDGE * density) / slotStep() - 0.5f).toInt().coerceIn(0, Settings.STRIP_SIZE - 1)
        }
        val row = ((fingerY - listTop - listPad + gapY / 2 + list.value) / (listPill + gapY)).toInt().coerceIn(0, rowsNeeded - 1)
        val column = ((fingerX - side + gapX / 2) / (pillWidth + gapX)).toInt().coerceIn(0, columns - 1)
        return Settings.STRIP_SIZE + (row * columns + column).coerceAtMost(menuSize - 1)
    }

    /** Con una píldora cogida cerca de un borde, la lista avanza sola; false si no hay más que enseñar. */
    private fun creep(seconds: Float): Boolean {
        val edge = 30f * density
        val push = when {
            fingerY < (strip + listTop) / 2 -> 0f
            fingerY > height - edge -> (fingerY - height + edge) / edge
            fingerY < listTop + edge -> (fingerY - listTop - edge) / edge
            else -> 0f
        }.coerceIn(-1f, 1f)
        if (push == 0f || list.value == if (push < 0) 0f else maxList) return false
        scroll(list) { jump((value + push * 420f * density * seconds).coerceIn(0f, maxList)) }
        return true
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(pick)
        removeCallbacks(frame)
        running = false
    }

    // --- Dibujo -----------------------------------------------------------------------------------

    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.9f * density }
    private val well = Path()

    override fun onDraw(canvas: Canvas) {
        val p = palette
        if (!customizing) return dots(canvas)
        val sunken = mix(p.background, if (p.dark) 0xFF000000.toInt() else p.text, if (p.dark) 0.45f else 0.06f)
        ring.color = p.accent
        val inset = ring.strokeWidth / 2

        // La tira, con los accesos dentro de un marco y el micrófono apagado: ese no se mueve.
        val frame = RectF(slot(0)).apply { union(slot(Settings.STRIP_SIZE - 1)); inset(-4.7f * density + inset, -2.9f * density + inset) }
        painter.bubble(canvas, frame, frame.height() / 2, sunken, false)
        canvas.drawRoundRect(frame, frame.height() / 2, frame.height() / 2, ring)
        val mic = width - EDGE * density
        val cy = StripView.CENTER * density
        painter.dot(canvas, mic, cy, 17f * density, alpha(p.key, 0.5f))
        painter.icon(canvas, R.drawable.ic_mic, mic, cy, 22f * density, alpha(p.text, 0.38f))

        val hint = context.getString(R.string.panels_customize_hint)
        var size = TEXT * density
        size *= min(1f, (width - 2 * side) / painter.measure(hint, size, painter.medium))
        painter.text(canvas, hint, width / 2f, (strip + listTop) / 2 - 0.6f * density, size, p.text, painter.medium)

        // El menú: un marco que sigue por debajo del teclado, para que se vea que hay más.
        val edge = side - 8f * density + inset
        val radius = 31f * density
        well.reset()
        well.addRoundRect(RectF(edge, listTop + inset, width - edge, height + 2 * radius), radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipRect(0, 0, width, height)
        painter.fill(canvas, well, sunken)
        canvas.drawPath(well, ring)
        canvas.restore()
    }

    private fun dots(canvas: Canvas) {
        if (pages < 2) return
        val y = height - (PENCIL / 2 + 2f) * density
        val step = 12.2f * density
        for (i in 0 until pages) {
            val near = 1f - min(1f, abs(page.value / width - i))
            painter.dot(canvas, width / 2f + (i - (pages - 1) / 2f) * step, y, 3.05f * density, alpha(palette.muted, 0.28f + 0.38f * near))
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        // El teclado no recorta a sus hijos, y a los lados están las otras páginas.
        canvas.save()
        canvas.clipRect(0, 0, width, height)
        super.dispatchDraw(canvas)
        canvas.restore()
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (!customizing || child !is Tile || child.inStrip || child === held || child.lift.value > 0) return super.drawChild(canvas, child, drawingTime)
        canvas.save()
        canvas.clipPath(well)
        val more = super.drawChild(canvas, child, drawingTime)
        canvas.restore()
        return more
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (customizing || pages < 2) return
        info.isScrollable = true
        val at = (page.goal / width).roundToInt()
        if (at > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        if (at < pages - 1) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val by = when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -1
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> 1
            else -> return super.performAccessibilityAction(action, arguments)
        }
        turn((page.goal / width).roundToInt() + by)
        return true
    }

    companion object {
        /** Centro del botón del menú y del micrófono de la tira, desde cada lado. */
        private const val EDGE = 22.8f
        private const val PENCIL = 31.6f
        private const val TEXT = 14.2f
        private const val PICK_MS = 220L
        /** A partir de esta velocidad (dp por segundo) se pasa de página aunque se haya movido poco. */
        private const val FLING = 250f

        /**
         * [order] con lo que hay en [from] llevado a [to]. Dentro de la tira o del menú, los demás se
         * corren; de una a otro se cambian el sitio, para que no se mueva nada más.
         */
        internal fun rearranged(order: List<Shortcut>, from: Int, to: Int): List<Shortcut> = order.toMutableList().apply {
            if ((from < Settings.STRIP_SIZE) == (to < Settings.STRIP_SIZE)) add(to, removeAt(from))
            else { this[from] = order[to]; this[to] = order[from] }
        }
    }
}
