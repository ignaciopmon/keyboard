package io.github.ignaciopmon.meaculpa.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Lo que cuesta creer que un trozo del trazo sea una letra, el camino entre dos o un sobrante de los
 * extremos. Cada coste lo da una red minúscula que mira dónde está el dedo respecto a las teclas, si se
 * entretiene y si gira; `tools/glide` ajusta sus pesos ([GlideWeights]) con trazos de personas de verdad.
 */
internal class GlideCosts {
    /** Centro de cada tecla para *esta* persona; en una letra sin tecla, [NOWHERE]. */
    val keyX = FloatArray(KEYS)
    val keyY = FloatArray(KEYS)
    /** Dirección de cada letra a cada otra. */
    private val heading = FloatArray(KEYS * KEYS)

    lateinit var path: GlidePath
        private set
    /** Letra de paso en el trozo de [look], con el giro que mejor le va, y lo que se añade con los demás. */
    val letter = FloatArray(KEYS)
    private val excess = FloatArray(KEYS * TURNS)
    val first = FloatArray(KEYS)
    val last = FloatArray(KEYS)
    /** Lo que cuesta que aquí haya una letra doble: de paso y al final. */
    private var double = 0f
    var doubleEnd = 0f
        private set
    private val before = FloatArray((EDGE + 1) * KEYS)
    private val after = FloatArray((EDGE + 1) * KEYS)

    private val way = FloatArray(KEYS * KEYS)
    private val wayAt = IntArray(KEYS * KEYS)
    private var stamp = 0
    private val seen = FloatArray(REVIEW_IN)
    private val out = FloatArray(TURNS)

    private var layout: KeyLayout? = null

    fun aim(x: FloatArray, y: FloatArray, layout: KeyLayout) {
        x.copyInto(keyX); y.copyInto(keyY)
        if (this.layout === layout) return
        this.layout = layout
        val keys = Array(KEYS) { layout.keyFor(letterOf(it)) }
        for (a in 0 until KEYS) for (b in 0 until KEYS) {
            val from = keys[a] ?: continue
            val to = keys[b] ?: continue
            heading[a * KEYS + b] = atan2(to.cy - from.cy, to.cx - from.cx)
        }
    }

    fun start(path: GlidePath) {
        this.path = path
        for (n in 1..minOf(EDGE, path.size - 1)) for (k in 0 until KEYS) if (keyX[k] != NOWHERE) {
            before[n * KEYS + k] = before[(n - 1) * KEYS + k] + edge(BEFORE, n - 1, k)
            after[n * KEYS + k] = after[(n - 1) * KEYS + k] + edge(AFTER, path.size - n, k)
        }
    }

    /** Lo que cuestan los [n] trozos que hay antes de la primera letra, [k], o detrás de la última. */
    fun before(k: Int, n: Int) = before[n * KEYS + k]
    fun after(k: Int, n: Int) = after[n * KEYS + k]

    /** Pasa a mirar el trozo [i]. */
    fun look(i: Int) {
        val p = path
        val rest = p.size - 1 - i
        stamp++
        val f = seen
        f[0] = p.slow[i]; f[1] = p.pause[i]; f[2] = p.turn[i]; f[3] = p.bend[i]; f[4] = p.pace; f[5] = p.slow[i] + p.pace
        double = net(DOUBLE, DOUBLE_IN, 0, f)
        doubleEnd = net(DOUBLE_END, DOUBLE_IN, 0, f)

        sense(i)
        for (k in 0 until KEYS) {
            letter[k] = NEVER; first[k] = NEVER; last[k] = NEVER
            // Sin tecla, la distancia es infinita.
            if (!(span(p.x[i] - keyX[k], p.y[i] - keyY[k]) < REACH)) continue
            compare(i, k)
            net(LETTER, LETTER_IN, LETTER_H, f, TURNS, out)
            var least = out[0]
            for (t in 1 until TURNS) if (out[t] < least) least = out[t]
            letter[k] = least
            for (t in 0 until TURNS) excess[k * TURNS + t] = out[t] - least
            if (i <= EDGE) first[k] = net(FIRST, LETTER_IN, LETTER_H, f)
            if (rest <= EDGE) last[k] = net(LAST, LETTER_IN, LETTER_H, f)
        }
        // Lo de girar a cada lado, repartido entre las dos casillas vecinas.
        val place = (p.angle[i] / PI + 1) / 2 * (SEEN - 1)
        left = minOf(SEEN - 2, place.toInt()); leftPart = place - left
        right = minOf(SEEN - 2, (SEEN - 1 - place).toInt()); rightPart = SEEN - 1 - place - right
    }

