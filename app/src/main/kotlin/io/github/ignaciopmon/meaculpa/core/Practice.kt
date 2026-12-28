package io.github.ignaciopmon.meaculpa.core

import java.util.Random

/** Elige qué frases conviene copiar: las que más tocan las teclas que peor se conocen todavía. */
object Practice {
    fun choose(phrases: List<String>, known: (Char) -> Double, count: Int, random: Random = Random()): List<String> {
        val seen = HashMap<Char, Double>()
        val left = phrases.toMutableList()
        val out = ArrayList<String>()
        while (out.size < count && left.isNotEmpty()) {
            val best = left.maxByOrNull { phrase ->
                val here = HashMap<Char, Double>()
                var gain = 0.0
                for (c in phrase.lowercase()) {
                    val letter = Letters.base(c)
                    val n = seen.getOrPut(letter) { known(letter) } + (here[letter] ?: 0.0)
                    // El primer toque de una tecla enseña mucho; el que hace cien, casi nada.
                    gain += 1 / (n + 6)
                    here[letter] = (here[letter] ?: 0.0) + 1
                }
                gain / Math.sqrt(phrase.length.toDouble()) * (1 + 0.15 * random.nextDouble())
            }!!
            left -= best
            out += best
            for (c in best.lowercase()) seen.merge(Letters.base(c), 1.0, Double::plus)
        }
        return out
    }
}
