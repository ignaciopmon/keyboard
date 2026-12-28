package io.github.ignaciopmon.meaculpa.ime

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.os.Build
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * El rastro del dedo al escribir deslizando: una cinta que se afina y se apaga hacia la cola. No crea
 * ningún objeto al dibujar, que mientras se desliza es en cada fotograma.
 */
class Ink(private val density: Float) {
    private val x = FloatArray(SIZE)
    private val y = FloatArray(SIZE)
    private val at = LongArray(SIZE)
    private var first = 0
    private var end = 0
    private var liftedAt = 0L

    fun clear() {
        first = 0
        end = 0
        liftedAt = 0
    }

    /** Punto en píxeles por el que ha pasado el dedo en el instante [now]. */
    fun add(px: Float, py: Float, now: Long) {
        if (end > first && hypot(px - x[end - 1], py - y[end - 1]) < 1.5f * density) return
        if (end - first >= 2 && hypot(x[end - 1] - x[end - 2], y[end - 1] - y[end - 2]) < GAP * density) {
            // El último va bajo el dedo: mientras siga pegado al anterior se mueve, en vez de sumar otro.
            end--
        } else if (end == SIZE) {
            // Lleno: se pierde lo ya apagado o, si no hay nada, la mitad más vieja.
            val from = if (first > 0) first else SIZE / 2
            x.copyInto(x, 0, from, end)
            y.copyInto(y, 0, from, end)
            at.copyInto(at, 0, from, end)
            end -= from
            first = 0
        }
        x[end] = px
        y[end] = py
        at[end] = now
        end++
    }

    /** Se ha levantado el dedo: lo que quede se apaga a la vez. */
    fun lift(now: Long) { liftedAt = now }

    /** Dibuja lo que se vea en [now]; false si ya no queda nada. */
    fun draw(canvas: Canvas, color: Int, now: Long): Boolean {
        val fade = if (liftedAt == 0L) 1f else min(1f, 1f - (now - liftedAt) / FADE_MS)
        while (first < end && now - at[first] >= LIFE_MS) first++
        if (fade <= 0f || first == end) {
            if (liftedAt != 0L) clear()
            return false
        }
        if (end - first < 2) return true

        var left = x[first]; var top = y[first]; var right = left; var bottom = top
        for (i in first + 1 until end) {
            left = min(left, x[i]); right = max(right, x[i]); top = min(top, y[i]); bottom = max(bottom, y[i])
        }
        val edge = HEAD * density
        // La transparencia va en la capa: donde el trazo se cruza consigo mismo no puede oscurecerse.
        val layer = canvas.saveLayerAlpha(left - edge, top - edge, right + edge, bottom + edge, (255 * ALPHA * fade).toInt())
        // Hasta Android 10 la GPU no sabe de vértices.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ribbon(canvas, color, now) else strokes(canvas, color, now)
        canvas.restoreToCount(layer)
        return true
    }

    private fun young(i: Int, now: Long) = min(1f, 1f - (now - at[i]) / LIFE_MS)

    // --- La cinta: de una vez, con el color y el ancho en cada vértice ------------------------------

    // Cada sección cruza el trazo con cuatro vértices: los dos bordes, ya transparentes, y donde empieza el color.
    private val points by lazy { FloatArray(SECTIONS * 8) }
    private val colors by lazy { IntArray(SECTIONS * 4) }
    private val triangles by lazy {
        ShortArray((SECTIONS - 1) * 18).also { out ->
            var n = 0
            for (section in 0 until SECTIONS - 1) for (band in 0..2) {
                val a = section * 4 + band
                for (v in intArrayOf(a, a + 1, a + 4, a + 1, a + 5, a + 4)) out[n++] = v.toShort()
            }
        }
    }
    private val white = Paint().apply { color = Color.WHITE }
    private var sections = 0
    private var dirX = 0f
    private var dirY = 0f
    private var tint = 0

