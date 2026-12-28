package io.github.ignaciopmon.meaculpa.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random

class DecoderTest {
    /** El decodificador guarda lo andado de una letra a la siguiente: tiene que dar lo mismo que empezando de nuevo. */
    @Test fun `seguir letra a letra es lo mismo que buscar desde cero`() {
        val random = Random(5)
        val habits = Habits()
        val own = Source(Dictionary.of(mapOf("wifi" to 420, "holi" to 410)), personal = true)
        val views = listOf("es", "en").map { Expectation(dictionary(it), context(it), habits) }
        val sources = LanguageMix(views).sources() + own
        val model = TouchModel()
        var checked = 0
        for (line in File("src/test/resources/frases-es.txt").readLines().shuffled(random).take(20)) {
            var text = ""
            for (word in line.split(' ')) {
                val before = Before.of(text)
                val geometry = Geometry(LETTERS, model.fit(LETTERS))
                fun fresh() = Decoder(geometry, sources, emptySet(), habits, RUDE, CHAT)
                val decoder = fresh()
                decoder.look(before)
                val typed = StringBuilder()
                val taps = ArrayList<Tap?>()
                fun check() {
                    fun all(s: Suggestions) = listOf(s.typed, s.words, s.correction, s.odds?.toList(), s.score)
                    assertEquals("«$typed» detrás de $before", all(fresh().suggest(typed.toString(), taps.toList(), before)), all(decoder.suggest(typed.toString(), taps.toList(), before)))
                    checked++
                }
                for (c in word) {
                    val key = LETTERS.keyFor(c) ?: continue
                    val x = key.cx + (random.nextGaussian() * .3).toFloat()
                    val y = key.cy + (random.nextGaussian() * .25).toFloat()
                    val hit = geometry.hitTest(x, y)
                    // Alguna letra se queda sin teclear, otras van en mayúscula o sin que se sepa dónde se tocó.
                    if (random.nextInt(30) == 0) continue
                    val letter = hit.char ?: c
                    typed.append(if (random.nextInt(20) == 0) letter.uppercaseChar() else letter)
                    taps += if (random.nextInt(15) == 0) null else Tap(x, y, hit.id)
                    check()
                    if (random.nextInt(12) == 0) {
                        typed.setLength(typed.length - 1)
                        taps.removeAt(taps.size - 1)
                        if (typed.isNotEmpty()) check()
                    }
                    // Mirar otro contexto entre medias no deja nada del anterior.
                    if (random.nextInt(25) == 0) { decoder.look(Before("de")); decoder.look(before) }
                    model.learn(key, x, y, 1f)
                }
                habits.saw(word, before)
                text += "$word "
            }
        }
        assertTrue("$checked búsquedas", checked > 300)
    }
}
