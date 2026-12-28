package io.github.ignaciopmon.meaculpa.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.core.Geometry
import io.github.ignaciopmon.meaculpa.core.Key
import io.github.ignaciopmon.meaculpa.core.KeyKind
import kotlin.math.hypot
import kotlin.math.min

/** Una tecla ya colocada en píxeles. */
class PaintedKey(val key: Key, val path: Path, val cx: Float, val cy: Float, val hintX: Float, val hintY: Float)

/**
 * Dibuja el teclado a partir de su geometría. Lo usan el teclado de verdad y los mapas
 * de la app, para que en los dos sitios se vea lo mismo.
 */
class KeyboardPainter(private val context: Context, var palette: Palette) {
    private val density = context.resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val icons = HashMap<Int, Drawable>()

    var left = 0f; private set
    var top = 0f; private set
    var unitX = 1f; private set
    var unitY = 1f; private set
    var keys: List<PaintedKey> = emptyList(); private set

    fun toUnitX(px: Float) = (px - left) / unitX
    fun toUnitY(px: Float) = (px - top) / unitY
    fun toPxX(x: Float) = left + x * unitX
    fun toPxY(y: Float) = top + y * unitY

    fun place(geometry: Geometry, left: Float, top: Float, unitX: Float, unitY: Float) {
        this.left = left; this.top = top; this.unitX = unitX; this.unitY = unitY
        val gapX = min(2.2f * density, unitX * 0.07f)
        val gapY = min(3.2f * density, unitY * 0.07f)
        val radius = min(9f * density, min(unitX, unitY) * 0.27f)
        keys = geometry.layout.rows.flatMapIndexed { r, row ->
            row.mapIndexed { i, key ->
                val o = geometry.outline(r, i)
                val topPx = toPx(o.top, gapX, gapY)
                val bottomPx = toPx(o.bottom, gapX, -gapY)
                PaintedKey(
                    key, blob(topPx, bottomPx, radius), toPxX(key.cx), toPxY(key.cy),
                    topPx[topPx.size - 2] - unitX * 0.15f, topPx[topPx.size - 1] + unitY * 0.17f,
                )
            }
        }
    }

    private fun toPx(points: FloatArray, gapX: Float, gapY: Float): FloatArray {
        val out = FloatArray(points.size)
        val first = toPxX(points[0]) + gapX
        val last = toPxX(points[points.size - 2]) - gapX
        for (i in points.indices step 2) {
            out[i] = toPxX(points[i]).coerceIn(first, last)
            out[i + 1] = toPxY(points[i + 1]) + gapY
        }
        return out
    }

    /** Contorno cerrado con las esquinas redondeadas y los bordes suavizados. */
    private fun blob(top: FloatArray, bottom: FloatArray, radius: Float): Path {
        val path = Path()
        val n = top.size
        val m = bottom.size
        val tl = 0; val tr = n - 2; val bl = 0; val br = m - 2
        fun toward(ax: Float, ay: Float, bx: Float, by: Float): Pair<Float, Float> {
            val d = hypot(bx - ax, by - ay)
            val t = if (d < 1e-3f) 0f else min(radius, d / 2.2f) / d
            return ax + (bx - ax) * t to ay + (by - ay) * t
        }
        /** Recorre un borde de esquina a esquina, sin los puntos que se come el redondeo. */
        fun edge(p: FloatArray, from: Int, to: Int) {
            val step = if (to > from) 2 else -2
            val (ex, ey) = toward(p[to], p[to + 1], p[from], p[from + 1])
            var lastX = 0f; var lastY = 0f; var pending = false
            var i = from + step
            while (i != to) {
                val inside = Math.abs(p[i] - p[from]) > radius * 1.3f && Math.abs(p[i] - p[to]) > radius * 1.3f
                if (inside) {
                    if (pending) path.quadTo(lastX, lastY, (lastX + p[i]) / 2, (lastY + p[i + 1]) / 2)
                    lastX = p[i]; lastY = p[i + 1]; pending = true
                }
                i += step
            }
            if (pending) path.quadTo(lastX, lastY, ex, ey) else path.lineTo(ex, ey)
        }

        val start = toward(top[tl], top[tl + 1], top[tr], top[tr + 1])
        path.moveTo(start.first, start.second)
        edge(top, tl, tr)
        toward(top[tr], top[tr + 1], bottom[br], bottom[br + 1]).let { path.quadTo(top[tr], top[tr + 1], it.first, it.second) }
        toward(bottom[br], bottom[br + 1], top[tr], top[tr + 1]).let { path.lineTo(it.first, it.second) }
        toward(bottom[br], bottom[br + 1], bottom[bl], bottom[bl + 1]).let { path.quadTo(bottom[br], bottom[br + 1], it.first, it.second) }
        edge(bottom, br, bl)
        toward(bottom[bl], bottom[bl + 1], top[tl], top[tl + 1]).let { path.quadTo(bottom[bl], bottom[bl + 1], it.first, it.second) }
        toward(top[tl], top[tl + 1], bottom[bl], bottom[bl + 1]).let { path.lineTo(it.first, it.second) }
        path.quadTo(top[tl], top[tl + 1], start.first, start.second)
        path.close()
        return path
    }

