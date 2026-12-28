package io.github.ignaciopmon.meaculpa.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** Lo que se aprende de una persona: sus dedos, sus palabras y sus despistes. */
class LearningTest {
    // --- Contexto -------------------------------------------------------------------------------------

    @Test fun `lo de antes del cursor se trocea como en el entrenamiento`() {
        assertEquals(Before("que", "tal"), Before.of("Hola, tal que "))
        assertEquals(Before(Before.START), Before.of(""))
        assertEquals(Before(Before.START), Before.of("Adiós. "))
        assertEquals(Before(Before.QUESTION), Before.of("Oye, ¿"))
        assertEquals(Before("qué", Before.QUESTION), Before.of("¿Qué "))
        assertEquals(Before("sí", Before.START), Before.of("Sí, "))
        assertEquals(Before(Before.NUMBER, "las"), Before.of("a las 10 "))
        assertEquals(Before("don't", "i"), Before.of("I don’t "))
        assertEquals(Before("hola", Before.START), Before.of("fin\nhola "))
    }

    @Test fun `el contexto elige la tilde`() {
        assertEquals("¿qué haces ", Session().type("¿que haces ").field.text)
        assertEquals("dice que haces ", Session().type("dice que haces ").field.text)
        assertEquals("me gusta más ", Session().type("me gusta mas ").field.text)
    }

    @Test fun `propone la palabra siguiente solo cuando se va escribiendo`() {
        val s = Session()
        assertTrue("en un campo recién abierto no se propone nada", s.suggestions.words.isEmpty())
        s.type("buenos ")
        assertEquals("días", s.suggestions.words[0])
        s.logic.pick("días")
        assertEquals("buenos días ", s.field.text)
        s.type(",")
        assertEquals("buenos días, ", s.field.text)
        s.logic.cursorMoved(3, false)
        assertTrue(s.suggestions.typed.isNotEmpty() || s.suggestions.words.isEmpty())
    }

    @Test fun `no propone palabrotas ni corrige hacia ellas`() {
        val s = Session()
        for (start in listOf("hijo de ", "vete a la ", "eres un ", "me cago en la ", "no me ")) {
            s.type(start)
            assertTrue("$start → ${s.suggestions.words}", s.suggestions.words.none { it.lowercase() in RUDE })
        }
        assertNotEquals("puta ", Session().type("pute ").field.text)
        // Pero si alguien las escribe, bien escritas están.
        assertEquals("joder ", Session().type("joder ").field.text)
    }

    // --- Costumbres -----------------------------------------------------------------------------------

    @Test fun `aprende lo que sueles poner detras`() {
        val s = Session()
        assertFalse("croquetas" in s.type("mis ").suggestions.words)
        repeat(4) { s.type("croquetas y mis ") }
        assertEquals("croquetas", s.suggestions.words[0])
        s.habits.forget("croquetas")
        s.type("cosas y mis ")
        assertFalse("croquetas" in s.suggestions.words)
    }

    @Test fun `lo que se cambia a mano dos veces ya se cambia solo`() {
        val s = Session()
        repeat(2) {
            s.type("pexto")
            s.logic.pick("perfecto")
        }
        assertEquals("perfecto", s.habits.fix("pexto", known = false))
        s.type("pexto ")
        assertTrue(s.field.text, s.field.text.endsWith("perfecto perfecto perfecto "))
    }

    @Test fun `una palabra ya cerrada que se reescribe tambien ensena`() {
        val s = Session().type("esa casa <<<<<cosa ")
        assertEquals("esa cosa ", s.field.text)
        assertEquals(listOf("casa⇒cosa"), s.fixed)
        // Pero «casa» existe: para cambiarla sola haría falta mucho más que esto.
        assertEquals("la casa ", Session().type("la casa ").field.text)
    }

    @Test fun `completar una palabra no es corregirla`() {
        val s = Session().type("murci")
        s.logic.pick("murciélago")
        assertTrue(s.fixed.isEmpty())
    }

    @Test fun `deshacer correcciones lo vuelve mas prudente y dejarlas, menos`() {
        val habits = Habits()
        val before = habits.caution
        repeat(6) { habits.refused("aa$it", "bb$it") }
        assertTrue(habits.caution > before + 1)
        habits.undone = 0f; habits.kept = 300f
        assertTrue(habits.caution < before)
    }

    @Test fun `distingue los despistes`() {
        assertEquals(Habits.Slip.MISSING, Habits.slip("pero", "perro"))
        assertEquals(Habits.Slip.DOUBLED, Habits.slip("holla", "hola"))
        assertEquals(Habits.Slip.EXTRA, Habits.slip("hopla", "hola"))
        assertEquals(Habits.Slip.SWAPPED, Habits.slip("preo", "pero"))
        assertNull(Habits.slip("pero", "pera"))
        val habits = Habits()
        val before = habits.cost(Habits.Slip.SWAPPED)
        repeat(40) { habits.fixed("preo", "pero", sure = false) }
        assertTrue("quien cambia el orden a menudo lo tiene más barato", habits.cost(Habits.Slip.SWAPPED) < before - 0.5f)
    }