    private fun ribbon(canvas: Canvas, color: Int, now: Long) {
        sections = 0
        tint = color
        // De punto medio a punto medio, con cada punto de guía: así las curvas no salen a trozos.
        var fromX = x[first]; var fromY = y[first]
        var fromYoung = young(first, now)
        val firstX = x[first + 1] - fromX; val firstY = y[first + 1] - fromY
        val long = max(1e-3f, hypot(firstX, firstY))
        dirX = firstX / long; dirY = firstY / long
        for (i in -CAP..0) cap(i, fromX, fromY, fromYoung)
        for (i in first + 1 until end) {
            val last = i == end - 1
            val toX = if (last) x[i] else (x[i] + x[i + 1]) / 2
            val toY = if (last) y[i] else (y[i] + y[i + 1]) / 2
            val toYoung = if (last) young(i, now) else (young(i, now) + young(i + 1, now)) / 2
            val inX = x[i] - fromX; val inY = y[i] - fromY
            val outX = toX - x[i]; val outY = toY - y[i]
            val lengths = hypot(inX, inY) * hypot(outX, outY)
            val straight = if (lengths == 0f) 1f else (inX * outX + inY * outY) / lengths
            val steps = if (straight > 0.97f) 1 else if (straight > 0.5f) 3 else 6
            for (step in 1..steps) {
                val t = step / steps.toFloat()
                val s = 1f - t
                if (last) turn(inX, inY, toX, toY, toYoung) else turn(
                    inX * s + outX * t, inY * s + outY * t,
                    fromX * s * s + x[i] * 2 * s * t + toX * t * t, fromY * s * s + y[i] * 2 * s * t + toY * t * t,
                    fromYoung + (toYoung - fromYoung) * t,
                )
            }
            fromX = toX; fromY = toY; fromYoung = toYoung
        }
        for (i in 1..CAP) cap(i, fromX, fromY, fromYoung)
        canvas.drawVertices(
            Canvas.VertexMode.TRIANGLES, sections * 8, points, 0, null, 0, colors, 0, triangles, 0, (sections - 1) * 18, white,
        )
    }

    /** Sigue hasta ([px], [py]) yendo hacia ([toX], [toY]); si se da la vuelta, gira sobre el sitio. */
    private fun turn(toX: Float, toY: Float, px: Float, py: Float, young: Float) {
        val long = hypot(toX, toY)
        if (long > 1e-3f) {
            val nx = toX / long; val ny = toY / long
            val straight = dirX * nx + dirY * ny
            if (straight < 0.8f) {
                val angle = atan2(dirX * ny - dirY * nx, straight)
                val turns = ceil(abs(angle) / 0.6f).toInt()
                val c = cos(angle / turns); val s = sin(angle / turns)
                repeat(turns - 1) {
                    val old = dirX
                    dirX = old * c - dirY * s; dirY = old * s + dirY * c
                    section(px, py, young)
                }
            }
            dirX = nx; dirY = ny
        }
        section(px, py, young)
    }

    /** Un paso de los que redondean los extremos: hasta el cero la cola, y desde él la punta. */
    private fun cap(i: Int, px: Float, py: Float, young: Float) =
        (i * Math.PI.toFloat() / 2 / CAP).let { section(px, py, young, sin(it), cos(it)) }

    /** Un corte del trazo; en los extremos, [ahead] hacia delante y [across] de ancho, en radios. */
    private fun section(px: Float, py: Float, young: Float, ahead: Float = 0f, across: Float = 1f) {
        if (sections == SECTIONS) return
        val half = (TAIL + (HEAD - TAIL) * young) * density / 2
        val v = sections * 8
        for (side in 0..3) {
            // Medio píxel a cada lado del borde: lo que tarda en desvanecerse, que es lo que lo deja liso.
            val radius = if (side == 0 || side == 3) half + 0.5f else half - 0.5f
            val sideways = if (side < 2) radius * across else -radius * across
            points[v + side * 2] = px + dirX * radius * ahead - dirY * sideways
            points[v + side * 2 + 1] = py + dirY * radius * ahead + dirX * sideways
        }
        val c = sections * 4
        colors[c] = alpha(tint, 0f)
        colors[c + 1] = alpha(tint, min(1f, 1.6f * young))
        colors[c + 2] = colors[c + 1]
        colors[c + 3] = colors[c]
        sections++
    }

    // --- Y en los Android que no saben de vértices, tramo a tramo ----------------------------------

    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        // Cada tramo sustituye al anterior donde se pisan: sumando transparencias se verían las juntas.
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
    }

    private fun strokes(canvas: Canvas, color: Int, now: Long) {
        var fromX = x[first]; var fromY = y[first]
        for (i in first + 1 until end) {
            val last = i == end - 1
            val toX = if (last) x[i] else (x[i] + x[i + 1]) / 2
            val toY = if (last) y[i] else (y[i] + y[i + 1]) / 2
            val young = young(i, now)
            path.rewind()
            path.moveTo(fromX, fromY)
            path.quadTo(x[i], y[i], toX, toY)
            paint.strokeWidth = (TAIL + (HEAD - TAIL) * young) * density
            paint.color = alpha(color, min(1f, 1.6f * young))
            canvas.drawPath(path, paint)
            fromX = toX; fromY = toY
        }
    }

    private companion object {
        const val SIZE = 512
        /** Lo que tarda en apagarse un punto con el dedo en marcha, y todo al levantarlo. */
        const val LIFE_MS = 650f
        const val FADE_MS = 300f
        /** Ancho en la punta y en la cola, en dp. */
        const val HEAD = 9f
        const val TAIL = 2f
        const val ALPHA = 0.8f
        /** Lo que separa los puntos, en dp: la curva es la misma con más. */
        const val GAP = 3f
        const val SECTIONS = 1024
        const val CAP = 5
    }
}
