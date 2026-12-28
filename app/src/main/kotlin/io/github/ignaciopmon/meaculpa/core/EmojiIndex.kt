package io.github.ignaciopmon.meaculpa.core

import java.text.Normalizer
import java.util.Locale

/**
 * Busca emojis por lo que significan. Cada línea es un emoji, un espacio y sus palabras separadas por
 * barras, ya sin tildes; la primera es el nombre. A igualdad de parecido manda el orden de las líneas.
 */
class EmojiIndex(lines: List<String>) {
    private class Entry(val emoji: String, val phrases: List<String>) {
        val words = phrases.flatMap { it.split(' ') }.distinct()
    }

    private val entries = lines.map { line -> line.split(' ', limit = 2).let { Entry(it[0], it[1].split('|')) } }

    /** Sin nada que buscar, los más usados. */
    fun find(query: String, limit: Int = 40): List<String> {
        var tokens = plain(query).split(' ').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return if (query.isBlank()) entries.take(limit).map { it.emoji } else emptyList()
        while (true) {
            val found = match(tokens, limit)
            // «gatos», «llorar»: si nada encaja, se va soltando el final de las palabras largas.
            if (found.isNotEmpty() || tokens.none { it.length > SHORTEST }) return found
            tokens = tokens.map { if (it.length > SHORTEST) it.dropLast(1) else it }
        }
    }

    private fun match(tokens: List<String>, limit: Int): List<String> {
        val query = tokens.joinToString(" ")
        val tiers = Array(5) { ArrayList<String>() }
        for (entry in entries) {
            val tier = when {
                query == entry.phrases[0] -> 0
                query in entry.phrases -> 1
                entry.phrases[0].startsWith(query) -> 2
                tokens.all { it in entry.words } -> 3
                tokens.all { t -> entry.words.any { it.startsWith(t) } } -> 4
                else -> continue
            }
            tiers[tier] += entry.emoji
        }
        return tiers.flatMap { it }.take(limit)
    }

    companion object {
        private const val SHORTEST = 4
        private val MARKS = Regex("\\p{Mn}+")
        private val OTHER = Regex("[^a-z0-9#*&?!]+")

        /** Igual que en tools/build_emoji.py: minúsculas, sin tildes ni signos. */
        fun plain(text: String) =
            Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(MARKS, "").replace(OTHER, " ").trim()
    }
}