    @Test fun `las costumbres no crecen sin fin`() {
        val habits = Habits()
        val random = Random(1)
        repeat(60_000) { habits.saw("p${(random.nextGaussian() * 3000).toInt()}", Before("a${random.nextInt(400)}", "b${random.nextInt(400)}")) }
        assertTrue("${habits.words.size}", habits.words.size < 12_000)
        assertTrue("${habits.pairs.values.sumOf { it.size }}", habits.pairs.values.sumOf { it.size } < 80_000)
    }

    @Test fun `escribir mucho «Él» no convierte cada «El» en «Él»`() {
        for ((once, again) in listOf("él vino. " to "el coche ", "sí. " to "si vienes ", "qué risa. " to "que venga ", "está mal. " to "esta tarde ")) {
            val s = Session()
            repeat(5) { s.type(once) }
            val at = s.field.text.length
            assertEquals(again, s.type(again).field.text.substring(at))
        }
        // Y las tildes que tocan se siguen poniendo.
        val s = Session()
        repeat(5) { s.type("mas caro. ") }
        assertTrue(s.type("quiero mas ").field.text.endsWith("quiero más "))
    }

    @Test fun `lo que se repite no se come las palabras parecidas bien pulsadas`() {
        for ((usual, rare) in listOf("la vaca" to "la baca", "el caso" to "el cazo", "el pero" to "el peto", "la rata" to "la tata")) {
            val s = Session().apply { aim = false }
            repeat(3) { s.type("$usual y ") }
            val at = s.field.text.length
            assertEquals("$rare ", s.type("$rare ").field.text.substring(at))
        }
    }

    @Test fun `lo que se cambia siempre conserva sus mayusculas`() {
        val s = Session()
        repeat(2) { s.type("mdrd"); s.logic.pick("Madrid") }
        assertTrue(s.type("mdrd ").field.text, s.field.text.endsWith("Madrid Madrid Madrid "))
        val t = Session()
        repeat(2) { t.type("PXT"); t.logic.pick("PERFECTO") }
        assertTrue(t.type("pxt ").field.text, t.field.text.endsWith("PERFECTO perfecto "))
        // Las siglas y las marcas, como son.
        val u = Session(listOf("es", "en"))
        repeat(2) { u.type("ifn"); u.logic.pick("iPhone") }
        assertTrue(u.type("ifn ").field.text, u.field.text.endsWith("iPhone iPhone iPhone "))
    }

    @Test fun `alargar una palabra no es haberse comido una letra`() {
        val s = Session()
        val before = s.habits.cost(Habits.Slip.MISSING)
        for (word in listOf("casa", "perro", "mesa", "libro", "amigo")) s.type("la $word <s y ")
        s.type("cas<sa ")
        assertTrue(s.fixed.toString(), s.fixed.isEmpty())
        assertTrue(s.habits.cost(Habits.Slip.MISSING) >= before)
    }

    @Test fun `borrar palabras enteras no es retocarlas`() {
        val s = Session().type("la casa <")
        s.logic.deleteWord()
        s.type("cosa ")
        assertEquals("la cosa ", s.field.text)
        assertTrue(s.fixed.toString(), s.fixed.isEmpty())
    }

    // --- Toques ---------------------------------------------------------------------------------------

    @Test fun `en plena letra manda el dedo aunque no pegue nada`() {
        val s = Session()
        for (c in "qzxwkj") {
            val key = LETTERS.keyFor(c)!!
            for (dx in listOf(-0.15f, 0f, 0.15f)) for (dy in listOf(-0.15f, 0f, 0.15f)) {
                assertEquals(key, s.geometry.hitTest(key.cx + dx, key.cy + dy, s.suggestions.odds))
            }
        }
    }

    @Test fun `en la frontera decide lo que se esta escribiendo`() {
        val s = Session().type("q")
        val i = LETTERS.keyFor('i')!!
        val u = LETTERS.keyFor('u')!!
        s.press(i.left + 0.06f, i.cy)
        assertEquals("detrás de q casi siempre va una u", "qu", s.field.text)
        val other = Session().type("v")
        other.press(u.right - 0.06f, u.cy)
        assertEquals("vi", other.field.text)
    }

    @Test fun `un espacio metido en medio de una palabra se deshace`() {
        val s = Session().type("me ro")
        val b = LETTERS.keyFor('b')!!
        s.aim = false
        s.press(b.cx, 3.1f)
        assertEquals("me ro ", s.field.text)
        s.aim = true
        s.type("o el movil ")
        assertTrue(s.field.text, s.field.text.startsWith("me robo el ") || s.field.text.startsWith("me robó el "))
        // Dos palabras de verdad se quedan como están.
        assertEquals("voy a ver ", Session().type("voy a ver ").field.text)
        assertEquals("ir de paseo ", Session().type("ir de paseo ").field.text)
    }

