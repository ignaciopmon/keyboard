package io.github.ignaciopmon.meaculpa.core

import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.math.tanh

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
 * De cada tecla guarda solo sumas (cuántos toques, dónde caen de media y cuánto se dispersan);
 * nunca qué se ha escrito. De ahí se deduce dónde pones el dedo para cada una suponiendo que los
 * desvíos de teclas cercanas, o de la misma mano, se parecen (un proceso gaussiano): unas decenas
 * de toques ya mueven todo el teclado, y con cientos cada tecla va por su cuenta.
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

        /** Mismos toques con las teclas [fx] veces más anchas y [fy] más altas: el desvío, en teclas, es menor. */
        fun resize(fx: Double, fy: Double) {
            x /= fx; xx /= fx * fx; y /= fy; yy /= fy * fy
        }
    }

    val stats = HashMap<String, Stats>()

    /** Cómo se está cogiendo el móvil ahora mismo. */
    val posture = Posture()

    /** Desvío que se esperaba en cada tecla, sin contar la postura. */
    private val expected = HashMap<String, KeyFit>()

    fun learn(key: Key, x: Float, y: Float, weight: Float) {
        if (!key.learnsY) return
        val dx = key.offsetX(x)
        val dy = y - key.cy
        if (kotlin.math.abs(dx) > MAX_REACH || kotlin.math.abs(dy) > MAX_REACH) return
        val s = stats.getOrPut(key.id) { Stats() }
        s.add(dx.toDouble(), dy.toDouble(), weight.toDouble())
        // Memoria finita: si cambias de forma de escribir, el teclado cambia contigo.
        if (s.n > MEMORY) s.scale(MEMORY / s.n)
        val fit = expected[key.id] ?: KeyFit.FACTORY
        posture.saw(side(key.cx), if (key.learnsX) dx - fit.dx else null, dy - fit.dy)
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

    fun clear() {
        stats.clear()
        expected.clear()
        posture.clear()
    }

    /** Las teclas han cambiado de tamaño: [fx] veces más anchas y [fy] más altas. */
    fun resize(fx: Double, fy: Double) {
        for (s in stats.values) s.resize(fx, fy)
        expected.clear()
        posture.clear()
    }

    /** Un ajuste por cada tecla de [layout], en el mismo orden que [KeyLayout.keys]; con [now], para la postura actual. */
    fun fit(layout: KeyLayout, now: Boolean = true): Array<KeyFit> {
        val keys = layout.keys
        val sx = pooled(keys.filter { it.learnsX }, KeyFit.SIGMA_X) { doubleArrayOf(it.n, it.x, it.xx) }
        val sy = pooled(keys.filter { it.learnsY }, KeyFit.SIGMA_Y) { doubleArrayOf(it.n, it.y, it.yy) }
        val mx = smooth(keys, layout.alike, { it.learnsX }, sx) { it.x }
        val my = smooth(keys, layout.alike, { it.learnsY }, sy) { it.y }
        val fits = Array(keys.size) { i ->
            val key = keys[i]
            if (!key.learnsY) return@Array KeyFit.FACTORY
            val s = stats[key.id]
            KeyFit(
                if (key.learnsX) mx[i].toFloat() else 0f, my[i].toFloat(),
                // La barra espaciadora no tiene "un" punto de contacto a lo ancho: su dispersión
                // horizontal tampoco dice nada, y usarla encogería la barra por los lados.
                if (key.learnsX) spread(s?.n, s?.x, s?.xx, sx) else KeyFit.SIGMA_X,
                spread(s?.n, s?.y, s?.yy, sy),
            )
        }
        keys.forEachIndexed { i, key -> if (key.learnsY) expected[key.id] = fits[i] }
        if (!now || posture.idle) return fits
        return Array(fits.size) { i ->
            val f = fits[i]
            if (!keys[i].learnsY) f else {
                val u = side(keys[i].cx)
                KeyFit(if (keys[i].learnsX) f.dx + posture.dx(u) else 0f, f.dy + posture.dy(u), f.sx, f.sy)
            }
        }
    }

    /** Lo dispersos que son tus toques en general: con pocos datos de una tecla, es lo mejor que se sabe. */
    private inline fun pooled(keys: List<Key>, factory: Float, read: (Stats) -> DoubleArray): Double {
        var n = PRIOR_POOLED
        var own = PRIOR_POOLED * factory * factory
        for (key in keys) {
            val (count, sum, squares) = read(stats[key.id] ?: continue)
            if (count < 2) continue
            n += count - 1
            own += maxOf(0.0, squares - sum * sum / count)
        }
        return sqrt(own / n).coerceIn(0.5 * factory, 1.6 * factory)
    }

    private fun spread(count: Double?, sum: Double?, squares: Double?, typical: Double): Float {
        val n = count ?: 0.0
        val own = if (n > 0 && sum != null && squares != null) maxOf(0.0, squares - sum * sum / n) else 0.0
        return sqrt((PRIOR_SPREAD * typical * typical + own) / (PRIOR_SPREAD + n)).coerceIn(0.6 * typical, 1.6 * typical).toFloat()
    }

    /** Desvío más probable de cada tecla, dados los de todas. */
    private fun smooth(keys: List<Key>, alike: Array<DoubleArray>, learns: (Key) -> Boolean, sigma: Double, sum: (Stats) -> Double): DoubleArray {
        val seen = keys.indices.filter { learns(keys[it]) && (stats[keys[it].id]?.n ?: 0.0) > 0.01 }
        val out = DoubleArray(keys.size)
        if (seen.isEmpty()) return out
        val n = seen.size
        val a = Array(n) { i -> DoubleArray(i + 1) { j -> alike[seen[i]][seen[j]] } }
        val b = DoubleArray(n)
        for (i in 0 until n) {
            val s = stats.getValue(keys[seen[i]].id)
            a[i][i] += sigma * sigma / s.n
            b[i] = sum(s) / s.n
        }
        // Cholesky: a = L·Lᵀ, y de ahí se despejan los pesos.
        for (i in 0 until n) for (j in 0..i) {
            var t = a[i][j]
            for (k in 0 until j) t -= a[i][k] * a[j][k]
            a[i][j] = if (i == j) sqrt(maxOf(t, 1e-9)) else t / a[j][j]
        }
        for (i in 0 until n) { for (k in 0 until i) b[i] -= a[i][k] * b[k]; b[i] /= a[i][i] }
        for (i in n - 1 downTo 0) { for (k in i + 1 until n) b[i] -= a[k][i] * b[k]; b[i] /= a[i][i] }
        for (i in keys.indices) if (learns(keys[i])) for (j in 0 until n) out[i] += alike[i][seen[j]] * b[j]
        return out
    }

    companion object {
        /** Cuánto se espera que se parezcan los desvíos de dos teclas (covarianza). */
        internal fun alike(a: Key, b: Key): Double {
            val u = a.cx - b.cx
            val v = a.cy - b.cy
            return COMMON + ACROSS * side(a.cx) * side(b.cx) + HANDS * tanh(a.cx - 5.0) * tanh(b.cx - 5.0) +
                REGION * exp(-(u * u + v * v) / (2 * REACH * REACH)) + if (a === b) OWN else 0.0
        }

        /** De −1 (izquierda del todo) a 1. */
        private fun side(x: Float) = ((x - 5f) / 5f).toDouble()

        /** Varianzas esperadas de cada parte del desvío, en teclas². */
        private const val COMMON = 0.022
        private const val ACROSS = 0.010
        private const val HANDS = 0.012
        private const val REGION = 0.006
        private const val OWN = 0.0025
        private const val REACH = 1.6

        private const val PRIOR_POOLED = 60.0
        private const val PRIOR_SPREAD = 40.0
        private const val MEMORY = 240.0
        const val MAX_REACH = 1.25f
    }
}

