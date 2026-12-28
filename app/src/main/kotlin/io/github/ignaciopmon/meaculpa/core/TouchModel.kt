package io.github.ignaciopmon.meaculpa.core

import kotlin.math.exp
import kotlin.math.sqrt

/** Dónde cae el dedo cuando quieres una tecla: desvío medio y dispersión, en unidades de tecla. */
class KeyFit(@JvmField val dx: Float, @JvmField val dy: Float, @JvmField val sx: Float, @JvmField val sy: Float) {
    fun lerp(to: KeyFit, t: Float) = KeyFit(
        dx + (to.dx - dx) * t, dy + (to.dy - dy) * t, sx + (to.sx - sx) * t, sy + (to.sy - sy) * t,
    )

    companion object {
        const val SIGMA_X = 0.28f
        const val SIGMA_Y = 0.22f
        val FACTORY = KeyFit(0f, 0f, SIGMA_X, SIGMA_Y)
    }
}

/**
 * Lo que el teclado sabe de tus pulgares.
 *
 * De cada tecla guarda solo sumas (cuántos toques, dónde caen de media y cuánto se
 * dispersan); nunca qué se ha escrito. Con pocos datos, cada tecla se apoya en lo que
 * se ha visto en sus vecinas, así que unas decenas de toques ya mueven todo el teclado.
 */
class TouchModel {
    class Stats {
        var n = 0.0
        var x = 0.0
        var y = 0.0
        var xx = 0.0
        var yy = 0.0

        fun add(dx: Double, dy: Double, w: Double) {
            n += w; x += w * dx; y += w * dy; xx += w * dx * dx; yy += w * dy * dy
        }

        fun scale(f: Double) {
            n *= f; x *= f; y *= f; xx *= f; yy *= f
        }
    }

    val stats = HashMap<String, Stats>()

    fun learn(key: Key, x: Float, y: Float, weight: Float) {
        if (!key.learnsY) return
        val dx = key.offsetX(x)
        val dy = y - key.cy
        if (kotlin.math.abs(dx) > MAX_REACH || kotlin.math.abs(dy) > MAX_REACH) return
        val s = stats.getOrPut(key.id) { Stats() }
        s.add(dx.toDouble(), dy.toDouble(), weight.toDouble())
        // Memoria finita: si cambias de forma de escribir, el teclado cambia contigo.
        if (s.n > MEMORY) s.scale(MEMORY / s.n)
    }

    /** Deshace un [learn] anterior: el toque se había atribuido a la tecla equivocada. */
    fun unlearn(key: Key, x: Float, y: Float, weight: Float) {
        val s = stats[key.id] ?: return
        if (s.n - weight < 0.01) {
            stats.remove(key.id)
            return
        }
        s.add(key.offsetX(x).toDouble(), (y - key.cy).toDouble(), -weight.toDouble())
        s.xx = maxOf(s.xx, s.x * s.x / s.n)
        s.yy = maxOf(s.yy, s.y * s.y / s.n)
    }

    fun clear() = stats.clear()

    /** Un ajuste por cada tecla de [layout], en el mismo orden que [KeyLayout.keys]. */
    fun fit(layout: KeyLayout): Array<KeyFit> {
        val keys = layout.keys
        val seen = keys.map { stats[it.id] }
        return Array(keys.size) { i ->
            val key = keys[i]
            if (!key.learnsY) return@Array KeyFit.FACTORY
            var wx = PRIOR_REGION; var wy = PRIOR_REGION
            var rx = 0.0; var ry = 0.0
            for (j in keys.indices) {
                val s = seen[j] ?: continue
                if (j == i) continue
                val ddx = (keys[j].offsetX(key.cx)).toDouble()
                val ddy = (keys[j].cy - key.cy).toDouble()
                val k = exp(-(ddx * ddx + ddy * ddy) / (2 * REACH * REACH))
                if (keys[j].learnsX) { wx += k * s.n; rx += k * s.x }
                wy += k * s.n; ry += k * s.y
            }
            rx /= wx; ry /= wy

            val s = seen[i]
            val n = s?.n ?: 0.0
            val mx = if (key.learnsX) ((s?.x ?: 0.0) + PRIOR_KEY * rx) / (n + PRIOR_KEY) else 0.0
            val my = ((s?.y ?: 0.0) + PRIOR_KEY * ry) / (n + PRIOR_KEY)
            KeyFit(
                mx.toFloat(), my.toFloat(),
                // La barra espaciadora no tiene "un" punto de contacto a lo ancho: su dispersión
                // horizontal tampoco dice nada, y usarla encogería la barra por los lados.
                if (key.learnsX) spread(n, s?.x, s?.xx, KeyFit.SIGMA_X) else KeyFit.SIGMA_X,
                spread(n, s?.y, s?.yy, KeyFit.SIGMA_Y),
            )
        }
    }

    private fun spread(n: Double, sum: Double?, squares: Double?, prior: Float): Float {
        val own = if (n > 0 && sum != null && squares != null) maxOf(0.0, squares - sum * sum / n) else 0.0
        val variance = (PRIOR_SPREAD * prior * prior + own) / (PRIOR_SPREAD + n)
        return sqrt(variance).toFloat().coerceIn(0.6f * prior, 1.6f * prior)
    }

    companion object {
        /** Toques que "pesa" la posición de fábrica frente a lo visto en la propia tecla y en la zona. */
        private const val PRIOR_KEY = 8.0
        private const val PRIOR_REGION = 12.0
        private const val PRIOR_SPREAD = 60.0
        private const val REACH = 1.8
        private const val MEMORY = 160.0
        const val MAX_REACH = 1.25f
    }
}
