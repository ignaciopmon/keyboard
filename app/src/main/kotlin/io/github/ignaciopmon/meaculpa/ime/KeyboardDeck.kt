package io.github.ignaciopmon.meaculpa.ime

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import io.github.ignaciopmon.meaculpa.R
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Cómo está colocado el teclado dentro del ancho y del alto que tiene. */
data class Pose(
    /** Parte del ancho que ocupa. */
    val share: Float = 1f,
    /** Hacia dónde se encoge: 0 es la izquierda y 1 la derecha. */
    val anchor: Float = 1f,
    /** Aire por debajo de las teclas, en dp. */
    val lift: Float = 0f,
    /** Alto de las teclas, en tanto por ciento. */
    val height: Float = 100f,
) {
    fun lerp(to: Pose, t: Float): Pose {
        fun mix(a: Float, b: Float) = a + (b - a) * t
        return Pose(mix(share, to.share), mix(anchor, to.anchor), mix(lift, to.lift), mix(height, to.height))
    }
}

/**
 * Todo lo que se ve del teclado: una barra opcional arriba (traducir), la tira, y debajo las teclas
 * o el panel que se haya abierto en su sitio. Encogido a una mano, en el hueco van tres botones.
 */
@SuppressLint("ViewConstructor")
class KeyboardDeck(context: Context, private val palette: Palette) : ViewGroup(context) {
    /** Los botones propios del armazón: los del hueco a una mano y los del asa del flotante. */
    interface Listener {
        /** [Hand.BOTH] es volver al ancho completo. */
        fun onHand(hand: Hand)
        fun onResize()
        fun onDock()
    }

    val strip = StripView(context, palette)
    val keys = KeyboardView(context, palette)
    var listener: Listener? = null

    /** Barra por encima de la tira; el teclado crece para hacerle sitio. */
    var bar: View? = null
        set(value) {
            if (field === value) return
            field?.let(::removeView)
            field = value
            value?.let { addView(it); enter(it, 0f) }
        }

    var panel: Panel? = null
        set(value) {
            if (field === value) return
            field?.let { it.onClose(); removeView(it.view) }
            field = value
            value?.let { addView(it.view); it.onOpen() }
            keys.visibility = if (value == null) View.VISIBLE else View.INVISIBLE
            val covered = value?.coversStrip == true
            if (strip.visibility != View.VISIBLE && !covered) enter(strip, 0f)
            strip.visibility = if (covered) View.INVISIBLE else View.VISIBLE
            strip.closing = value != null
            if (value == null) enter(keys, 0f) else enter(value.view, RISE)
        }

    /** Lo que se abre entra fundiéndose y subiendo [rise] dp; lo que había se quita al momento, para no quedarse con los toques. */
    private fun enter(view: View, rise: Float) {
        view.animate().cancel()
        view.hasten()
        val moves = isAttachedToWindow && isLaidOut && ValueAnimator.areAnimatorsEnabled()
        view.alpha = if (moves) GLIMPSE else 1f
        view.translationY = if (moves) rise * density else 0f
        // Empieza una vez pintado: el primer fotograma de un panel es el más largo, y se la comería entera.
        if (moves) view.post { view.animate().alpha(1f).translationY(0f).setDuration(ENTER_MS).setInterpolator(EASE) }
    }