/**
 * Lo que se apartan los últimos toques de lo habitual: al pasar a escribir con una mano, andando o
 * tumbado, todos los dedos se mueven a la vez, y una docena de toques basta para notarlo.
 *
 * Es una recta (desvío según lo a la izquierda o a la derecha que esté la tecla) ajustada a los
 * últimos toques, que van perdiendo peso.
 */
class Posture {
    private var n = 0.0
    private var u = 0.0
    private var uu = 0.0
    private var x = 0.0
    private var xu = 0.0
    private var y = 0.0
    private var yu = 0.0
    val idle get() = n < 0.5

    fun saw(side: Double, dx: Float?, dy: Float) {
        fade(FORGET)
        if (dx == null) return
        n += 1; u += side; uu += side * side
        x += dx; xu += dx * side; y += dy; yu += dy * side
    }

    fun fade(f: Double) { n *= f; u *= f; uu *= f; x *= f; xu *= f; y *= f; yu *= f }
    fun clear() = fade(0.0)

    fun dx(side: Double) = line(side, x, xu)
    fun dy(side: Double) = line(side, y, yu)

    private fun line(side: Double, sum: Double, slope: Double): Float {
        val a = n + PRIOR_ALL
        val c = uu + PRIOR_SLOPE
        val det = a * c - u * u
        return ((c * sum - u * slope) / det + (a * slope - u * sum) / det * side).toFloat().coerceIn(-0.4f, 0.4f)
    }

    private companion object {
        const val FORGET = 0.95
        const val PRIOR_ALL = 9.0
        const val PRIOR_SLOPE = 6.0
    }
}
