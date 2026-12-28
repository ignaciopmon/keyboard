package io.github.ignaciopmon.meaculpa.core

import kotlin.math.log10

/**
 * El vocabulario visto desde donde está el cursor: las mismas palabras del diccionario, con las que
 * vienen a cuento realzadas por lo que hay escrito antes y por lo que esta persona suele escribir.
 */
class Expectation(val dictionary: Dictionary, private val context: ContextModel?, private val habits: Habits?) {
    internal val freq = dictionary.freq.copyOf()
    internal val best = dictionary.best.copyOf()
    internal val mass = dictionary.mass.copyOf()

    /** Nodos cambiados, para dejarlos como estaban sin recorrerlo todo. */
    private var touched = IntArray(1024)
    private var count = 0

    private val nodes = IntArray(TOP)
    private val scores = DoubleArray(TOP)
    private var found = 0

    /** Las palabras más probables ahora mismo, sin haber tecleado nada: nodo y probabilidad. */
    internal inline fun likely(each: (node: Int, probability: Double) -> Unit) {
        for (i in 0 until found) each(nodes[i], scores[i])
    }

    /** Lo que hay antes, con los números de [context]. */
    private var first = -1
    private var second = -1

    fun look(before: Before) {
        for (i in 0 until count) {
            val n = touched[i]
            freq[n] = dictionary.freq[n]; best[n] = dictionary.best[n]; mass[n] = dictionary.mass[n]
        }
        count = 0
        found = 0

        if (habits != null && habits.total > 0) {
            val share = 0.5f * habits.total / (habits.total + 1500f)
            for ((word, n) in habits.words) {
                if (n < 1.5f) continue
                val node = dictionary.node(word)
                if (node > 0) raise(node, value(node) + share / (1 - share) * n / habits.total)
            }
        }
        var rest = 1.0
        if (context != null) {
            first = context.id(before.first, dictionary)
            second = context.id(before.second, dictionary)
            rest = context.successors(first, second) { line, p ->
                val node = dictionary.nodeOf(line)
                raise(node, p)
                propose(node, p)
            }
        }
        if (habits != null) {
            for (key in listOfNotNull(before.first, before.second?.let { "$it ${before.first}" })) {
                val list = habits.pairs[key] ?: continue
                val sum = list.values.sum()
                val share = 0.75 * sum / (sum + 4)
                for ((word, n) in list) {
                    val node = dictionary.node(word)
                    if (node <= 0) continue
                    val p = value(node) + share / (1 - share) * n / sum / rest
                    raise(node, p)
                    propose(node, p)
                }
            }
        }
    }

    /** Frecuencia que tiene aquí la palabra de [node] para cualquiera, sin contar lo que suele escribir esta persona. */
    internal fun common(node: Int): Int {
        val p = context?.probability(first, second, dictionary.lineOf(node))
        return maxOf(dictionary.freq[node].toInt(), if (p == null) 0 else scaled(p))
    }

    /** Frecuencia de [second] justo detrás de [first] (nodos), en la escala de [freq]. */
    internal fun after(first: Int, second: Int): Int {
        val alone = dictionary.freq[second].toInt()
        val p = context?.probability(dictionary.lineOf(first), dictionary.lineOf(second)) ?: return alone
        return maxOf(alone, (100 * (9 + log10(p))).toInt())
    }

    /** Probabilidad que tiene ahora la palabra que acaba en [node]. */
    private fun value(node: Int) = if (freq[node] < 0) 0.0 else Math.pow(10.0, freq[node] / 100.0 - 9)

    private fun scaled(probability: Double) = (100 * (9 + log10(probability))).toInt().coerceIn(0, 900)

    private fun raise(node: Int, probability: Double) {
        if (node <= 0 || dictionary.freq[node] < 0) return
        val f = scaled(probability).toShort()
        if (f <= freq[node]) return
        val extra = (Math.pow(10.0, f / 100.0) - Math.pow(10.0, freq[node] / 100.0)).toFloat()
        freq[node] = f
        var n = node
        while (true) {
            if (best[n] < f) best[n] = f
            mass[n] += extra
            if (count == touched.size) touched = touched.copyOf(2 * count)
            touched[count++] = n
            if (n == 0) break
            n = dictionary.parent[n]
        }
    }

    private fun propose(node: Int, p: Double) {
        if (node <= 0) return
        for (i in 0 until found) if (nodes[i] == node) {
            if (p <= scores[i]) return
            for (k in i until found - 1) { nodes[k] = nodes[k + 1]; scores[k] = scores[k + 1] }
            found--
            break
        }
        if (found == TOP && p <= scores[TOP - 1]) return
        var i = if (found < TOP) found++ else TOP - 1
        while (i > 0 && scores[i - 1] < p) { nodes[i] = nodes[i - 1]; scores[i] = scores[i - 1]; i-- }
        nodes[i] = node
        scores[i] = p
    }

    private companion object {
        const val TOP = 12
    }
}
