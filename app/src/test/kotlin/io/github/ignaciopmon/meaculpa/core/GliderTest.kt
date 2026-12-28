package io.github.ignaciopmon.meaculpa.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Trazos de mentira, con lo que tienen los de verdad: esquinas redondeadas, pulso y frenadas en las letras. */
class GliderTest {
    private val spanish = listOf(Source(dictionary("es")))
    private val glider = Glider(LETTERS, spanish, null, RUDE)

    /** Va de letra a letra atajando en las esquinas; [stop], milisegundos parado en cada una. */
    private fun trace(
        word: String, seed: Long = 1, pulse: Float = 0.08f, dx: Float = 0f, dy: Float = 0f,
        stop: Int = 0, every: Int = 10, speed: Float = 0.012f, layout: KeyLayout = LETTERS,
    ): Trail {
        val random = Random(seed)
        fun shake() = (random.nextGaussian() * pulse).toFloat()
        val stops = Letters.fold(word).map { c ->
            val key = layout.keyFor(c)!!
            floatArrayOf(key.cx + dx + shake(), key.cy + dy + shake())
        }
        val trail = Trail()
        var time = 0f
        var (x, y) = stops[0]
        trail.add(x, y, 0)
        for (to in stops.drop(1)) {
            val far = hypot(to[0] - x, to[1] - y)
            val steps = maxOf(1, (far / (speed * every)).toInt())
            for (i in 1..steps) {
                time += every
                // El dedo sigue al objetivo con retraso: por eso redondea.
                val px = trail.x[trail.size - 1]
                val py = trail.y[trail.size - 1]
                val aimX = x + (to[0] - x) * i / steps
                val aimY = y + (to[1] - y) * i / steps
                trail.add(px + (aimX - px) * 0.7f, py + (aimY - py) * 0.7f, time.toInt())
            }
            x = to[0]; y = to[1]
            if (stop > 0) { time += stop; trail.add(x, y, time.toInt()) }
        }
        time += every
        trail.add(x, y, time.toInt())
        return trail
    }

    private fun Glider.best(trail: Trail) = read(trail).firstOrNull()

    @Test fun palabrasCorrientes() {
        val words = listOf(
            "que", "de", "la", "no", "por", "para", "una", "como", "pero", "todo", "hola", "casa", "gracias", "bien",
            "mañana", "trabajo", "tiempo", "siempre", "nosotros", "importante", "teléfono", "universidad", "problema", "verdad",
        )
        var good = 0
        var all = 0
        for (word in words) for (seed in 1L..4L) { all++; if (glider.best(trace(word, seed)) == word) good++ }
        assertTrue("$good de $all", good >= all * 95 / 100)
    }

    @Test fun lasTildesNoSeTrazan() {
        assertEquals("también", glider.best(trace("tambien")))
        assertEquals("canción", glider.best(trace("cancion")))
        assertEquals("vergüenza", glider.best(trace("verguenza")))
    }

    @Test fun laEñeTieneSuTecla() {
        assertEquals("año", glider.best(trace("año")))
        assertEquals("español", glider.best(trace("español")))
        assertEquals("niño", glider.best(trace("niño")))
    }

    @Test fun lasDoblesSeTrazanUnaVez() {
        for (stop in listOf(0, 180)) {
            assertEquals("calle", glider.best(trace("calle", stop = stop)))
            assertEquals("desarrollo", glider.best(trace("desarrollo", stop = stop)))
            assertEquals("leer", glider.best(trace("leer", stop = stop)))
        }
    }

    @Test fun esquinasMuyRedondasYPocosPuntos() {
        for (word in listOf("gracias", "tiempo", "nosotros", "trabajo")) assertEquals(word, glider.best(trace(word, every = 40, speed = 0.02f)))
    }

    @Test fun unaSolaTecla() {
        val i = LETTERS.keyFor('a')!!
        val still = Trail().apply { for (t in 0..40) add(i.cx + 0.01f * (t % 2), i.cy, t * 10) }
        val got = glider.read(still)
        assertTrue("$got", got.isEmpty() || Letters.fold(got[0]).all { it == 'a' })
    }

    @Test fun trazosVaciosOdeUnPunto() {
        assertEquals(emptyList<String>(), glider.read(Trail()))
        assertEquals(emptyList<String>(), glider.read(Trail(), live = true))
        // Ni lo que quedara de la lectura anterior.
        glider.read(trace("gracias"), live = true)
        assertEquals(emptyList<String>(), glider.read(Trail(), live = true))
        glider.read(Trail().apply { add(5f, 1f, 0) })
        glider.read(Trail().apply { add(5f, 1f, 0) }, live = true)
        assertEquals(emptyList<String>(), glider.read(Trail().apply { add(Float.NaN, Float.NaN, 0); add(Float.POSITIVE_INFINITY, 0f, 5) }))
    }

    @Test fun fueraDelTeclado() {
        val far = Trail().apply { for (t in 0..60) add(-30f - t, 40f + t, t * 10) }
        assertEquals(emptyList<String>(), glider.read(far))
    }

    @Test fun puntosRotosEnMedio() {
        val good = trace("gracias")
        val broken = Trail()
        for (i in 0 until good.size) {
            broken.add(good.x[i], good.y[i], good.at[i])
            if (i % 7 == 3) broken.add(Float.NaN, good.y[i], good.at[i])
        }
        assertEquals("gracias", glider.best(broken))
    }

