package io.github.ignaciopmon.meaculpa.core

import java.io.Reader

/**
 * Vocabulario en forma de árbol de prefijos, en arrays planos para que 100 000
 * palabras ocupen unos pocos megas y se recorran sin crear objetos.
 */
class Dictionary private constructor(
    internal val char: CharArray,
    internal val child: IntArray,
    internal val sibling: IntArray,
    internal val parent: IntArray,
    /** Frecuencia (escala Zipf × 100) de la palabra que acaba aquí, o −1. */
    internal val freq: ShortArray,
    /** La mayor frecuencia que hay por debajo de este nodo. */
    internal val best: ShortArray,
    internal val style: ByteArray,
    /** Palabras con mayúsculas por dentro («iPhone»), que no caben en [style]. */
    private val exact: Map<Int, String>,
    /** Nodo en el que acaba la palabra de cada línea del archivo; va siempre en aumento. */
    private val lines: IntArray,
    val size: Int,
) {
    /** Suma de la frecuencia (sin logaritmo) de todas las palabras que cuelgan de cada nodo. */
    internal val mass = FloatArray(char.size).also { mass ->
        for (n in mass.size - 1 downTo 0) {
            if (freq[n] >= 0) mass[n] += Math.pow(10.0, freq[n] / 100.0).toFloat()
            if (n > 0) mass[parent[n]] += mass[n]
        }
    }

    internal fun nodeOf(line: Int): Int = lines.getOrElse(line) { -1 }

    /** Línea del archivo en la que está [word], o −1. */
    fun line(word: String): Int = node(word).let { if (it <= 0) -1 else lineOf(it) }
    internal fun lineOf(node: Int): Int = java.util.Arrays.binarySearch(lines, node)

    /** Nodo en el que acaba [word], o −1 si no está. */
    internal fun node(word: String): Int {
        var node = 0
        for (c in word) {
            node = child(node, Character.toLowerCase(c))
            if (node == 0) return -1
        }
        return if (freq[node] >= 0) node else -1
    }

    fun frequency(word: String): Int {
        var node = 0
        for (c in word) {
            node = child(node, Character.toLowerCase(c))
            if (node == 0) return -1
        }
        return freq[node].toInt()
    }

    /** La palabra con sus mayúsculas propias ("madrid" → "Madrid"), o null si no está. */
    fun spelling(word: String): String? {
        var node = 0
        for (c in word) {
            node = child(node, Character.toLowerCase(c))
            if (node == 0) return null
        }
        return if (freq[node] >= 0) style(word.lowercase(), node) else null
    }

    internal fun wordAt(node: Int): String {
        val out = StringBuilder()
        var n = node
        while (n != 0) {
            out.append(char[n])
            n = parent[n]
        }
        return out.reverse().toString()
    }

    internal fun child(node: Int, c: Char): Int {
        var n = child[node]
        while (n != 0 && char[n] != c) n = sibling[n]
        return n
    }

    /** Deja en [out] los nodos de las palabras que se teclean igual que [word] («esta», «está») y devuelve cuántas son. */
    internal fun twins(word: String, out: IntArray, node: Int = 0, depth: Int = 0, found: Int = 0): Int {
        if (depth == word.length) {
            if (freq[node] < 0 || found == out.size) return found
            out[found] = node
            return found + 1
        }
        val key = Letters.base(word[depth])
        var count = found
        var c = child[node]
        while (c != 0) {
            if (Letters.base(char[c]) == key) count = twins(word, out, c, depth + 1, count)
            c = sibling[c]
        }
        return count
    }

    internal fun style(lower: String, node: Int): String = when (style[node].toInt()) {
        1 -> lower.replaceFirstChar { it.uppercaseChar() }
        2 -> lower.uppercase()
        3 -> exact.getValue(node)
        else -> lower
    }

    companion object {
        /** Lee líneas `palabra<TAB>zipf×100` ya ordenadas por la palabra en minúsculas. */
        fun read(reader: Reader): Dictionary {
            val builder = Builder(300_000)
            val buffer = CharArray(16_384)
            val word = CharArray(MAX_LENGTH)
            var length = 0
            var number = -1 // −1 mientras se lee la palabra; después, la cifra.
            while (true) {
                val n = reader.read(buffer)
                if (n < 0) break
                for (i in 0 until n) {
                    val c = buffer[i]
                    when {
                        c == '\n' -> {
                            if (length in 1 until MAX_LENGTH && number >= 0) builder.add(word, length, number)
                            length = 0
                            number = -1
                        }
                        c == '\t' -> number = 0
                        number >= 0 -> if (c in '0'..'9') number = number * 10 + (c - '0')
                        length < MAX_LENGTH -> word[length++] = c
                    }
                }
            }
            if (length in 1 until MAX_LENGTH && number >= 0) builder.add(word, length, number)
            return builder.build()
        }

        fun of(words: Map<String, Int>): Dictionary {
            val builder = Builder(words.keys.sumOf { it.length } + 1)
            words.entries.filter { it.key.length in 1 until MAX_LENGTH }.sortedWith { a, b -> compare(a.key, b.key) }
                .forEach { builder.add(it.key.toCharArray(), it.key.length, it.value) }
            return builder.build()
        }

        private const val MAX_LENGTH = 64

        /**
         * Orden de las palabras en minúsculas, letra a letra. No se usa `String.compareTo`: en
         * Android 16 lo hemos visto fallar de vez en cuando al comparar una palabra con tildes
         * y otra sin ellas, y un solo fallo dejaba el teclado sin diccionario.
         */
        private fun compare(a: String, b: String): Int {
            for (i in 0 until minOf(a.length, b.length)) {
                val d = Character.toLowerCase(a[i]) - Character.toLowerCase(b[i])
                if (d != 0) return d
            }
            return a.length - b.length
        }
    }

    private class Builder(capacity: Int) {
        private var char = CharArray(capacity + 1)
        private var child = IntArray(capacity + 1)
        private var sibling = IntArray(capacity + 1)
        private var parent = IntArray(capacity + 1)
        private var freq = ShortArray(capacity + 1) { -1 }
        private var best = ShortArray(capacity + 1) { -1 }
        private var style = ByteArray(capacity + 1)
        private val exact = HashMap<Int, String>()
        private var ends = IntArray(1024)
        private var added = 0
        private var count = 1
        private var words = 0

        // Camino de la última palabra: al venir ordenadas, cada nodo nuevo cuelga de él.
        private val path = IntArray(MAX_LENGTH + 1)
        private var lastLength = 0

        fun add(word: CharArray, length: Int, zipf: Int) {
            var depth = 0
            while (depth < length && depth < lastLength && char[path[depth + 1]] == Character.toLowerCase(word[depth])) depth++
            var previous = 0
            if (depth < lastLength) {
                previous = path[depth + 1]
                require(depth < length && char[previous] < Character.toLowerCase(word[depth])) {
                    "Diccionario sin ordenar en «${String(word, 0, length)}»"
                }
            }
            for (i in depth until length) {
                val node = count++
                if (node >= char.size) grow()
                char[node] = Character.toLowerCase(word[i])
                parent[node] = path[i]
                if (previous != 0) sibling[previous] = node else child[path[i]] = node
                previous = 0
                path[i + 1] = node
            }
            lastLength = length
            val end = path[length]
            if (added == ends.size) ends = ends.copyOf(2 * added)
            ends[added++] = end
            if (zipf <= freq[end]) return
            if (freq[end] < 0) words++
            freq[end] = zipf.toShort()
            style[end] = styleOf(word, length)
            if (style[end].toInt() == 3) exact[end] = String(word, 0, length)
            for (i in 0..length) if (best[path[i]] < zipf) best[path[i]] = zipf.toShort()
        }

        /** 0: minúsculas; 1: «Madrid»; 2: «DNI»; 3: «iPhone». */
        private fun styleOf(word: CharArray, length: Int): Byte {
            var upper = 0
            for (i in 0 until length) if (word[i] != Character.toLowerCase(word[i])) upper++
            return when {
                upper == 0 -> 0
                upper == 1 && word[0] != Character.toLowerCase(word[0]) -> 1
                (0 until length).all { word[it] == Character.toUpperCase(word[it]) } -> 2
                else -> 3
            }
        }

        private fun grow() {
            val n = char.size * 3 / 2 + 16
            val old = freq.size
            char = char.copyOf(n); child = child.copyOf(n); sibling = sibling.copyOf(n)
            parent = parent.copyOf(n)
            freq = freq.copyOf(n).also { it.fill(-1, old, n) }
            best = best.copyOf(n).also { it.fill(-1, old, n) }
            style = style.copyOf(n)
        }

        fun build() = Dictionary(
            char.copyOf(count), child.copyOf(count), sibling.copyOf(count), parent.copyOf(count),
            freq.copyOf(count), best.copyOf(count), style.copyOf(count), exact, ends.copyOf(added), words,
        )
    }
}
