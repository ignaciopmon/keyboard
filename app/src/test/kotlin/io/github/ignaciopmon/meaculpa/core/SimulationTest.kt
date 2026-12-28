package io.github.ignaciopmon.meaculpa.core

import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * Pulgares simulados: desvío propio de cada mano, algo más hacia los bordes, y ruido.
 * Compara el teclado que aprende con el mismo teclado sin aprender, sobre los mismos toques.
 */
class SimulationTest {
    private class Thumbs(val name: String, val noiseX: Double, val noiseY: Double, val bias: (Key) -> Pair<Double, Double>)

    private val people = listOf(
        Thumbs("dos pulgares, cae bajo y hacia dentro", 0.20, 0.17) { k -> (if (k.cx < 5) 0.20 else -0.22) to 0.18 },
        Thumbs("una mano (derecha), se queda corto a la izquierda", 0.22, 0.18) { k -> (0.05 + 0.028 * (9 - k.cx)) to (0.20 - 0.02 * k.cx) },
        Thumbs("puntería perfecta de media", 0.17, 0.15) { 0.0 to 0.0 },
    )

    private val text: String by lazy {
        // Texto de prueba: palabras del diccionario según su frecuencia real.
        val random = Random(7)
        val words = java.io.File("src/main/assets/dict/es.txt").readLines().map { it.split('\t') }
            .filter { w -> w[0].length in 2..10 && w[0].all { LETTERS.keyFor(it) != null } }
            .map { it[0].lowercase() to Math.pow(10.0, it[1].toInt() / 100.0) }
        val total = words.sumOf { it.second }
        val cumulative = DoubleArray(words.size)
        words.foldIndexed(0.0) { i, acc, w -> (acc + w.second).also { cumulative[i] = it } }
        List(2500) {
            val at = java.util.Arrays.binarySearch(cumulative, random.nextDouble() * total)
            words[(if (at < 0) -at - 1 else at).coerceAtMost(words.size - 1)].first
        }.joinToString(" ")
    }

    @Test fun `aprender reduce las erratas`() {
        println("persona | toques | erratas fijo | erratas aprendiendo (2ª mitad)")
        for (person in people) {
            val random = Random(42)
            val model = TouchModel()
            val stats = LearningStats()
            val memory = TypingMemory({ LETTERS }, model, stats)
            memory.reset(0)
            val fixed = Geometry(LETTERS)
            var adaptive = Geometry(LETTERS)
            var fixedMiss = 0; var adaptiveMiss = 0; var n = 0
            text.forEachIndexed { i, c ->
                val key = LETTERS.keyFor(c)!!
                val (bx, by) = person.bias(key)
                val x = (key.cx + bx + random.nextGaussian() * person.noiseX).toFloat().coerceIn(0f, 9.99f)
                val y = (key.cy + by + random.nextGaussian() * person.noiseY).toFloat().coerceIn(0f, 3.99f)
                val hit = adaptive.hitTest(x, y)
                if (i > text.length / 2) {
                    n++
                    if (fixed.hitTest(x, y) != key) fixedMiss++
                    if (hit != key) adaptiveMiss++
                }
                // La persona ve la errata y la corrige; el segundo intento lo damos por bueno.
                val typed = hit.char
                if (typed != null) memory.typed(typed, Tap(x, y, hit.id))
                if (hit != key) { if (typed != null) memory.erased(1); memory.typed(key.char!!, null) }
                if (c == ' ') { memory.settle(1); adaptive = Geometry(LETTERS, model.fit(LETTERS)) }
            }
            println("%s | %d | %.1f %% | %.1f %%".format(person.name, n, 100.0 * fixedMiss / n, 100.0 * adaptiveMiss / n))
            if (person.name.startsWith("puntería")) assertTrue("no debe perjudicar a quien ya acierta", adaptiveMiss - fixedMiss < n * 0.003)
            else assertTrue("${person.name}: $fixedMiss → $adaptiveMiss", adaptiveMiss < fixedMiss * 0.6)
        }
    }

    @Test fun `la autocorreccion arregla erratas y no estropea lo correcto`() {
        val sources = listOf(Source(dictionary("es")))
        for (noise in listOf(0.0, 0.20, 0.28)) {
            val random = Random(3)
            val geometry = Geometry(LETTERS)
            var raw = 0; var after = 0; var broken = 0; var time = 0L
            val words = text.split(' ').take(1500)
            for (word in words) {
                val taps = word.map { c ->
                    val key = LETTERS.keyFor(c)!!
                    val x = (key.cx + random.nextGaussian() * noise).toFloat().coerceIn(0f, 9.99f)
                    val y = (key.cy + random.nextGaussian() * noise * 0.8).toFloat().coerceIn(0f, 2.99f)
                    val hit = geometry.hitTest(x, y).takeIf { it.char?.isLetter() == true } ?: key
                    Tap(x, y, hit.id)
                }
                val typed = taps.map { it.keyId[0] }.joinToString("")
                val plain = Letters.fold(word)
                val start = System.nanoTime()
                val result = Decoder(geometry, sources).suggest(typed, taps)
                time += System.nanoTime() - start
                val final = (result.correction ?: typed).lowercase()
                if (typed != plain) raw++
                if (Letters.fold(final) != plain) after++
                if (typed == plain && Letters.fold(final) != plain) broken++
            }
            println("ruido %.2f | palabras con errata %.1f %% → %.1f %% | correctas estropeadas %.2f %% | %.2f ms por palabra".format(
                noise, 100.0 * raw / words.size, 100.0 * after / words.size, 100.0 * broken / words.size, time / 1e6 / words.size))
            assertTrue(broken <= words.size * 0.01)
            if (noise > 0) assertTrue(after < raw * 0.5)
        }
    }
}
