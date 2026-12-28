package io.github.ignaciopmon.meaculpa.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import io.github.ignaciopmon.meaculpa.R
import kotlin.math.max
import kotlin.math.min

/** De dónde se está tirando: un borde, o el botón del centro, que lo mueve entero. */
enum class Edge(val label: Int) {
    TOP(R.string.deck_edge_top), BOTTOM(R.string.deck_edge_bottom), LEFT(R.string.deck_edge_left), RIGHT(R.string.deck_edge_right), MOVE(R.string.deck_move)
}

/**
 * Sigue un dedo por la pantalla y da lo recorrido desde que bajó. No sirven las coordenadas de la
 * vista, porque la vista se mueve con él.
 */
class Dragger(private val start: () -> Unit, private val move: (dx: Float, dy: Float) -> Unit, private val end: () -> Unit) : View.OnTouchListener {
    private var finger = MotionEvent.INVALID_POINTER_ID
    private var x = 0f
    private var y = 0f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                finger = event.getPointerId(0)
                x = event.rawX
                y = event.rawY
                start()
            }
            MotionEvent.ACTION_MOVE -> follow(event)
            MotionEvent.ACTION_POINTER_UP -> if (event.getPointerId(event.actionIndex) == finger) finish(event)
            MotionEvent.ACTION_UP -> finish(event)
            MotionEvent.ACTION_CANCEL -> if (finger != MotionEvent.INVALID_POINTER_ID) { finger = MotionEvent.INVALID_POINTER_ID; end() }
        }
        return true
    }

    private fun follow(event: MotionEvent) {
        val i = event.findPointerIndex(finger)
        if (i >= 0) move(event.getX(i) + event.rawX - event.x - x, event.getY(i) + event.rawY - event.y - y)
    }

    private fun finish(event: MotionEvent) {
        if (finger == MotionEvent.INVALID_POINTER_ID) return
        follow(event)
        finger = MotionEvent.INVALID_POINTER_ID
        end()
    }
}

/**
 * Lo que tapa el teclado mientras se le cambia el tamaño: un velo, un marco con un tirador en cada
 * borde y, en el centro, restablecer, mover y listo.
 */
@SuppressLint("ViewConstructor")
class ResizeOverlay(context: Context, private val palette: Palette, private val listener: Listener) : ViewGroup(context) {
    interface Listener {
        fun onGrab(edge: Edge)
        /** Lo recorrido desde que se agarró, en píxeles. */
        fun onPull(edge: Edge, dx: Float, dy: Float)
        fun onDrop(edge: Edge)
        fun onReset()
        fun onDone()
    }

    private val density = resources.displayMetrics.density
    private val painter = KeyboardPainter(context, palette)
    private val veil = alpha(Color.BLACK, if (palette.dark) 0.7f else 0.6f)
    // En claro el color principal es oscuro y sobre el velo no destacaría.
    private val tint = if (palette.dark) mix(palette.accent, Color.BLACK, 0.27f) else palette.tonal
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    /** El teclado dentro de la capa. */
    val frame = Rect()

    /** Los bordes de los que se puede tirar ahora. */
    var edges = emptySet<Edge>()

    /** Esquinas del velo, para no salirse de las del teclado flotante. */
    var corner = 0f

    private val reset = square(R.drawable.ic_restart, R.string.deck_reset) { listener.onReset() }
    private val done = square(R.drawable.ic_check, R.string.deck_done) { listener.onDone() }
    private val handles = Edge.entries.associateWith { edge ->
        val view = if (edge == Edge.MOVE) RoundButton(context, painter, R.drawable.ic_move, "", 48f, palette.special, palette.onSpecial, palette.keyPressed, {}) else View(context)
        view.contentDescription = context.getString(edge.label)
        view.setOnTouchListener(Dragger({ listener.onGrab(edge) }, { dx, dy -> listener.onPull(edge, dx, dy) }, { listener.onDrop(edge) }))
        view
    }

    private fun square(icon: Int, label: Int, onClick: () -> Unit) =
        RoundButton(context, painter, icon, context.getString(label), 60f, palette.accent, palette.onAccent, mix(palette.accent, palette.onAccent, 0.16f), onClick, radius = 20f)

