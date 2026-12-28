package io.github.ignaciopmon.meaculpa.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random

/** Los atajos que quitan tirones al cerrar una palabra tienen que dar, bit a bit, lo mismo que el camino largo. */
class HitchTest {
    private val phrases = listOf("es", "en").flatMap { File("src/test/resources/frases-$it.txt").readLines().take(150) }.shuffled(Random(3))

    private fun same(what: String, a: Expectation, b: Expectation) {
        assertArrayEquals("$what: freq", a.freq, b.freq)
        assertArrayEquals("$what: best", a.best, b.best)
        assertArrayEquals("$what: mass", a.mass, b.mass, 0f)
        assertEquals("$what: rest", a.rest, b.rest, 0.0)
        fun likely(view: Expectation) = ArrayList<Pair<Int, Double>>().apply { view.likely { node, p -> add(node to p) } }
        assertEquals("$what: likely", likely(a), likely(b))
    }

    @Test fun `mirar dos veces, o repasar lo de siempre, es lo mismo que empezar de nuevo`() {
        val habits = Habits()
        val quick = Expectation(dictionary("es"), context("es"), habits)
        val slow = Expectation(dictionary("es"), context("es"), habits)
        var words = 0
        for (line in phrases) {
            var before = Before.of("")
            for (word in line.split(' ')) {
                quick.look(before); quick.look(before)
                // Mirando siempre algo distinto por medio, nunca se encuentra el trabajo hecho.
                slow.look(Before("que", "de")); slow.look(before)
                val what = "$words, «$word» detrás de $before"
                if (words % 7 == 0) same(what, slow, quick)
                habits.saw(word, before)
                if (words % 90 == 89) {
                    // Con esto se rehace todo, y ya no queda nada de lo de antes.
                    habits.forget(habits.words.keys.elementAt(words % habits.words.size))
                    quick.look(before)
                    same("$what, desde cero", Expectation(dictionary("es"), context("es"), habits).apply { look(before) }, quick)
                }
                if (words % 50 == 0) { habits.unsaw(word, before); habits.saw(word, before) }
                before = Before(word.lowercase(), before.first)
                words++
            }
        }
        assertTrue("$words palabras", words > 1500)
    }

    @Test fun `la probabilidad de una sola palabra es la que tiene entre todas las que siguen`() {
        val d = dictionary("es")
        val model = context("es")
        var known = 0
        for (line in phrases) {
            var before = Before.of("")
            for (word in line.split(' ')) {
                val first = model.id(before.first, d)
                val second = model.id(before.second, d)
                val all = HashMap<Int, Double>()
                model.successors(first, second) { at, _, p -> all[at] = maxOf(all[at] ?: 0.0, p) }
                for (at in all.keys.take(40) + d.lineOf(maxOf(0, d.node(word.lowercase()))) + 12345) {
                    assertEquals("$at detrás de $before", all[at], model.probability(first, second, at))
                    if (at in all) known++
                }
                before = Before(word.lowercase(), before.first)
            }
        }
        assertTrue("$known conocidas", known > 10_000)
    }

    @Test fun `olvidar quita las palabras de todas partes y no toca lo demas`() {
        val habits = Habits()
        for (line in phrases) {
            var before = Before.of("")
            for (word in line.split(' ')) {
                habits.saw(word, before)
                before = Before(word.lowercase(), before.first)
            }
        }
        val used = habits.words.keys.toList()
        val random = Random(8)
        // Una sola es lo corriente; varias, al olvidar una palabra con todas sus formas. Y alguna que no está.
        for (gone in List(40) { n -> List(if (n % 3 == 0) 3 else 1) { used[random.nextInt(used.size)] }.toSet() } + setOf(setOf("a"), setOf("de"), setOf("noestá"))) {
            val pairs = habits.pairs.filterKeys { key -> key.split(' ').none { it in gone } }.mapValues { (_, list) -> list.filterKeys { it !in gone } }
            val words = habits.words.filterKeys { it !in gone }
            habits.unlearn(gone)
            assertEquals("$gone", words, habits.words)
            assertEquals("$gone", pairs, habits.pairs)
        }
    }

    @Test fun `mirar otra vez el mismo sitio cuenta lo que se ha escrito o borrado entre tanto`() {
        val habits = Habits()
        val view = Expectation(dictionary("es"), context("es"), habits)
        for (line in phrases.take(60)) {
            val before = Before.of(line.substringBeforeLast(' ', ""))
            val word = line.substringAfterLast(' ')
            // Ninguno de estos cambios mueve el cursor de sitio: solo se notan si se mira que las costumbres son otras.
            for (change in listOf<() -> Unit>({ habits.saw(word, before) }, { habits.saw(word, before) }, { habits.unsaw(word, before) }, { habits.forget(word) })) {
                view.look(before)
                change()
                view.look(before)
                val other = Expectation(dictionary("es"), context("es"), habits).apply { look(before) }
                val node = view.dictionary.node(word.lowercase())
                if (node > 0) assertEquals("«$word» detrás de $before", other.freq[node].toDouble(), view.freq[node].toDouble(), 1.0)
            }
        }
    }

    @Test fun `no buscar una union que no sale a cuenta no pierde ninguna`() {
        val habits = Habits()
        val source = Source(dictionary("es"), view = Expectation(dictionary("es"), context("es"), habits))
        val before = Before("la", "toda")
        // Lo pone siempre ahí: es todo lo corriente que puede ser una palabra, y la cota va muy justa.
        repeat(3000) { habits.saw("noche", before) }
        val geometry = Geometry(LETTERS)
        val decoder = Decoder(geometry, listOf(source), habits = habits)
        val (_, n) = tapOn('n'); val (_, o) = tapOn('o'); val (_, h) = tapOn('h'); val (_, e) = tapOn('e')
        // El dedo quería la «c» y dio en la barra, que está justo debajo.
        val typed = "no he"
        val taps = listOf(n, o, Tap(LETTERS.keyFor('c')!!.cx, 3.05f, " "), h, e)
        decoder.look(before)
        assertEquals("tan corriente como se puede", Expectation.HIGHEST, source.frequency("noche"))
        fun join(apart: Float) = decoder.join(typed, taps, apart, before, Before("no", "la"))
        assertEquals("noche", join(60f))
        var no = -60f; var yes = 60f
        while (yes - no > 0.001f) ((no + yes) / 2).let { if (join(it) != null) yes = it else no = it }
        decoder.look(before)
        // Lo que cuesta la palabra, más la ventaja que se le pide, menos lo que cuesta la barra.
        val space = geometry.cost(LETTERS.keys.indexOfFirst { it.kind == KeyKind.SPACE }, taps[2].x, taps[2].y) + 1.4f
        assertEquals(decoder.suggest(typed, taps, before).score + 2f + habits.caution - space, yes, 0.01f)
    }
}
