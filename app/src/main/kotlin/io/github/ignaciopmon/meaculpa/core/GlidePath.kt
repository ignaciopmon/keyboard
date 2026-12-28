package io.github.ignaciopmon.meaculpa.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ln
import kotlin.math.sqrt

internal fun span(x: Float, y: Float) = sqrt(x * x + y * y)

/**
 * Un trazo troceado en pasos igual de largos, para que dé lo mismo cuántos puntos por segundo da la
 * pantalla, y lo que hace el dedo en cada uno: cuánto se entretiene y cuánto gira.
 */
internal class GlidePath {
    var size = 0
        private set
    /** Lo largo que es cada paso; mientras el dedo sigue abajo es siempre el mismo. */
    var step = STEP
        private set
    val x = FloatArray(MAX)
    val y = FloatArray(MAX)
    /** Tiempo pasado en este trozo comparado con los demás, en logaritmo: positivo si se entretiene. */
    val slow = FloatArray(MAX)
    /** Cuánto más se entretiene aquí que un poco antes y un poco después. */
    val pause = FloatArray(MAX)
    /** Hacia dónde venía y hacia dónde va. */
    val inX = FloatArray(MAX)
    val inY = FloatArray(MAX)
    val outX = FloatArray(MAX)
    val outY = FloatArray(MAX)
    val goX = FloatArray(MAX)
    val goY = FloatArray(MAX)
    /** De 0 (sigue recto) a 1 (da la vuelta), mirando de cerca y de algo más lejos. */
    val turn = FloatArray(MAX)
    val bend = FloatArray(MAX)
    /** El giro con su signo, en radianes. */
    val angle = FloatArray(MAX)
    /** Lo despacio que va todo el trazo, en logaritmo. */
    var pace = 0f
        private set

    private var px = FloatArray(256)
    private var py = FloatArray(256)
    private var far = FloatArray(256)
    private var time = FloatArray(256)

    fun load(trail: Trail, live: Boolean) {
        val n = settle(trail)
        size = 0
        if (n == 0) return
        val length = far[n - 1]
        var steps = if (length > 0.02f) maxOf(1, Math.round(length / STEP)) else 0
        step = if (steps == 0 || live && steps < MAX) STEP else {
            steps = minOf(steps, MAX - 1)
            length / steps
        }
        size = steps + 1
        place(n, length)
        clock(n)
        for (i in 0 until size) follow(i)
    }

    /** Quita los temblores: con el dedo casi quieto, los puntos bailan y parecería que recorre camino. */
    private fun settle(trail: Trail): Int {
        if (px.size < trail.size) { px = FloatArray(trail.size); py = FloatArray(trail.size); far = FloatArray(trail.size); time = FloatArray(trail.size) }
        var n = 0
        for (i in 0 until trail.size) {
            val x = trail.x[i]
            val y = trail.y[i]
            if (!(abs(x) < 1e4f && abs(y) < 1e4f)) continue
            val d = if (n == 0) 0f else span(x - px[n - 1], y - py[n - 1])
            if (n == 0 || d >= TREMOR || i == trail.size - 1 && d > 1e-4f) {
                px[n] = x; py[n] = y
                far[n] = if (n == 0) 0f else far[n - 1] + d
                time[n] = trail.at[i].toFloat()
                n++
            } else if (i == trail.size - 1) time[n - 1] = maxOf(time[n - 1], trail.at[i].toFloat())
        }
        return n
    }

    private fun place(n: Int, length: Float) {
        var s = 0
        for (i in 0 until size) {
            if (n == 1) { x[i] = px[0]; y[i] = py[0]; continue }
            val at = if (i == size - 1) length else i * step
            while (s < n - 2 && far[s + 1] < at) s++
            val t = ((at - far[s]) / (far[s + 1] - far[s])).coerceIn(0f, 1f)
            x[i] = px[s] + t * (px[s + 1] - px[s])
            y[i] = py[s] + t * (py[s + 1] - py[s])
        }
    }

    /** Reparte el tiempo entre los trozos. */
    private fun clock(n: Int) {
        val last = size - 1
        slow.fill(0f, 0, size)
        pause.fill(0f, 0, size)
        pace = 0f
        val total = time[n - 1] - time[0]
        if (last == 0 || total <= 0) return
        for (s in 0 until n - 1) {
            val end = far[s + 1]
            val rate = maxOf(0f, time[s + 1] - time[s]) / (end - far[s])
            var from = far[s]
            var i = minOf(last, (from / step + 0.5f).toInt())
            while (true) {
                val to = if (i == last) end else minOf(end, (i + 0.5f) * step)
                if (to > from) { slow[i] += rate * (to - from); from = to }
                if (i == last || to >= end) break
                i++
            }
        }
        val mean = total / size
        // Más deprisa o más despacio que nadie que se haya visto, las redes dirían cualquier cosa.
        pace = ln(mean / step / 60).coerceIn(-1.4f, 2.5f)
        for (i in 0..last) {
            // El primero y el último son medio trozo.
            val own = slow[i] * if (i == 0 || i == last) 2f else 1f
            slow[i] = ln((own + 0.05f * mean) / (1.05f * mean)).coerceIn(-2.5f, 2.5f)
        }
        for (i in 0..last) pause[i] = slow[i] - (slow[maxOf(0, i - 3)] + slow[minOf(last, i + 3)]) / 2
    }

    private fun follow(i: Int) {
        val last = size - 1
        inX[i] = 0f; inY[i] = 0f; outX[i] = 0f; outY[i] = 0f
        if (i > 0) aim(maxOf(0, i - NEAR), i, inX, inY, i)
        if (i < last) aim(i, minOf(last, i + NEAR), outX, outY, i)
        aim(maxOf(0, i - 1), minOf(last, i + 1), goX, goY, i)
        turn[i] = 0f; bend[i] = 0f; angle[i] = 0f
        if (i == 0 || i == last) return
        val cos = inX[i] * outX[i] + inY[i] * outY[i]
        turn[i] = (1 - cos) / 2
        angle[i] = atan2(inX[i] * outY[i] - inY[i] * outX[i], cos)
        val a = maxOf(0, i - WIDE)
        val b = minOf(last, i + WIDE)
        val ux = x[i] - x[a]
        val uy = y[i] - y[a]
        val vx = x[b] - x[i]
        val vy = y[b] - y[i]
        val size = span(ux, uy) * span(vx, vy)
        bend[i] = (1 - if (size > 1e-6f) (ux * vx + uy * vy) / size else 0f) / 2
    }

    private fun aim(from: Int, to: Int, dx: FloatArray, dy: FloatArray, i: Int) {
        val u = x[to] - x[from]
        val v = y[to] - y[from]
        val d = span(u, v)
        dx[i] = if (d > 1e-4f) u / d else 0f
        dy[i] = if (d > 1e-4f) v / d else 0f
    }

    companion object {
        const val MAX = 200
        /** En anchos de tecla. */
        const val STEP = 0.35f
        private const val TREMOR = 0.08f
        private const val NEAR = 2
        private const val WIDE = 4
        /** Trozos hacia delante que hay que ver para saberlo todo de uno. */
        const val AHEAD = WIDE
    }
}