    init {
        setWillNotDraw(false)
        // Lo que no sea un botón no debe llegar a las teclas de debajo.
        isClickable = true
        addView(reset)
        addView(done)
        handles.values.forEach(::addView)
    }

    /** La coloca quien la contiene, con [frame], [edges] y [corner] ya puestos. */
    fun cover(box: Rect) {
        forceLayout()
        measure(MeasureSpec.makeMeasureSpec(box.width(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(box.height(), MeasureSpec.EXACTLY))
        layout(box.left, box.top, box.right, box.bottom)
        invalidate()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec))

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val dp = density
        val cx = frame.exactCenterX()
        val cy = frame.exactCenterY()
        fun put(view: View, x: Float, y: Float, w: Float, h: Float) {
            view.layout((x - w / 2).toInt(), (y - h / 2).toInt(), (x + w / 2).toInt(), (y + h / 2).toInt())
        }
        // Con el teclado muy estrecho se juntan, para no pisar los tiradores de los lados.
        val gap = max(4 * dp, min(32 * dp, (frame.width() - 2 * 20 * dp - (60 + 48 + 60) * dp) / 2))
        val away = 24 * dp + gap + 30 * dp
        put(reset, cx - away, cy, 62 * dp, 62 * dp)
        put(done, cx + away, cy, 62 * dp, 62 * dp)
        for ((edge, view) in handles) when {
            edge == Edge.MOVE -> put(view, cx, cy, 52 * dp, 52 * dp)
            edge !in edges -> view.layout(0, 0, 0, 0)
            edge == Edge.TOP -> put(view, cx, frame.top + 18 * dp, 96 * dp, 36 * dp)
            edge == Edge.BOTTOM -> put(view, cx, frame.bottom - 18 * dp, 96 * dp, 36 * dp)
            edge == Edge.LEFT -> put(view, frame.left + 12 * dp, cy, 24 * dp, 96 * dp)
            else -> put(view, frame.right - 12 * dp, cy, 24 * dp, 96 * dp)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val dp = density
        painter.bubble(canvas, RectF(0f, 0f, width.toFloat(), height.toFloat()), corner, veil, false)
        val left = frame.left + 3 * dp; val right = frame.right - 3 * dp
        val top = frame.top.toFloat(); val bottom = frame.bottom.toFloat()

        // El marco, fino, con las esquinas más gruesas.
        line.color = alpha(tint, 0.78f)
        line.strokeWidth = 2 * dp
        val radius = 20 * dp
        canvas.drawRoundRect(left + dp, top + dp, right - dp, bottom - dp, radius - dp, radius - dp, line)
        line.color = tint
        line.strokeWidth = 4 * dp
        val arm = 34 * dp
        val r = radius - 2 * dp
        for ((x, sx) in listOf(left + 2 * dp to 1f, right - 2 * dp to -1f)) for ((y, sy) in listOf(top + 2 * dp to 1f, bottom - 2 * dp to -1f)) {
            canvas.drawPath(Path().apply {
                moveTo(x, y + sy * arm)
                lineTo(x, y + sy * r)
                // Un cuarto de círculo casi exacto.
                val k = r * 0.448f
                cubicTo(x, y + sy * k, x + sx * k, y, x + sx * r, y)
                lineTo(x + sx * arm, y)
            }, line)
        }

        // Medios círculos asomando hacia dentro.
        val cx = frame.exactCenterX(); val cy = frame.exactCenterY()
        for (edge in edges) when (edge) {
            Edge.TOP -> half(canvas, cx, top + 2 * dp, 0f)
            Edge.BOTTOM -> half(canvas, cx, bottom - 2 * dp, 180f)
            Edge.LEFT -> half(canvas, left + 2 * dp, cy, 270f)
            Edge.RIGHT -> half(canvas, right - 2 * dp, cy, 90f)
            Edge.MOVE -> Unit
        }
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tint }

    private fun half(canvas: Canvas, x: Float, y: Float, from: Float) {
        val r = 12 * density
        canvas.drawArc(x - r, y - r, x + r, y + r, from, 180f, true, fill)
    }
}