    /** Cuándo se ha tocado por última vez algo del teclado. */
    var touchedAt = 0L
        private set

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        touchedAt = event.eventTime
        return super.dispatchTouchEvent(event)
    }

    /** Píxeles de más por abajo; ver `MeaCulpaService.nudge`. */
    var slack = 0
        set(value) { if (field != value) { field = value; requestLayout() } }

    /**
     * Margen inferior para la barra de navegación. Llega con la ventana ya medida, y en esa pasada
     * el sistema no la deja crecer: hay que volver a pedirlo después o las teclas saldrían aplastadas.
     */
    var bottomInset = 0
        set(value) { if (field != value) { field = value; requestLayout(); post { requestLayout() } } }

    /** Lo que se comen por los lados la cámara o la barra de navegación, con el móvil apaisado. */
    var leftInset = 0
        set(value) { if (field != value) { field = value; requestLayout() } }
    var rightInset = 0
        set(value) { if (field != value) { field = value; requestLayout() } }

    var pose = Pose()
        set(value) {
            if (field == value) return
            field = value
            keys.heightPercent = value.height
            requestLayout()
        }

    /** A qué lado mira el hueco de los botones. */
    var hand = Hand.BOTH
        set(value) { if (field != value) { field = value; requestLayout() } }

    /** Suelto por la pantalla: con esquinas, sombra y un asa por debajo, y sin barra de navegación que esquivar. */
    var floating = false
        set(value) {
            if (field == value) return
            field = value
            val radius = if (value) RADIUS * density else 0f
            background = GradientDrawable().apply { setColor(palette.background); cornerRadius = radius }
            // En oscuro la sombra no se ve: el borde es lo que lo separa de la app.
            foreground = if (value) GradientDrawable().apply { cornerRadius = radius; setStroke(max(1, density.roundToInt()), alpha(palette.outline, 0.6f)) } else null
            clipToOutline = value
            elevation = if (value) ELEVATION * density else 0f
            if (value) addView(grip) else removeView(grip)
        }

    val grip = Grip(context, palette) { listener?.onDock() }

    /** El aire de debajo se toca como la última fila: el dedo que va a la barra cae a menudo justo por debajo. */
    @SuppressLint("ClickableViewAccessibility")
    private val hem = object : View(context) {
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN && keys.visibility != VISIBLE) return false
            event.offsetLocation(0f, keys.height.toFloat())
            keys.dispatchTouchEvent(event)
            event.offsetLocation(0f, -keys.height.toFloat())
            return true
        }
    }

    private val density = resources.displayMetrics.density
    private val painter = KeyboardPainter(context, palette)
    private val full = side(R.drawable.ic_full_size, R.string.deck_full) { listener?.onHand(Hand.BOTH) }
    private val swap = side(R.drawable.ic_chevron_left, R.string.deck_to_left) { listener?.onHand(if (hand == Hand.LEFT) Hand.RIGHT else Hand.LEFT) }
    private val resize = side(R.drawable.ic_resize, R.string.deck_resize) { listener?.onResize() }
    private val sides = listOf(full, swap, resize)

    private fun side(icon: Int, label: Int, onClick: () -> Unit) =
        RoundButton(context, painter, icon, context.getString(label), 36f, palette.key, palette.text, palette.keyPressed, onClick)

    /** Lo que ocupan la barra, la tira y las teclas. */
    val body = Rect()

    /** Alto que pueden tener las teclas sin tapar toda la app, en píxeles. */
    var keyRoom = 0
        private set

    init {
        setBackgroundColor(palette.background)
        hasten()
        // Los globos de la primera fila se dibujan sobre la tira.
        clipChildren = false
        addView(strip)
        addView(keys)
        addView(hem)
        sides.forEach(::addView)
    }

    private fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
    private val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
    /** Aire bajo la última fila; con el móvil apaisado no sobra sitio para él. */
    private val pad get() = ((if (resources.configuration.run { screenWidthDp > screenHeightDp }) 2 else 15) * density).toInt()

    /** Lo más que puede medir, para que con todo al máximo y en apaisado aún se vea algo de la app. */
    private val tallest get() = (resources.configuration.screenHeightDp * density * 0.86f).toInt()

    /** Alto que tendrá al volver a anclarse en un hueco de [width] píxeles, con [lift] dp de aire por debajo. */
    fun dockedHeight(width: Int, lift: Int) =
        (bar?.measuredHeight ?: 0) + strip.measuredHeight + keys.heightFor(width).toInt() + pad + (lift * density).roundToInt() + bottomInset

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        val across = width - if (floating) 0 else leftInset + rightInset
        val w = exactly((across * pose.share).roundToInt())
        bar?.measure(w, free)
        strip.measure(w, free)
        if (floating) grip.measure(w, free)
        val under = if (floating) grip.measuredHeight else pad + bottomInset
        val rest = (bar?.measuredHeight ?: 0) + strip.measuredHeight + under
        keyRoom = tallest - rest
        keys.fullWidth = if (floating) 0 else across
        keys.measure(w, MeasureSpec.makeMeasureSpec(max(0, keyRoom), MeasureSpec.AT_MOST))
        panel?.let {
            val room = keys.measuredHeight + if (it.coversStrip) strip.measuredHeight else 0
            it.view.measure(w, exactly(room))
        }
        val lift = if (floating) 0 else min((pose.lift * density).roundToInt(), keyRoom - keys.measuredHeight)
        setMeasuredDimension(width, rest + keys.measuredHeight + lift + if (floating) 0 else slack)

        val gap = across - strip.measuredWidth
        sides.forEach { if (gap > 0) it.measure(exactly(min(gap, (48 * density).toInt())), exactly((48 * density).toInt())) }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val from = if (floating) 0 else leftInset
        val gap = r - l - (if (floating) 0 else leftInset + rightInset) - strip.measuredWidth
        val x = from + (gap * pose.anchor).roundToInt()
        val end = x + strip.measuredWidth
        var y = 0
        bar?.let { it.layout(x, 0, end, it.measuredHeight); y = it.measuredHeight }
        val top = y + strip.measuredHeight
        val bottom = top + keys.measuredHeight
        strip.layout(x, y, end, top)
        keys.layout(x, top, end, bottom)
        hem.layout(x, bottom, end, if (floating) bottom else bottom + pad)
        panel?.let { it.view.layout(x, if (it.coversStrip) y else top, end, bottom) }
        if (floating) grip.layout(0, bottom, r - l, bottom + grip.measuredHeight)
        body.set(x, 0, end, bottom)
        placeSides(from, r - l - from - if (floating) 0 else rightInset, gap)
    }

    /** Los tres botones del hueco: a la altura de la primera fila, del centro y de la última. */
    private fun placeSides(from: Int, across: Int, gap: Int) {
        // Sin tamaño no se ven, no se tocan y el lector de pantalla se los salta.
        if (gap <= 0 || hand == Hand.BOTH) return sides.forEach { it.layout(0, 0, 0, 0) }
        val toLeft = hand == Hand.RIGHT
        swap.icon = if (toLeft) R.drawable.ic_chevron_left else R.drawable.ic_chevron_right
        swap.contentDescription = context.getString(if (toLeft) R.string.deck_to_left else R.string.deck_to_right)
        val reach = min(60 * density, gap / 2f)
        val cx = if (toLeft) from + reach else from + across - reach
        // Aparecen según se les hace sitio.
        val alpha = min(gap / (across * 0.08f), if (toLeft) pose.anchor else 1 - pose.anchor).coerceIn(0f, 1f)
        val rows = keys.painter.unitY.takeIf { it > 1f }?.let { (keys.height / it).roundToInt() } ?: 4
        val row = keys.height / rows / 2f
        val cy = keys.top + keys.height / 2f
        val spread = max(row, 18 * density).let { keys.height / 2f - it }
        sides.forEachIndexed { i, button ->
            button.alpha = alpha
            val left = (cx - button.measuredWidth / 2f).roundToInt()
            val top = (cy + (i - 1) * spread - button.measuredHeight / 2f).roundToInt()
            button.layout(left, top, left + button.measuredWidth, top + button.measuredHeight)
        }
    }

    companion object {
        const val RADIUS = 20f
        const val ELEVATION = 8f
        private const val RISE = 12f
    }
}