    /** Lo que ven las redes de las letras en el trozo [i], sea cual sea la tecla. */
    private fun sense(i: Int) {
        val p = path
        val end = p.size - 1
        val f = seen
        f[8] = p.turn[i]; f[9] = p.bend[i]; f[10] = p.slow[i]; f[11] = p.pause[i]; f[12] = p.pace
        f[14] = p.slow[maxOf(0, i - 1)]; f[15] = p.slow[minOf(end, i + 1)]
        f[16] = p.slow[maxOf(0, i - 2)]; f[17] = p.slow[minOf(end, i + 2)]
        f[18] = maxOf(p.turn[maxOf(0, i - 1)], p.turn[minOf(end, i + 1)])
        f[19] = maxOf(p.turn[maxOf(0, i - 2)], p.turn[minOf(end, i + 2)])
    }

    /** Y lo que ven al compararlo con la tecla [k]. */
    private fun compare(i: Int, k: Int) {
        val p = path
        val end = p.size - 1
        val f = seen
        val dx = p.x[i] - keyX[k]
        val dy = p.y[i] - keyY[k]
        val square = dx * dx + dy * dy
        val d = sqrt(square)
        f[0] = dx; f[1] = dy; f[2] = abs(dx); f[3] = abs(dy); f[4] = minOf(square, 6f) / 2
        // Hacia dentro de la curva, que es por donde se atajan las esquinas, y a lo largo del camino.
        f[5] = (dx * (p.outX[i] - p.inX[i]) + dy * (p.outY[i] - p.inY[i])) / 2
        f[6] = (dx * (p.outX[i] + p.inX[i]) + dy * (p.outY[i] + p.inY[i])) / 2
        f[7] = abs(f[6])
        f[13] = d
        val near = minOf(d, 3f)
        f[20] = away(maxOf(0, i - 2), k) - near; f[21] = away(minOf(end, i + 2), k) - near
        f[22] = away(maxOf(0, i - 4), k) - near; f[23] = away(minOf(end, i + 4), k) - near
    }

    /**
     * Coste definitivo de una palabra de la que ya se sabe por qué paso del trazo ([at]) va cada una de sus
     * [n] letras: además de lo de antes, cada una se compara con las de los lados y con la palabra entera.
     */
    fun review(trace: Float, language: Float, letters: IntArray, at: IntArray, n: Int): Float {
        val p = path
        val f = seen
        var sum = trace * GlideWeights.values[TRUST] + language * GlideWeights.values[TRUST + 1]
        var shiftX = 0f
        var shiftY = 0f
        for (j in 0 until n) { shiftX += p.x[at[j]] - keyX[letters[j]]; shiftY += p.y[at[j]] - keyY[letters[j]] }
        for (j in 0 until n) {
            val i = at[j]
            val k = letters[j]
            sense(i)
            compare(i, k)
            f.fill(0f, LETTER_IN, REVIEW_IN)
            f[24] = if (j == 0) 1f else 0f
            f[25] = if (j == n - 1) 1f else 0f
            f[26] = if (j in 1 until n - 1) 1f else 0f
            f[27] = 1f / n
            var ux = 0f; var uy = 0f; var vx = 0f; var vy = 0f
            if (j > 0) {
                val a = letters[j - 1]
                ux = keyX[k] - keyX[a]; uy = keyY[k] - keyY[a]
                val far = span(ux, uy)
                f[28] = minOf(far, 5f) / 3
                f[29] = 1 - cos(ux, uy, p.inX[i], p.inY[i])
                f[30] = detour(i - at[j - 1], far)
                for (q in at[j - 1] + 1 until i) {
                    if (far > 1e-3f) f[31] = maxOf(f[31], minOf(3f, abs((p.x[q] - keyX[a]) * uy - (p.y[q] - keyY[a]) * ux) / far))
                    f[32] = maxOf(f[32], p.slow[q]); f[33] = maxOf(f[33], p.turn[q])
                }
            }
            if (j < n - 1) {
                val c = letters[j + 1]
                vx = keyX[c] - keyX[k]; vy = keyY[c] - keyY[k]
                val far = span(vx, vy)
                f[34] = minOf(far, 5f) / 3
                f[35] = 1 - cos(vx, vy, p.outX[i], p.outY[i])
                f[36] = detour(at[j + 1] - i, far)
                for (q in i + 1 until at[j + 1]) { f[37] = maxOf(f[37], p.slow[q]); f[38] = maxOf(f[38], p.turn[q]) }
            }
            if (j > 0 && j < n - 1) {
                f[39] = (1 - cos(ux, uy, vx, vy)) / 2
                val u = span(ux, uy)
                val v = span(vx, vy)
                if (u > 1e-3f && v > 1e-3f) f[40] = (f[0] * (vx / v - ux / u) + f[1] * (vy / v - uy / u)) / 2
                f[41] = f[39] * f[10]
                f[42] = (1 - f[39]) * f[13]
                f[43] = abs(f[39] - p.turn[i])
            }
            // Si toda la palabra va corrida hacia un lado, esta letra también puede ir.
            f[44] = (shiftX - f[0]) / (n + 1); f[45] = (shiftY - f[1]) / (n + 1)
            f[46] = abs(f[0] - f[44]); f[47] = abs(f[1] - f[45])
            sum += net(REVIEW, REVIEW_IN, REVIEW_H, f)
        }
        return sum
    }

