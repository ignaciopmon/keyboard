package io.github.ignaciopmon.meaculpa.ime

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.ViewGroup
import android.view.WindowInsets
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * El sitio del teclado en la ventana: pegado abajo, encogido a una mano o flotando, y lo que se
 * arrastra para cambiarlo. Los gestos mueven el teclado en el momento y al soltar se guardan.
 */
@SuppressLint("ViewConstructor")
class DeckStage(context: Context, val deck: KeyboardDeck, private val palette: Palette, private val settings: Settings) :
    ViewGroup(context), KeyboardDeck.Listener, ResizeOverlay.Listener {

    /** Ha pasado a necesitar toda la pantalla, o ha dejado de hacerlo; ver [tall]. */
    var onTall: () -> Unit = {}

    private val density = resources.displayMetrics.density
    private val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private val painter = KeyboardPainter(context, palette)
    private val margins = Rect()

    /**
     * Flotando o cambiando de tamaño, la ventana es toda la pantalla y transparente: el teclado se
     * mueve por dentro sin que el sistema tenga que rehacerla a cada paso.
     */
    val tall get() = deck.floating || resizing

    private var overlay: ResizeOverlay? = null

    /** Con el marco de cambiar el tamaño puesto. */
    var resizing: Boolean
        get() = overlay != null
        set(value) {
            if (value == resizing) return
            if (value) {
                handBefore = settings.hand
                overlay = ResizeOverlay(context, palette, this).also {
                    // Por delante de la sombra del teclado flotante.
                    it.elevation = (KeyboardDeck.ELEVATION + 1) * density
                    it.outlineProvider = null
                    addView(it)
                }
            } else {
                drop()
                removeView(overlay)
                overlay = null
            }
            // Su sitio lo ocupa el tirador de abajo.
            deck.grip.alpha = if (value) 0f else 1f
            settled = -1
            onTall()
        }

    /** La mano al empezar a cambiar el tamaño, para poder restablecerla. */
    private var handBefore = Hand.BOTH

    init {
        setWillNotDraw(false)
        hasten()
        clipChildren = false
        addView(deck)
        deck.listener = this
        deck.grip.handle.setOnTouchListener(Dragger({ onGrab(Edge.MOVE) }, { dx, dy -> onPull(Edge.MOVE, dx, dy) }, { onDrop(Edge.MOVE) }))
        deck.grip.corner.setOnTouchListener(Dragger(::grab, ::stretch, ::drop))
        arrange(false)
    }

    // --- Colocar -------------------------------------------------------------------------------

    /** El teclado flotante mientras se arrastra: el punto [x], [y] de la pantalla es su esquina [px], [py]. */
    private class Hold(var x: Float, var y: Float, val px: Int, val py: Int)

    private var hold: Hold? = null
    private var floatWidth = settings.floatWidth.toFloat()
    private var slide: ValueAnimator? = null
    private var heading: Pose? = null
    private var saving = false

    /** Coloca el teclado como digan los ajustes. */
    fun arrange(animate: Boolean) {
        if (saving || grabbed != null) return
        val floats = settings.floating
        val hand = if (floats) Hand.BOTH else settings.hand
        deck.hand = hand
        floatWidth = settings.floatWidth.toFloat()
        if (hand != Hand.BOTH && settings.lastHand != hand) settings.lastHand = hand
        val to = Pose(
            if (hand == Hand.BOTH) 1f else settings.handWidth / 100f,
            when (hand) { Hand.LEFT -> 0f; Hand.RIGHT -> 1f; Hand.BOTH -> deck.pose.anchor },
            if (floats) 0f else settings.lift.toFloat(),
            settings.height.toFloat(),
        )
        val changed = floats != deck.floating
        if (changed) {
            deck.floating = floats
            hold = null
            appear(floats && animate && isLaidOut)
        }
        glide(to, animate && !changed && isLaidOut)
        requestLayout()
        if (changed) onTall()
    }

    /** Al soltarse del borde aparece creciendo un poco. */
    private fun appear(animate: Boolean) {
        deck.animate().cancel()
        val from = if (animate) 0.94f else 1f
        deck.scaleX = from
        deck.scaleY = from
        deck.alpha = if (animate) 0f else 1f
        if (animate) deck.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(SLIDE_MS).setInterpolator(EASE)
    }

    private fun glide(to: Pose, animate: Boolean) {
        if (to == heading) return
        slide?.cancel()
        // Desde el ancho completo se encoge hacia su lado, sin cruzarse.
        val start = if (deck.pose.share == 1f) deck.pose.copy(anchor = to.anchor) else deck.pose
        // Con la ventana ajustada al teclado, cambiarle el alto poco a poco solo daría tirones.
        val from = if (tall) start else start.copy(lift = to.lift, height = to.height)
        if (!animate || from == to) {
            deck.pose = to
            deck.keys.moving = false
            return
        }
        heading = to
        deck.keys.moving = true
        slide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SLIDE_MS
            interpolator = EASE
            addUpdateListener { deck.pose = from.lerp(to, it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    heading = null
                    if (cancelled) return
                    deck.pose = to
                    deck.keys.moving = false
                }
            })
            start()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        slide?.end()
    }

    // Si se crea con la ventana ya abierta (otro tema), nadie le dice cuánto miden las barras.
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requestApplyInsets()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()).let { margins.set(it.left, it.top, it.right, it.bottom) }
        } else {
            @Suppress("DEPRECATION")
            margins.set(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
        }
        deck.leftInset = margins.left
        deck.rightInset = margins.right
        deck.bottomInset = margins.bottom
        requestLayout()
        return insets
    }

    /** Los porcentajes del flotante son del lado corto: mide lo mismo en las dos posturas. */
    private val basis: Float get() = min(480, min(resources.configuration.screenWidthDp, resources.configuration.screenHeightDp)) * density

    private fun measureDeck(width: Int) {
        val across = if (deck.floating) min(width - margins.left - margins.right, (basis * floatWidth / 100).roundToInt()) else width
        deck.measure(MeasureSpec.makeMeasureSpec(across, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
    }

    /** El hueco por el que puede moverse el teclado flotante, ya medido. */
    private val travel get() = Rect(
        margins.left, margins.top,
        max(margins.left, width - margins.right - deck.measuredWidth), max(margins.top, height - margins.bottom - deck.measuredHeight),
    )

    /** Dónde va el teclado, ya medido. */
    private fun spot(): Point {
        if (!deck.floating) return Point(0, height - deck.measuredHeight)
        val travel = travel
        val held = hold
        val at = settings.floatAt(landscape)
        val x = if (held != null) held.x - held.px * deck.measuredWidth else travel.left + at.x * travel.width()
        val y = if (held != null) held.y - held.py * deck.measuredHeight else travel.top + at.y * travel.height()
        return Point(x.roundToInt().coerceIn(travel.left, travel.right), y.roundToInt().coerceIn(travel.top, travel.bottom))
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        measureDeck(width)
        val fill = tall && MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED
        setMeasuredDimension(width, if (fill) MeasureSpec.getSize(heightSpec) else deck.measuredHeight)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = deck.measuredWidth
        val h = deck.measuredHeight
        val at = spot()
        val x = at.x
        val y = at.y
        deck.layout(x, y, x + w, y + h)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Arrastrarlo junto a un lado de la pantalla no es el gesto de volver atrás.
            deck.systemGestureExclusionRects = if (deck.floating) listOf(Rect(0, 0, w, h)) else emptyList()
        }
        overlay?.let {
            val covered = h - if (deck.floating) 0 else deck.bottomInset
            it.corner = if (deck.floating) KeyboardDeck.RADIUS * density else 0f
            it.frame.set(deck.body)
            it.frame.bottom = if (deck.floating) h else min(covered, deck.body.bottom + (6 * density).toInt())
            it.edges = when {
                deck.floating || deck.hand == Hand.BOTH -> ALL
                deck.hand == Hand.RIGHT -> ALL - Edge.RIGHT
                else -> ALL - Edge.LEFT
            }
            it.cover(Rect(x, y, x + w, y + covered))
        }
    }

    // --- Lo que ve el sistema ------------------------------------------------------------------

    /** El teclado dentro de esta vista: lo único que se puede tocar. */
    val keyboard get() = Rect(deck.left, deck.top, deck.right, deck.bottom)

    /**
     * Dónde empieza el teclado para la app, que se encoge hasta ahí. Mientras se arrastra no
     * cambia: rehacer la app a cada paso daría tirones.
     */
    val contentTop: Int
        get() {
            if (deck.floating) return height
            if (!deck.keys.moving || settled < 0) settled = deck.top
            return settled
        }
    private var settled = -1

    // --- Botones -------------------------------------------------------------------------------

    private fun buzz(kind: Int = HapticFeedbackConstants.KEYBOARD_TAP) { if (settings.vibrate) performHapticFeedback(kind) }

    /** Guarda varios ajustes y coloca una sola vez, aunque quien los vigila avise de cada uno. */
    private fun save(change: Settings.() -> Unit) {
        // Las teclas se van de debajo del otro dedo: su letra se escribe ya, o quieto parecería que desliza.
        deck.keys.flush()
        saving = true
        settings.change()
        saving = false
        arrange(true)
    }

    override fun onHand(hand: Hand) { buzz(); save { this.hand = hand } }
    override fun onResize() { buzz(); resizing = true }
    override fun onDock() { buzz(); save { floating = false } }
    override fun onDone() { buzz(); resizing = false }

    override fun onReset() {
        buzz()
        save {
            height = 100
            if (deck.floating) {
                floatWidth = Settings.FLOAT_WIDTH
            } else {
                hand = handBefore
                handWidth = Settings.HAND_WIDTH
                lift = 0
            }
        }
    }

    // --- Arrastrar -----------------------------------------------------------------------------

    /** Cómo estaba todo al agarrar. */
    private class Grab(val pose: Pose, val hand: Hand, val floatWidth: Float, val box: Rect, val keys: Int)
    private var grabbed: Grab? = null

    private fun grab() {
        deck.keys.flush()
        slide?.end()
        buzz()
        // El alto de verdad, por si no cabía todo el pedido.
        val height = deck.pose.height * deck.keys.height / max(1, deck.keys.wanted)
        grabbed = Grab(deck.pose.copy(height = height), deck.hand, floatWidth, keyboard, max(1, deck.keys.height))
        deck.keys.moving = true
    }

    override fun onGrab(edge: Edge) = grab()
    override fun onDrop(edge: Edge) = drop()

    override fun onPull(edge: Edge, dx: Float, dy: Float) {
        val from = grabbed ?: return
        if (deck.floating) pullFloating(from, edge, dx, dy) else pullDocked(from, edge, dx, dy)
        requestLayout()
    }

    private fun heightAfter(from: Grab, dy: Float): Float {
        val most = min(Settings.MAX_HEIGHT.toFloat(), from.pose.height * deck.keyRoom / from.keys)
        return (from.pose.height * (from.keys + dy) / from.keys).coerceIn(Settings.MIN_HEIGHT.toFloat(), max(Settings.MIN_HEIGHT.toFloat(), most))
    }

    private fun pullDocked(from: Grab, edge: Edge, dx: Float, dy: Float) {
        val across = width - margins.left - margins.right
        val lift = (from.pose.lift - dy / density).coerceIn(0f, Settings.MAX_LIFT.toFloat())
        deck.pose = when (edge) {
            Edge.TOP -> deck.pose.copy(height = heightAfter(from, -dy))
            Edge.BOTTOM -> deck.pose.copy(lift = lift)
            Edge.MOVE -> {
                val free = across * (1 - from.pose.share)
                val anchor = if (free > 1) (from.pose.anchor + dx / free).coerceIn(0f, 1f) else from.pose.anchor
                if (from.hand != Hand.BOTH) deck.hand = if (anchor < 0.5f) Hand.LEFT else Hand.RIGHT
                deck.pose.copy(lift = lift, anchor = anchor)
            }
            Edge.LEFT, Edge.RIGHT -> {
                val left = edge == Edge.LEFT
                val share = (from.pose.share + (if (left) -dx else dx) / across).coerceIn(Settings.MIN_HAND_WIDTH / 100f, 1f)
                if (from.hand == Hand.BOTH) deck.hand = if (share == 1f) Hand.BOTH else if (left) Hand.RIGHT else Hand.LEFT
                deck.pose.copy(share = share, anchor = if (left) 1f else 0f)
            }
        }
    }

    private fun pullFloating(from: Grab, edge: Edge, dx: Float, dy: Float) {
        val box = from.box
        when (edge) {
            Edge.MOVE -> move(box.left + dx, box.top + dy)
            Edge.TOP, Edge.BOTTOM -> {
                val top = edge == Edge.TOP
                hold = Hold(box.left.toFloat(), (if (top) box.bottom else box.top).toFloat(), 0, if (top) 1 else 0)
                deck.pose = deck.pose.copy(height = heightAfter(from, if (top) -dy else dy))
            }
            Edge.LEFT, Edge.RIGHT -> {
                val left = edge == Edge.LEFT
                hold = Hold((if (left) box.right else box.left).toFloat(), box.top.toFloat(), if (left) 1 else 0, 0)
                widen(from, if (left) -dx else dx)
            }
        }
    }

    private fun widen(from: Grab, by: Float) {
        floatWidth = (from.floatWidth + by / basis * 100).coerceIn(Settings.MIN_FLOAT_WIDTH.toFloat(), Settings.MAX_FLOAT_WIDTH.toFloat())
    }

    /** La esquina: solo cuenta lo que avanza el dedo en la dirección en la que ella puede moverse. */
    private fun stretch(dx: Float, dy: Float) {
        val from = grabbed ?: return
        val slope = from.keys.toFloat() / from.box.width()
        hold = Hold(from.box.left.toFloat(), from.box.top.toFloat(), 0, 0)
        widen(from, (dx + dy * slope) / (1 + slope * slope))
        requestLayout()
    }

    private fun move(x: Float, y: Float) {
        hold = Hold(x, y, 0, 0)
        // Empujarlo contra el borde de abajo es querer anclarlo.
        val lowest = height - margins.bottom - deck.height
        val docks = !resizing && y > lowest + DOCK_PUSH * density
        if (docks != deck.grip.docking) {
            deck.grip.docking = docks
            if (docks) buzz(HapticFeedbackConstants.CLOCK_TICK)
            invalidate()
        }
    }

    private fun drop() {
        if (grabbed == null) return
        grabbed = null
        if (deck.grip.docking) {
            deck.grip.docking = false
            invalidate()
            hold = null
            deck.keys.moving = false
            return save { floating = false }
        }
        keep()
    }

    /** Pasa a los ajustes lo que se ve. */
    private fun keep() {
        val pose = deck.pose
        if (deck.floating) {
            // Con lo último que ha hecho el dedo, que puede no haberse llegado a dibujar.
            measureDeck(width)
            val travel = travel
            val at = spot()
            val wide = floatWidth.roundToInt()
            hold = null
            save {
                height = pose.height.roundToInt()
                floatWidth = wide
                setFloatAt(
                    landscape,
                    if (travel.width() > 0) (at.x - travel.left).toFloat() / travel.width() else 0.5f,
                    if (travel.height() > 0) (at.y - travel.top).toFloat() / travel.height() else 0.5f,
                )
            }
        } else save {
            height = pose.height.roundToInt()
            lift = pose.lift.roundToInt()
            // Casi todo el ancho es querer el ancho completo.
            val whole = pose.share * 100 > (Settings.MAX_HAND_WIDTH + 100) / 2
            hand = if (whole) Hand.BOTH else deck.hand
            if (!whole) handWidth = (pose.share * 100).roundToInt()
        }
    }

    // --- Dibujo --------------------------------------------------------------------------------

    /** Al soltar el flotante contra el borde se va a anclar: se marca el sitio que ocupará. */
    override fun onDraw(canvas: Canvas) {
        if (!deck.grip.docking) return
        val top = height - deck.dockedHeight(width, settings.lift).toFloat()
        val r = KeyboardDeck.RADIUS * density
        painter.bubble(canvas, RectF(0f, top, width.toFloat(), height + r), r, alpha(palette.accent, 0.24f), false)
    }

    private companion object {
        const val SLIDE_MS = 220L
        const val DOCK_PUSH = 8f
        val ALL = setOf(Edge.TOP, Edge.BOTTOM, Edge.LEFT, Edge.RIGHT)
    }
}