/** Botón redondo, o cuadrado con las esquinas redondeadas, con un icono en el centro. Medidas en dp. */
@SuppressLint("ViewConstructor")
class RoundButton(
    context: Context, private val painter: KeyboardPainter, icon: Int, label: String, private val size: Float,
    private val color: Int, private val ink: Int, private val pressedColor: Int, onClick: () -> Unit, private val radius: Float = size / 2, private val iconSize: Float = 24f,
) : View(context) {
    private val density = resources.displayMetrics.density

    var icon = icon
        set(value) { if (field != value) { field = value; invalidate() } }

    init {
        contentDescription = label
        isClickable = true
        setOnClickListener { onClick() }
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    override fun onDraw(canvas: Canvas) {
        // En un hueco más estrecho que el botón, el círculo se encoge con él.
        val d = min(size * density, min(width, height) - 2 * density)
        val x = width / 2f
        val y = height / 2f
        painter.bubble(canvas, RectF(x - d / 2, y - d / 2, x + d / 2, y + d / 2), radius * d / size, if (isPressed) pressedColor else color, false)
        painter.icon(canvas, icon, x, y, min(iconSize * density, d * 0.72f), ink)
    }
}

/** La franja inferior del teclado flotante: anclar, arrastrar para moverlo y, en la esquina, estirarlo. */
@SuppressLint("ViewConstructor")
class Grip(context: Context, private val palette: Palette, onDock: () -> Unit) : ViewGroup(context) {
    private val density = resources.displayMetrics.density
    private val painter = KeyboardPainter(context, palette)
    private val dock = RoundButton(context, painter, R.drawable.ic_dock, context.getString(R.string.deck_dock), 28f, 0, palette.muted, palette.keyPressed, onDock, iconSize = 20f)
    /** Para mover: toda la franja menos los extremos, con una rayita en el centro. */
    val handle = View(context).apply { contentDescription = context.getString(R.string.deck_move) }
    val corner = View(context).apply { contentDescription = context.getString(R.string.deck_stretch) }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3 * density
        color = palette.muted
    }

    /** Al soltarlo aquí, se ancla. */
    var docking = false
        set(value) { if (field != value) { field = value; invalidate() } }

    init {
        setWillNotDraw(false)
        listOf(handle, dock, corner).forEach(::addView)
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), (HEIGHT * density).toInt())

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val end = (52 * density).toInt()
        val h = b - t
        dock.layout(0, 0, end, h)
        handle.layout(end, 0, r - l - end, h)
        corner.layout(r - l - end, 0, r - l, h)
    }

    override fun onDraw(canvas: Canvas) {
        val x = width / 2f
        val y = height / 2f
        val half = (if (docking) 22 else 16) * density
        painter.line(canvas, x - half, y, x + half, y, 4 * density, if (docking) palette.accent else palette.muted)
        // El tirador sigue la curva de la esquina.
        val inset = 7 * density
        val radius = KeyboardDeck.RADIUS * density - inset
        canvas.drawArc(width - inset - 2 * radius, height - inset - 2 * radius, width - inset, height - inset, 8f, 74f, false, arc)
    }

    private companion object { const val HEIGHT = 32f }
}