    private fun cos(ax: Float, ay: Float, bx: Float, by: Float): Float {
        val size = span(ax, ay) * span(bx, by)
        return if (size > 1e-4f) (ax * bx + ay * by) / size else 0f
    }

    /** Cuánto más largo que lo derecho es el camino de [steps] trozos entre dos teclas a distancia [far]. */
    private fun detour(steps: Int, far: Float) = minOf(3f, ln((steps * path.step + 0.3f) / (far + 0.3f)))

    private var left = 0
    private var leftPart = 0f
    private var right = 0
    private var rightPart = 0f

    /** Lo que se añade a la letra [b] del trozo que se mira si se venía de [a] y se sigue hacia [c]. */
    fun turn(a: Int, b: Int, c: Int, from: Exit): Float {
        var angle = heading[b * KEYS + c] - heading[a * KEYS + b]
        if (angle > PI) angle -= 2 * PI else if (angle < -PI) angle += 2 * PI
        val place = abs(angle) / PI * (TURNS - 1)
        val t = minOf(TURNS - 2, place.toInt())
        val part = place - t
        val row = if (angle >= 0) 0 else TURNS
        val j = b * TURNS + t
        return (from.excess[j] + from.table[row + t]) * (1 - part) + (from.excess[j + 1] + from.table[row + t + 1]) * part
    }

    /** Lo que hace falta recordar de un trozo para salir de él más tarde. */
    class Exit {
        val excess = FloatArray(KEYS * TURNS)
        /** Giro visto contra giro esperado, a un lado y al otro. */
        val table = FloatArray(2 * TURNS)
        var double = 0f
        fun set(o: Exit) { double = o.double; o.excess.copyInto(excess); o.table.copyInto(table) }
    }

    fun leave(exit: Exit) {
        excess.copyInto(exit.excess)
        exit.double = double
        val w = GlideWeights.values
        for (t in 0 until TURNS) {
            exit.table[t] = w[TURN + left * TURNS + t] * (1 - leftPart) + w[TURN + (left + 1) * TURNS + t] * leftPart
            exit.table[TURNS + t] = w[TURN + right * TURNS + t] * (1 - rightPart) + w[TURN + (right + 1) * TURNS + t] * rightPart
        }
    }

    /** Lo que cuesta que en el trozo [i], el de [look], se vaya de camino de [a] a [c]. */
    fun way(i: Int, a: Int, c: Int): Float {
        val j = a * KEYS + c
        if (wayAt[j] == stamp) return way[j]
        wayAt[j] = stamp
        val p = path
        val x = p.x[i] - keyX[a]
        val y = p.y[i] - keyY[a]
        var ux = keyX[c] - keyX[a]
        var uy = keyY[c] - keyY[a]
        val far = span(ux, uy)
        val toX = keyX[c] - p.x[i]
        val toY = keyY[c] - p.y[i]
        val left = span(toX, toY)
        val gone = span(x, y)
        var along = 0f
        var aside = gone
        if (far > 1e-3f) {
            ux /= far; uy /= far
            along = x * ux + y * uy
            aside = abs(x * uy - y * ux)
        }
        val f = seen
        f[0] = aside
        f[1] = minOf(aside * aside, 6f) / 2
        f[2] = maxOf(0f, -along)
        f[3] = maxOf(0f, along - far)
        f[4] = if (far > 1e-3f) 1 - (p.goX[i] * ux + p.goY[i] * uy) else 1f
        f[5] = (1 - if (left > 1e-3f) (p.goX[i] * toX + p.goY[i] * toY) / left else 0f) * minOf(1f, left)
        f[6] = p.turn[i]; f[7] = p.bend[i]; f[8] = p.slow[i]; f[9] = p.pause[i]
        f[10] = minOf(far, 4f) / 4
        f[11] = p.pace
        f[12] = minOf(1.5f, gone)
        f[13] = minOf(1.5f, left)
        return net(WAY, WAY_IN, WAY_H, f).also { way[j] = it }
    }

    private fun away(i: Int, k: Int) = minOf(3f, span(path.x[i] - keyX[k], path.y[i] - keyY[k]))

