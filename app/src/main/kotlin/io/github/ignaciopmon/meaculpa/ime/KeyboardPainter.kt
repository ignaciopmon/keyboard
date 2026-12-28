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
class PaintedKey(val key: Key, val path: Path, val bounds: RectF, val cx: Float, val cy: Float)

/**
 * Dibuja el teclado a partir de su geometría. Lo usan el teclado de verdad y los mapas
 * de la app, para que en los dos sitios se vea lo mismo.
 */
class KeyboardPainter(private val context: Context, var palette: Palette) {
    private val density = context.resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val icons = HashMap<Int, Drawable>()
    private val fonts = Fonts.of(context)
    val regular: Typeface get() = fonts.regular
    val medium: Typeface get() = fonts.medium

    /** Dibuja cada tecla con el contorno aprendido; si no, rectas y todas iguales. */
    var molded = false
    var shape = KeyShape.CLASSIC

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
        // Proporciones medidas sobre el teclado de Google: tecla de 35,4 dp cada 40,8 y de 57 cada 69.
        val gapX = min(4f * density, unitX * 0.066f)
        val gapY = min(6f * density, unitY * 0.086f)
        val radius = min(6f * density, min(unitX, unitY) * 0.2f)
        keys = geometry.layout.rows.flatMapIndexed { r, row ->
            row.mapIndexed { i, key ->
                val straight = RectF(
                    toPxX(key.left) + gapX, toPxY(key.row.toFloat()) + gapY, toPxX(key.right) - gapX, toPxY(key.row + 1f) - gapY,
                )
                val path = if (molded) {
                    val o = geometry.outline(r, i)
                    blob(toPx(o.top, gapX, gapY), toPx(o.bottom, gapX, -gapY), radius)
                } else {
                    val pill = shape == KeyShape.ROUND || key.kind == KeyKind.ENTER || key.id == "page"
                    val round = if (pill) min(straight.width(), straight.height()) / 2f else radius
                    Path().apply { addRoundRect(straight, round, round, Path.Direction.CW) }
                }
                PaintedKey(key, path, straight, toPxX(key.cx), toPxY(key.cy))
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

    fun fill(canvas: Canvas, path: Path, color: Int) {
        fill.style = Paint.Style.FILL
        fill.color = color
        canvas.drawPath(path, fill)
    }

    fun outline(canvas: Canvas, painted: PaintedKey, color: Int, width: Float) {
        fill.style = Paint.Style.STROKE
        fill.strokeWidth = width
        fill.color = color
        canvas.drawPath(painted.path, fill)
    }

    /** Texto centrado en ([x], [y]). */
    fun text(canvas: Canvas, text: String, x: Float, y: Float, size: Float, color: Int, face: Typeface = regular) {
        label.typeface = face
        label.textSize = size
        label.color = color
        canvas.drawText(text, x, y - (label.ascent() + label.descent()) / 2f, label)
    }

    /** Texto con las mayúsculas y cifras centradas en [y], como las letras de las teclas. */
    fun letter(canvas: Canvas, text: String, x: Float, y: Float, size: Float, color: Int, face: Typeface = regular) {
        label.typeface = face
        label.textSize = size
        label.color = color
        canvas.drawText(text, x, y + size * CAP / 2f, label)
    }

    fun measure(text: String, size: Float, face: Typeface = regular): Float {
        label.typeface = face
        label.textSize = size
        return label.measureText(text)
    }

    /** [text] recortado con «…» para caber en [room]. */
    fun fit(text: String, size: Float, room: Float, face: Typeface = regular): String {
        if (measure(text, size, face) <= room) return text
        val n = label.breakText(text, true, room - label.measureText("…"), null)
        return text.take(n).trimEnd() + "…"
    }

    fun icon(canvas: Canvas, id: Int, x: Float, y: Float, size: Float, color: Int) {
        val drawable = icons.getOrPut(id) { context.getDrawable(id)!!.mutate() }
        drawable.setTint(color)
        val h = size / 2f
        drawable.setBounds((x - h).toInt(), (y - h).toInt(), (x + h).toInt(), (y + h).toInt())
        drawable.draw(canvas)
    }

    /** Tamaño de la letra de las teclas. */
    val labelSize get() = min(unitX * 0.66f, unitY * 0.392f)

    fun baseColor(key: Key) = if (isPlain(key)) palette.key else palette.special
    fun ink(key: Key) = if (isPlain(key)) palette.text else palette.onSpecial

    private fun isPlain(key: Key) = key.kind == KeyKind.EMOJI || key.kind == KeyKind.SPACE || key.id == "pad" ||
        key.kind == KeyKind.CHAR && !(key.width == 1f && key.id[0] in ",.<>" && (key.left == 1.5f || key.left == 7.5f))

    fun bubble(canvas: Canvas, rect: RectF, radius: Float, color: Int, shadow: Boolean = true) {
        fill.style = Paint.Style.FILL
        fill.color = color
        if (shadow) fill.setShadowLayer(4f * density, 0f, 1.5f * density, 0x40000000)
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
        /** Alto de las mayúsculas de Google Sans Flex respecto al cuerpo. */
        private const val CAP = 0.716f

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
