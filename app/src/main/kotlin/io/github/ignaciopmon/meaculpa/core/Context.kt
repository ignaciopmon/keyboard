package io.github.ignaciopmon.meaculpa.core

import java.io.InputStream

/** Lo que hay escrito justo antes del cursor: la última palabra ([first]) y la anterior a esa. */
data class Before(val first: String, val second: String? = null) {
    companion object {
        const val START = "<s>"
        const val QUESTION = "<¿>"
        const val SHOUT = "<¡>"
        const val NUMBER = "<0>"
        internal val SPECIAL = listOf(START, QUESTION, SHOUT, NUMBER)
        val NOTHING = Before(START)

        /** Lee el contexto del final de [text], troceado igual que en `tools/context/count.cpp`. */
        fun of(text: String): Before {
            var end = text.length
            fun previous(): String? {
                while (end > 0) {
                    val c = text[end - 1]
                    when {
                        c in ".!?;:\"-(\n…—" -> { end--; return START }
                        c == '¿' -> { end--; return QUESTION }
                        c == '¡' -> { end--; return SHOUT }
                        Character.isLetterOrDigit(c) -> {
                            var start = end
                            while (start > 0 && (Character.isLetterOrDigit(text[start - 1]) || text[start - 1] in "'’")) start--
                            val word = text.substring(start, end).trimStart('\'', '’')
                            end = start
                            return if (word.any(Character::isDigit)) NUMBER else word.replace('’', '\'').lowercase()
                        }
                        // La coma no corta: "sí, pero" enseña lo mismo que "sí pero".
                        else -> end--
                    }
                }
                return null
            }
            val first = previous() ?: return NOTHING
            return if (first in SPECIAL && first != NUMBER) Before(first) else Before(first, previous() ?: START)
        }
    }
}

/**
 * Qué palabra suele seguir a cuál, y a cuáles dos, en una lengua: probabilidades destiladas de cientos
 * de millones de frases por `tools/context`. Las palabras van por su número de línea en el diccionario.
 */
class ContextModel private constructor(
    private val words: Int,
    private val pairs: Lists,
    /** Para cada última palabra, dónde empiezan sus contextos de dos palabras en [earlier]. */
    private val firstOf: IntArray,
    private val earlier: IntArray,
    private val triples: Lists,
) {
    /** Listas de sucesoras: la número i va de `start[i]` a `start[i+1]`; [rest] es lo que queda para las demás. */
    private class Lists(val start: IntArray, val rest: ByteArray, val word: IntArray, val p: ByteArray)

    /**
     * Recorre las sucesoras conocidas con su probabilidad, comparable con la que tienen las demás palabras
     * sin saber nada. Devuelve lo que se ha descontado a estas otras.
     */
    fun successors(first: Int, second: Int, each: (line: Int, probability: Double) -> Unit): Double {
        if (first !in firstOf.indices) return 1.0
        val rest = if (pairs.start[first] == pairs.start[first + 1]) 1.0 else P[pairs.rest[first].toInt() and 255]
        var total = rest
        if (first < firstOf.size - 1) {
            val i = java.util.Arrays.binarySearch(earlier, firstOf[first], firstOf[first + 1], second)
            if (i >= 0) {
                total *= P[triples.rest[i].toInt() and 255]
                for (k in triples.start[i] until triples.start[i + 1]) each(triples.word[k], P[triples.p[k].toInt() and 255] / total)
            }
        }
        for (k in pairs.start[first] until pairs.start[first + 1]) each(pairs.word[k], P[pairs.p[k].toInt() and 255] / rest)
        return total
    }

    /** Probabilidad de [word] detrás de [first], en la misma escala que [successors], o null si no se conoce. */
    fun probability(first: Int, word: Int): Double? {
        val k = java.util.Arrays.binarySearch(pairs.word, pairs.start[first], pairs.start[first + 1], word)
        return if (k < 0) null else P[pairs.p[k].toInt() and 255] / P[pairs.rest[first].toInt() and 255]
    }

    /** Lo mismo que da [successors] para [word] sola, o null si no se conoce. */
    fun probability(first: Int, second: Int, word: Int): Double? {
        var best: Double? = null
        successors(first, second) { line, p -> if (line == word && p > (best ?: 0.0)) best = p }
        return best
    }

    /** Número con el que el modelo conoce una palabra de contexto. */
    fun id(word: String?, dictionary: Dictionary): Int {
        if (word == null) return -1
        val special = Before.SPECIAL.indexOf(word)
        if (special >= 0) return words + special
        return dictionary.line(word).takeIf { it >= 0 } ?: (words + Before.SPECIAL.size)
    }

    companion object {
        private val P = DoubleArray(256) { Math.pow(10.0, -it / 25.0) }

        fun read(stream: InputStream): ContextModel {
            val bytes = stream.readBytes()
            var at = 4
            require(String(bytes, 0, 4, Charsets.US_ASCII) == "MCX1")
            fun number(): Int {
                var shift = 0
                var out = 0
                while (true) {
                    val b = bytes[at++].toInt()
                    out = out or (b and 127 shl shift)
                    if (b >= 0) return out
                    shift += 7
                }
            }
            class Reader(count: Int) {
                val start = IntArray(count + 1)
                val rest = ByteArray(count)
                var word = IntArray(1 shl 16)
                var p = ByteArray(1 shl 16)
                var used = 0
                fun list(i: Int) {
                    start[i] = used
                    val n = number()
                    start[i + 1] = used + n
                    if (n == 0) return
                    rest[i] = bytes[at++]
                    if (used + n > word.size) maxOf(word.size * 2, used + n).let { word = word.copyOf(it); p = p.copyOf(it) }
                    var last = 0
                    for (k in 0 until n) { last += number(); word[used + k] = last }
                    System.arraycopy(bytes, at, p, used, n)
                    at += n
                    used += n
                }
                fun done() = Lists(start, rest, word.copyOf(used), p.copyOf(used))
            }
            val words = number()
            val contexts = words + Before.SPECIAL.size + 1
            val pairs = Reader(contexts)
            for (i in 0 until contexts) pairs.list(i)
            val count = number()
            val triples = Reader(count)
            val firstOf = IntArray(contexts + 1)
            val earlier = IntArray(count)
            var first = 0
            var second = 0
            for (i in 0 until count) {
                val step = number()
                if (step > 0) {
                    for (c in first + 1..first + step) firstOf[c] = i
                    first += step
                    second = 0
                }
                second += number()
                earlier[i] = second
                triples.list(i)
            }
            for (c in first + 1..contexts) firstOf[c] = count
            return ContextModel(words, pairs.done(), firstOf, earlier, triples.done())
        }
    }
}