    fun shape(canvas: Canvas, painted: PaintedKey, color: Int) {
        fill.style = Paint.Style.FILL
        fill.color = color
        canvas.drawPath(painted.path, fill)
    }

    fun outline(canvas: Canvas, painted: PaintedKey, color: Int, width: Float) {
        fill.style = Paint.Style.STROKE
        fill.strokeWidth = width
        fill.color = color
        canvas.drawPath(painted.path, fill)
    }

    fun text(canvas: Canvas, text: String, x: Float, y: Float, size: Float, color: Int, face: Typeface = REGULAR) {
        label.typeface = face
        label.textSize = size
        label.color = color
        canvas.drawText(text, x, y - (label.ascent() + label.descent()) / 2f, label)
    }

    fun measure(text: String, size: Float, face: Typeface = REGULAR): Float {
        label.typeface = face
        label.textSize = size
        return label.measureText(text)
    }

    fun icon(canvas: Canvas, id: Int, x: Float, y: Float, size: Float, color: Int) {
        val drawable = icons.getOrPut(id) { context.getDrawable(id)!!.mutate() }
        drawable.setTint(color)
        val h = size / 2f
        drawable.setBounds((x - h).toInt(), (y - h).toInt(), (x + h).toInt(), (y + h).toInt())
        drawable.draw(canvas)
    }

    /** Tamaño de la letra de las teclas. */
    val labelSize get() = min(unitX * 0.6f, unitY * 0.44f)

    fun baseColor(key: Key) = when (key.kind) {
        KeyKind.CHAR, KeyKind.SPACE -> palette.key
        KeyKind.ENTER -> palette.accent
        else -> palette.special
    }

    fun bubble(canvas: Canvas, rect: RectF, radius: Float, color: Int, shadow: Boolean = true) {
        fill.style = Paint.Style.FILL
        fill.color = color
        if (shadow) fill.setShadowLayer(6f * density, 0f, 2f * density, 0x55000000)
        canvas.drawRoundRect(rect, radius, radius, fill)
        fill.clearShadowLayer()
    }

    fun dot(canvas: Canvas, x: Float, y: Float, radius: Float, color: Int) {
        fill.style = Paint.Style.FILL
        fill.color = color
        canvas.drawCircle(x, y, radius, fill)
    }

    fun ellipse(canvas: Canvas, x: Float, y: Float, rx: Float, ry: Float, color: Int) {
        fill.style = Paint.Style.FILL
        fill.color = color
        canvas.drawOval(x - rx, y - ry, x + rx, y + ry, fill)
    }

    fun line(canvas: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, width: Float, color: Int) {
        fill.style = Paint.Style.STROKE
        fill.strokeCap = Paint.Cap.ROUND
        fill.strokeWidth = width
        fill.color = color
        canvas.drawLine(x0, y0, x1, y1, fill)
    }

    companion object {
        val REGULAR: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

        fun enterIcon(action: EnterAction) = when (action) {
            EnterAction.NEW_LINE -> R.drawable.ic_enter
            EnterAction.GO, EnterAction.NEXT -> R.drawable.ic_next
            EnterAction.SEARCH -> R.drawable.ic_search
            EnterAction.SEND -> R.drawable.ic_send
            EnterAction.DONE -> R.drawable.ic_done
        }
    }
}

enum class EnterAction { NEW_LINE, GO, NEXT, SEARCH, SEND, DONE }

enum class Shift { OFF, ON, LOCK }
