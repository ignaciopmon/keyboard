package io.github.ignaciopmon.meaculpa.core

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random

/**
 * Personas simuladas escribiendo frases de verdad (Tatoeba, apartadas del entrenamiento): cada una
 * tiene su desvío, su ruido y sus despistes. Mide lo que se ve mal al teclear y lo que queda mal al final.
 */
class BenchTest {
    private class Person(val name: String, val noise: Double, val slips: Double, val fixes: Double, val bias: (Key, Int) -> Pair<Double, Double>)

    private val people = listOf(
        Person("dos pulgares", 0.24, 0.004, 0.7) { k, _ -> (if (k.cx < 5) 0.18 else -0.20) to 0.17 },
        Person("una mano", 0.25, 0.004, 0.7) { k, _ -> (0.05 + 0.026 * (9 - k.cx)) to (0.20 - 0.02 * k.cx) },
        Person("cambia de postura", 0.23, 0.004, 0.7) { k, word ->
            if (word / 60 % 2 == 0) (if (k.cx < 5) 0.16 else -0.18) to 0.15 else (0.06 + 0.028 * (9 - k.cx)) to (0.05 - 0.02 * k.cx)
        },
        Person("no mira ni corrige", 0.25, 0.008, 0.0) { k, _ -> (if (k.cx < 5) 0.12 else -0.14) to 0.20 },
        Person("cuidadosa", 0.17, 0.001, 0.9) { _, _ -> 0.0 to 0.05 },
    )


    @Test fun bench() = System.getProperty("langs", "es,pt").split(',').forEach(::run)

    private fun run(lang: String) {
        val lines = File("src/test/resources/frases-$lang.txt").readLines().take(Integer.getInteger("lines", 90))
        val out = people.map { person -> java.util.concurrent.CompletableFuture.supplyAsync { play(person, lang, lines) } }.map { it.get() }
        println("$lang | persona | letras mal | palabras mal al final (al empezar → ya aprendido) | con tildes | estropeadas | tildes de más")
        out.forEach(::println)
        // La 1.1, con las mismas personas y frases: 6–8 % de letras y 8–12 % de palabras mal.
        for (r in out) {
            val careful = r.person.name == "cuidadosa"
            assertTrue("$r", r.letters < if (careful) 0.6 else 3.8)
            assertTrue("$r", r.words < if (careful) 2.0 else 7.5)
            assertTrue("$r", r.broken < 1.5)
        }
    }

    private class Result(val person: Person, val letters: Double, val words: Double, val broken: Double, val text: String) {
        override fun toString() = text
    }

    private fun play(person: Person, lang: String, lines: List<String>): Result {
        val random = Random(11)
        val own = HashMap<String, Pair<Double, Double>>()
        val s = Session(listOf(lang))
        val half = lines.sumOf { it.split(' ').size } / 3
        val letters = IntArray(2); val badLetters = IntArray(2); val words = IntArray(2); val bad = IntArray(2); val accents = IntArray(2)
        var broken = 0; var tildes = 0
        var n = 0
        fun tap(c: Char) {
            val key = LETTERS.keyFor(c) ?: return
            val (bx, by) = person.bias(key, n)
            val (ox, oy) = own.getOrPut(key.id) { random.nextGaussian() * 0.05 to random.nextGaussian() * 0.05 }
            val x = key.cx + bx + ox + random.nextGaussian() * person.noise
            val y = key.cy + by + oy + random.nextGaussian() * person.noise * 0.85
            // La barra se pulsa por cualquier sitio, más bien por el centro.
            val along = if (c == ' ') random.nextGaussian() * 0.7 else 0.0
            s.press((x + along).toFloat().coerceIn(0f, 9.99f), y.toFloat().coerceIn(0f, 3.99f))
        }
        fun write(word: String, count: Boolean) {
            val i = if (n < half) 0 else 1
            var k = 0
            while (k < word.length) {
                val c = word[k]
                val r = random.nextDouble()
                when {
                    r < person.slips && k > 0 -> Unit
                    r < 2 * person.slips && k > 0 && k + 1 < word.length -> { tap(word[k + 1]); tap(c); k++ }
                    r < 2.6 * person.slips -> { tap(c); tap(c) }
                    else -> {
                        tap(c)
                        if (count && c != '\'') {
                            letters[i]++
                            if (s.field.text.lastOrNull()?.let(Letters::base) != Letters.base(c)) badLetters[i]++
                        }
                    }
                }
                k++
            }
        }
        for (line in lines) {
            for (word in line.split(' ')) {
                val i = if (n < half) 0 else 1
                val start = s.field.text.length
                write(word, true)
                val typed = s.field.text.drop(minOf(start, s.field.text.length))
                tap(' ')
                var final = s.field.text.drop(minOf(start, s.field.text.length)).trimEnd()
                words[i]++
                val wrong = Letters.bare(final.lowercase()).replace("'", "") != Letters.bare(word).replace("'", "")
                if (wrong) bad[i]++
                if (final.lowercase() != word) accents[i]++
                if (wrong && Letters.bare(typed.lowercase()) == Letters.bare(word)) broken++
                if (!wrong && final.lowercase() != word && word.all { Letters.base(it) == it }) tildes++
                if (wrong && random.nextDouble() < person.fixes) {
                    var guard = 0
                    while (s.field.text.length > start && guard++ < 60) s.logic.backspace()
                    write(word, false)
                    tap(' ')
                }
                if (!s.field.text.endsWith(' ')) s.logic.type(" ", null, s.clock)
                n++
            }
            s.logic.backspace()
            s.logic.type(".", null, s.clock); s.logic.type(" ", null, s.clock)
        }
        fun pc(a: Int, b: Int) = "%.1f".format(100.0 * a / b)
        val text = "%-20s| %s → %s | %s → %s | %s → %s | %s | %s".format(person.name, pc(badLetters[0], letters[0]), pc(badLetters[1], letters[1]),
            pc(bad[0], words[0]), pc(bad[1], words[1]), pc(accents[0], words[0]), pc(accents[1], words[1]), pc(broken, words.sum()), pc(tildes, words.sum()))
        fun share(a: IntArray, b: IntArray) = 100.0 * a.sum() / b.sum()
        return Result(person, share(badLetters, letters), share(bad, words), 100.0 * broken / words.sum(), text)
    }
}