    @Test fun `y si no lo era, borrar lo devuelve a dos palabras`() {
        val s = Session().type("me ro")
        s.aim = false
        s.press(LETTERS.keyFor('b')!!.cx, 3.1f)
        s.aim = true
        s.type("o ")
        assertFalse(s.field.text == "me ro o ")
        s.logic.backspace()
        assertEquals("me ro o ", s.field.text)
        s.type("no ")
        assertEquals("me ro o no ", s.field.text)
    }

    @Test fun `unir dos palabras no se come ninguna letra`() {
        // Ni aunque el espacio cayera hacia las letras y lo demás no esté en el diccionario.
        for (phrase in listOf("dime q tal ", "hola k tal ", "salgo d trabajar ", "gracias x todo ", "nos vemos mañana x la tarde ", "estoy en casa d ana ", "el plan b ", "la talla l ")) {
            for (up in listOf(0f, 0.15f, 0.25f)) {
                val s = Session()
                for (c in phrase) LETTERS.keyFor(c)!!.let { s.press(it.cx, it.cy - if (c == ' ') up else 0f) }
                assertEquals(phrase, s.field.text.lowercase())
            }
        }
    }

    @Test fun `unas decenas de toques mueven tambien las teclas que no se han tocado`() {
        val model = TouchModel()
        for (c in "asdfg") repeat(6) { val k = LETTERS.keyFor(c)!!; model.learn(k, k.cx + 0.2f, k.cy + 0.15f, 1f) }
        val fits = model.fit(LETTERS, now = false)
        val w = fits[LETTERS.keys.indexOf(LETTERS.keyFor('w'))]
        val p = fits[LETTERS.keys.indexOf(LETTERS.keyFor('p'))]
        assertTrue("w ${w.dx}", w.dx > 0.12f && w.dy > 0.09f)
        assertTrue("lo de una mano pesa menos en la otra: ${w.dx} ${p.dx}", p.dx < w.dx - 0.04f)
        assertTrue(fits.all { it.dx.isFinite() && it.dy.isFinite() && it.sx > 0.1f && it.sy > 0.1f })
    }

    @Test fun `nota enseguida que se ha cambiado de mano`() {
        val random = Random(3)
        val model = TouchModel()
        fun tap(c: Char, dx: Float) {
            val k = LETTERS.keyFor(c)!!
            model.learn(k, k.cx + dx + (random.nextGaussian() * 0.15).toFloat(), k.cy + (random.nextGaussian() * 0.12).toFloat(), 1f)
        }
        val text = "elveloz murcielagohinducomiafeliz".filter { it != ' ' }
        repeat(12) { for (c in text) tap(c, -0.1f); model.fit(LETTERS) }
        val g = LETTERS.keys.indexOf(LETTERS.keyFor('g'))
        val before = model.fit(LETTERS)[g].dx
        for (c in text.take(16)) tap(c, 0.2f)
        val now = model.fit(LETTERS)[g].dx
        val habit = model.fit(LETTERS, now = false)[g].dx
        assertTrue("$before → $now (de siempre $habit)", now > before + 0.12f && habit < before + 0.06f)
        model.posture.fade(0.0)
        assertEquals(habit, model.fit(LETTERS)[g].dx, 0.001f)
    }

    @Test fun `si las teclas cambian de tamano, el desvio en milimetros es el mismo`() {
        val model = TouchModel()
        val k = LETTERS.keyFor('g')!!
        repeat(40) { model.learn(k, k.cx + 0.1f, k.cy + 0.2f + 0.01f * (it % 5), 1f) }
        val i = LETTERS.keys.indexOf(k)
        val before = model.fit(LETTERS, now = false)[i]
        model.resize(1.0, 1.25)
        val after = model.fit(LETTERS, now = false)[i]
        assertEquals(before.dx, after.dx, 0.01f)
        assertEquals(before.dy / 1.25f, after.dy, 0.012f)
    }

    @Test fun `el entrenamiento elige frases con las letras que menos conoce`() {
        val phrases = listOf("la casa de la sala", "mesa y cama", "kiwi zumo xilofono", "wok y yogur", "la cama de la casa")
        val known = { c: Char -> if (c in "aeslcmd y") 300.0 else 0.0 }
        val chosen = Practice.choose(phrases, known, 2, Random(3))
        assertEquals(setOf("kiwi zumo xilofono", "wok y yogur"), chosen.toSet())
        assertEquals(phrases.toSet(), Practice.choose(phrases, known, 9, Random(3)).toSet())
    }
}
