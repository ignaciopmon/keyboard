package io.github.ignaciopmon.meaculpa.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Las búsquedas de verdad sobre el índice que lleva la app. */
class EmojiIndexTest {
    private val index = EmojiIndex(File("src/main/assets/emoji_es.txt").readLines())
    private val catalogue = File("src/main/assets/emoji.txt").readLines()

    private fun first(query: String) = index.find(query).firstOrNull()

    @Test fun `encuentra lo que se espera`() {
        val wanted = mapOf(
            "corazón" to "❤️", "corazon" to "❤️", "CORAZÓN" to "❤️", "corazón azul" to "💙", "risa" to "😂", "jaja" to "😂", "fuego" to "🔥",
            "cumpleaños" to "🎂", "perro" to "🐕", "gato" to "🐈", "gatito" to "🐱", "sol" to "☀️", "playa" to "🏖️", "españa" to "🇪🇸", "bandera méxico" to "🇲🇽", "cerveza" to "🍺",
            "gracias" to "🙏", "ok" to "👍", "paella" to "🥘", "tortuga" to "🐢", "navidad" to "🎄", "avión" to "✈️", "niño" to "👦", "pizza" to "🍕",
        )
        for ((query, emoji) in wanted) assertEquals(query, emoji, first(query))
    }

    @Test fun `vale con el principio de la palabra`() {
        assertEquals("❤️", first("coraz"))
        assertTrue("🐧" in index.find("ping"))
        assertTrue("🏳️‍🌈" in index.find("arco"))
    }

    @Test fun `todas las palabras cuentan, en cualquier orden`() {
        assertEquals(index.find("gato corazones").toSet(), index.find("corazones gato").toSet())
        assertTrue("😻" in index.find("gato corazón"))
        assertTrue("🐶" !in index.find("gato corazón"))
    }

    @Test fun `los plurales y los verbos tambien`() {
        assertEquals(first("gato"), first("gatos"))
        assertTrue("😭" in index.find("llorar"))
        assertTrue("🍓" in index.find("fresas"))
    }

    @Test fun `sin nada que buscar salen los mas usados y sin acierto nada`() {
        assertEquals("😂", first(""))
        assertEquals(40, index.find("  ").size)
        assertTrue(index.find("xkcdq").isEmpty())
        assertTrue(index.find("...").isEmpty())
    }

    @Test fun `lo que mas se usa va delante de lo demas`() {
        // Los dos se llaman de otra forma y los dos llevan la palabra: decide el uso.
        assertTrue(index.find("cerveza").let { it.indexOf("🍺") < it.indexOf("🍻") })
        assertTrue(index.find("navidad").let { it.indexOf("🎄") < it.indexOf("🎅") })
    }

    @Test fun `todo lo del catalogo se puede buscar`() {
        val known = File("src/main/assets/emoji_es.txt").readLines().map { it.substringBefore(' ').replace("\uFE0F", "") }.toSet()
        val missing = catalogue.flatMap { it.split(' ') }.map { it.substringBefore('|').replace("\uFE0F", "") }.filter { it !in known }
        assertEquals(emptyList<String>(), missing)
    }

    @Test fun `las variantes van en filas de seis, con el mismo orden de tonos`() {
        val tones = (0x1F3FB..0x1F3FF).map { String(Character.toChars(it)) }
        for (all in catalogue.flatMap { it.split(' ') }.map { it.split('|') }.filter { it.size >= 6 }) {
            assertEquals(all[0], 0, all.size % 6)
            val pairs = all.any { it.isEmpty() }
            all.forEachIndexed { i, emoji ->
                val used = tones.filter { it in emoji }
                when {
                    i % 6 == 0 -> assertTrue(all[0], used.isEmpty())
                    pairs -> assertTrue(all[0], tones[i % 6 - 1] in used && tones[i / 6] in used)
                    else -> assertEquals(all[0], listOf(tones[i % 6 - 1]), used)
                }
            }
        }
    }
}