    private fun edge(at: Int, i: Int, k: Int): Float {
        val f = seen
        val dx = path.x[i] - keyX[k]
        val dy = path.y[i] - keyY[k]
        f[0] = abs(dx); f[1] = abs(dy); f[2] = minOf(3f, span(dx, dy)); f[3] = path.slow[i]; f[4] = path.turn[i]; f[5] = path.pace
        return net(at, EDGE_IN, 0, f)
    }

    /** Una parte lineal y [h] neuronas de [n] entradas, con sus pesos seguidos a partir de [at]. */
    private fun net(at: Int, n: Int, h: Int, x: FloatArray): Float {
        val w = GlideWeights.values
        var y = dot(w, at, n, x)
        var q = at + n + 1
        repeat(h) {
            val a = dot(w, q, n, x)
            if (a > 0) y += a * w[q + n + 1]
            q += n + 2
        }
        return y
    }

    private fun net(at: Int, n: Int, h: Int, x: FloatArray, m: Int, y: FloatArray) {
        val w = GlideWeights.values
        for (o in 0 until m) y[o] = dot(w, at + o * (n + 1), n, x)
        var q = at + m * (n + 1)
        repeat(h) {
            val a = dot(w, q, n, x)
            if (a > 0) for (o in 0 until m) y[o] += a * w[q + n + 1 + o]
            q += n + 1 + m
        }
    }

    /** Suma de dos en dos, que [n] siempre es par: el procesador hace las dos a la vez. */
    private fun dot(w: FloatArray, at: Int, n: Int, x: FloatArray): Float {
        var a = w[at + n]
        var b = 0f
        var j = 0
        while (j < n) {
            a += w[at + j] * x[j]
            b += w[at + j + 1] * x[j + 1]
            j += 2
        }
        return a + b
    }

    companion object {
        /** De la a a la z, y la ñ. */
        const val KEYS = 27
        const val NOWHERE = Float.POSITIVE_INFINITY
        const val NEVER = 1e9f
        const val SILENT = -1
        const val NONE = -2
        /** Trozos que pueden sobrar en cada extremo. */
        const val EDGE = 7
        /** A más distancia de una tecla no se la busca, en anchos de tecla. */
        private const val REACH = 3.5f
        private const val PI = Math.PI.toFloat()

        private const val LETTER_IN = 24
        private const val LETTER_H = 12
        private const val REVIEW_IN = 48
        private const val REVIEW_H = 16
        private const val WAY_IN = 14
        private const val WAY_H = 6
        private const val EDGE_IN = 6
        private const val DOUBLE_IN = 6
        /** Casillas de giro esperado (de seguir recto a dar la vuelta) y de giro visto (de vuelta a vuelta). */
        const val TURNS = 5
        private const val SEEN = 9

        /** Dónde empieza cada cosa en [GlideWeights]. */
        private const val FIRST = 0
        private const val LETTER = FIRST + LETTER_IN + 1 + LETTER_H * (LETTER_IN + 2)
        private const val LAST = LETTER + TURNS * (LETTER_IN + 1) + LETTER_H * (LETTER_IN + 1 + TURNS)
        private const val WAY = LAST + LETTER - FIRST
        private const val BEFORE = WAY + WAY_IN + 1 + WAY_H * (WAY_IN + 2)
        private const val AFTER = BEFORE + EDGE_IN + 1
        private const val DOUBLE = AFTER + EDGE_IN + 1
        private const val DOUBLE_END = DOUBLE + DOUBLE_IN + 1
        private const val TURN = DOUBLE_END + DOUBLE_IN + 1
        private const val LANGUAGE = TURN + SEEN * TURNS
        private const val ALONE = LANGUAGE + 4
        private const val REVIEW = ALONE + 1
        private const val TRUST = REVIEW + REVIEW_IN + 1 + REVIEW_H * (REVIEW_IN + 2)
        const val WEIGHTS = TRUST + 2

        /** Cuánto pesa lo rara que es una palabra frente a lo que dice el trazo. */
        val rarity get() = GlideWeights.values[LANGUAGE]
        /** Lo que se añade a una palabra de una sola letra. */
        val alone get() = GlideWeights.values[ALONE]

        fun letterOf(k: Int) = if (k == 26) 'ñ' else 'a' + k

        /** Qué tecla se busca para cada letra: [SILENT] si no se traza («don't») y [NONE] si no hay con qué. */
        fun keyOf(c: Char): Int = if (c.code < KEY.size) KEY[c.code].toInt() else NONE
        private val KEY = ByteArray(0x180) {
            val c = Letters.base(it.toChar())
            when {
                c in 'a'..'z' -> c - 'a'
                c == 'ñ' -> 26
                !c.isLetterOrDigit() -> SILENT
                else -> NONE
            }.toByte()
        }
    }
}
