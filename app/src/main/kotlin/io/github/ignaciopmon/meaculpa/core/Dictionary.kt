package io.github.ignaciopmon.meaculpa.core

import java.io.BufferedReader

/**
 * Vocabulario en forma de árbol de prefijos, en arrays planos para que 60 000
 * palabras ocupen un par de megas y se recorran sin crear objetos.
 */
class Dictionary private constructor(
    internal val char: CharArray,
    internal val child: IntArray,
    internal val sibling: IntArray,
    private val parent: IntArray,
    /** Frecuencia (escala Zipf × 100) de la palabra que acaba aquí, o −1. */
    internal val freq: ShortArray,
    /** La mayor frecuencia que hay por debajo de este nodo. */
    internal val best: ShortArray,
    internal val style: ByteArray,
    val size: Int,
) {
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

    internal fun style(lower: String, node: Int): String = when (style[node].toInt()) {
        1 -> lower.replaceFirstChar { it.uppercaseChar() }
        2 -> lower.uppercase()
        else -> lower
    }

    companion object {
        /** Lee líneas `palabra<TAB>zipf×100` ya ordenadas por la palabra en minúsculas. */
        fun read(reader: BufferedReader): Dictionary {
            val builder = Builder(180_000)
            reader.forEachLine { line ->
                val tab = line.indexOf('\t')
                if (tab > 0) builder.add(line.substring(0, tab), line.substring(tab + 1).toInt())
            }
            return builder.build()
        }

        fun of(words: Map<String, Int>): Dictionary {
            val builder = Builder(words.keys.sumOf { it.length } + 1)
            words.entries.sortedBy { it.key.lowercase() }.forEach { builder.add(it.key, it.value) }
            return builder.build()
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
        private var count = 1
        private var words = 0

        // Camino de la última palabra: al venir ordenadas, cada nodo nuevo cuelga de él.
        private var path = IntArray(64)
        private var last = ""

        fun add(word: String, zipf: Int) {
            val lower = word.lowercase()
            if (lower.length >= path.size) return
            require(lower >= last) { "Diccionario sin ordenar: $lower tras $last" }
            var depth = 0
            while (depth < lower.length && depth < last.length && lower[depth] == last[depth]) depth++
            var previous = if (depth < last.length) path[depth + 1] else 0
            for (i in depth until lower.length) {
                val node = count++
                if (node >= char.size) grow()
                char[node] = lower[i]
                parent[node] = path[i]
                if (previous != 0) sibling[previous] = node else child[path[i]] = node
                previous = 0
                path[i + 1] = node
            }
            val end = path[lower.length]
            if (zipf > freq[end]) {
                if (freq[end] < 0) words++
                freq[end] = zipf.toShort()
                style[end] = when {
                    word == lower -> 0
                    word.length > 1 && word == word.uppercase() -> 2
                    else -> 1
                }
                for (i in 0..lower.length) if (best[path[i]] < zipf) best[path[i]] = zipf.toShort()
            }
            last = lower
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
            freq.copyOf(count), best.copyOf(count), style.copyOf(count), words,
        )
    }
}