    @Test fun unGarabatoLarguisimoNoSeCuelga() {
        val random = Random(3)
        val scribble = Trail()
        for (t in 0..20_000) scribble.add(5 + 5 * cos(t * 0.05f) + random.nextFloat(), 1.5f + 1.5f * sin(t * 0.031f), t * 8)
        val start = System.nanoTime()
        glider.read(scribble)
        glider.read(scribble, live = true)
        assertTrue((System.nanoTime() - start) / 1e9 < 2)
    }

    @Test fun sinTiempoTambienSeLee() {
        val good = trace("gracias")
        val flat = Trail().apply { for (i in 0 until good.size) add(good.x[i], good.y[i], 0) }
        assertEquals("gracias", glider.best(flat))
    }

    @Test fun loQueNoSeQuiereNoSale() {
        val word = "gracias"
        val picky = Glider(LETTERS, spanish, null, setOf(word))
        assertFalse(word in picky.read(trace(word)))
        val only = Glider(LETTERS, listOf(Source(Dictionary.of(mapOf(word to 500)))), null, setOf(word))
        assertEquals(listOf(word), only.read(trace(word)))
    }

    @Test fun cadaIdiomaConLoSuyo() {
        val both = Glider(LETTERS, listOf(Source(dictionary("es")), Source(dictionary("en"), 60)))
        assertEquals("gracias", both.best(trace("gracias")))
        assertEquals("because", both.best(trace("because")))
        assertEquals("don't", both.best(trace("dont")))
    }

    @Test fun lasTuyasTambien() {
        val own = Glider(LETTERS, spanish + Source(Dictionary.of(mapOf("kubernetes" to 450))))
        assertEquals("kubernetes", own.best(trace("kubernetes")))
    }

    @Test fun enVivoVaProponiendoYAcabaIgual() {
        for (word in listOf("importante", "universidad", "nosotros", "gracias")) {
            val whole = trace(word)
            val trail = Trail()
            var early = -1
            for (i in 0 until whole.size) {
                trail.add(whole.x[i], whole.y[i], whole.at[i])
                if (i % 6 != 5 && i != whole.size - 1) continue
                val got = glider.read(trail, 1, live = true)
                assertTrue(got.size <= 1)
                if (early < 0 && got.firstOrNull() == word) early = i
            }
            assertEquals(word, glider.read(trail, 1, live = true).first())
            assertEquals(word, glider.best(trail))
            assertTrue("$word: $early de ${whole.size}", early in 0 until whole.size)
        }
    }

    /** Al leer en vivo un trazo nuevo no queda nada del anterior, aunque se reutilice el mismo [Trail]. */
    @Test fun enVivoNoMezclaTrazos() {
        val trail = Trail()
        for (word in listOf("importante", "casa", "universidad")) {
            trail.clear()
            val whole = trace(word)
            for (i in 0 until whole.size) { trail.add(whole.x[i], whole.y[i], whole.at[i]); if (i % 6 == 5) glider.read(trail, 1, live = true) }
            assertEquals(word, glider.read(trail, 1, live = true).first())
        }
    }

    /** Con la pantalla a ritmo fijo, dos trazos distintos tienen sus puntos en los mismos milisegundos. */
    @Test fun enVivoNoConfundeTrazosAlMismoRitmo() {
        val trail = Trail()
        for (word in listOf("gracias", "nosotros", "gracias")) {
            val whole = trace(word)
            trail.clear()
            for (i in 0 until whole.size) trail.add(whole.x[i], whole.y[i], i * 8)
            assertEquals(word, glider.read(trail, 1, live = true).first())
        }
    }

    @Test fun aprendePorDondePasas() {
        val words = listOf("gracias", "tiempo", "casa", "trabajo", "nosotros", "importante", "mañana", "problema", "siempre", "verdad")
        fun taught(dx: Float, dy: Float) = TouchModel().also { strokes ->
            for (round in 0..3) for ((n, word) in words.withIndex()) Glider.teach(trace(word, round * 100L + n, dx = dx, dy = dy), word, LETTERS, strokes)
        }
        // Frente a quien traza igual pero centrado: las esquinas ya se redondean hacia dentro.
        val centred = taught(0f, 0f).fit(LETTERS, false)
        val shifted = taught(0.3f, 0.2f)
        for (c in "aeot") {
            val i = LETTERS.keys.indexOf(LETTERS.keyFor(c)!!)
            val fit = shifted.fit(LETTERS, false)[i]
            assertEquals("$c", 0.3f, fit.dx - centred[i].dx, 0.12f)
            assertEquals("$c", 0.2f, fit.dy - centred[i].dy, 0.12f)
        }
        assertEquals("gracias", Glider(LETTERS, spanish, shifted).best(trace("gracias", 7, dx = 0.3f, dy = 0.2f)))
    }

    @Test fun unTrazoDeOtraPalabraNoEnseña() {
        val strokes = TouchModel()
        Glider.teach(trace("gracias"), "nosotros", LETTERS, strokes)
        Glider.teach(Trail(), "gracias", LETTERS, strokes)
        Glider.teach(trace("gracias"), "", LETTERS, strokes)
        assertTrue(strokes.stats.isEmpty())
    }
}
