package io.github.ignaciopmon.meaculpa.ime

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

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
    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        // Cada tramo sustituye al anterior donde se pisan: sumando transparencias se verían las juntas.
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
    }

    fun clear() {
        first = 0
        end = 0
        liftedAt = 0
    }

    /** Punto en píxeles por el que ha pasado el dedo en el instante [now]. */
    fun add(px: Float, py: Float, now: Long) {
        if (end > first && hypot(px - x[end - 1], py - y[end - 1]) < 1.5f * density) return
        if (end == SIZE) {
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
        val fade = if (liftedAt == 0L) 1f else 1f - (now - liftedAt) / FADE_MS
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
        val layer = canvas.saveLayer(left - edge, top - edge, right + edge, bottom + edge, null)
        // De punto medio a punto medio, con cada punto de guía: así las curvas no salen a trozos.
        var fromX = x[first]; var fromY = y[first]
        for (i in first + 1 until end) {
            val last = i == end - 1
            val toX = if (last) x[i] else (x[i] + x[i + 1]) / 2
            val toY = if (last) y[i] else (y[i] + y[i + 1]) / 2
            val young = 1f - (now - at[i]) / LIFE_MS
            path.rewind()
            path.moveTo(fromX, fromY)
            path.quadTo(x[i], y[i], toX, toY)
            paint.strokeWidth = (TAIL + (HEAD - TAIL) * young) * density
            paint.color = alpha(color, ALPHA * min(1f, 1.6f * young) * fade)
            canvas.drawPath(path, paint)
            fromX = toX; fromY = toY
        }
        canvas.restoreToCount(layer)
        return true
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
    }
}
