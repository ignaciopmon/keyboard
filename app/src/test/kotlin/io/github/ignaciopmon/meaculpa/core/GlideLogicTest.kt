package io.github.ignaciopmon.meaculpa.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Qué pasa en el texto con las palabras que llegan de un trazo. Quién las lee es cosa de [Glider]. */
class GlideLogicTest {
    /** Desliza una palabra; las demás son las alternativas. */
    private fun Session.glide(vararg words: String, capital: Boolean = false, lock: Boolean = false) = apply {
        clock += 1000
        logic.aim()
        logic.glide(words.toList(), Trail(), capital, lock, clock)
    }

    private fun Session.expect(text: String) = apply { assertEquals(text, field.text) }

    @Test fun `se separa sola de lo de delante y no deja nada detras`() {
        Session().glide("hola").expect("hola").glide("que").expect("hola que").glide("tal").expect("hola que tal")
        for ((before, after) in listOf(
            "hola" to "hola casa", "hola " to "hola casa", "hola\n" to "hola\ncasa", "hola," to "hola, casa", "hola." to "hola. casa",
            "¿" to "¿casa", "dijo (" to "dijo (casa", "5" to "5 casa", "😀" to "😀 casa", "@" to "@casa", "ex-" to "ex-casa",
            "dijo \"" to "dijo \"casa", "dijo \"hola\"" to "dijo \"hola\" casa", "" to "casa",
        )) Session(text = before).glide("casa").expect(after)
    }

    @Test fun `lo que venga despues sabe si va pegado`() {
        Session().glide("hola").type(" ").expect("hola ").type("que ").expect("hola que ")
        Session().glide("hola").type(",").expect("hola,").glide("que").expect("hola, que").type(".").expect("hola, que.")
        Session().glide("hola").type("que ").expect("hola que ")
        Session().glide("son").apply { logic.type("5", null, clock) }.expect("son 5")
        Session().glide("dijo").apply { logic.type("(", null, clock); glide("hola"); logic.type(")", null, clock) }.expect("dijo (hola)")
        Session().glide("dijo").apply { logic.type("\"", null, clock); glide("hola"); logic.type("\"", null, clock); glide("y") }.expect("dijo \"hola\" y")
        Session().glide("hola").apply { logic.insert("😀"); logic.insert("😀") }.expect("hola 😀😀")
        Session().glide("yo").apply { logic.type("@", null, clock) }.expect("yo@").glide("casa").expect("yo@casa")
        Session().glide("hola").apply { logic.enter() }.expect("hola\n").glide("que").expect("hola\nque")
        // Dos espacios seguidos siguen siendo un punto.
        Session().glide("hola").apply { logic.type(" ", null, 10_000); logic.type(" ", null, 10_200) }.expect("hola. ")
        Session(listOf("en")).glide("don").apply { logic.type("'", null, clock) }.type("t ").expect("don't ")
    }

    @Test fun `mayusculas segun toque`() {
        Session().glide("hola", capital = true).expect("Hola").glide("adiós", lock = true).expect("Hola ADIÓS")
        Session().glide("Madrid").expect("Madrid").glide("DNI").expect("Madrid DNI")
        Session().glide("iPhone", capital = true).expect("iPhone")
        val s = Session().apply { field.sentences = true }
        // El espacio lo pone el trazo: hasta entonces nadie sabía que tocaba mayúscula.
        s.glide("hola", capital = true).type(".").glide("casa", "cosa").expect("Hola. Casa")
        assertEquals(listOf("Cosa"), s.suggestions.words)
        // Quien quita la mayúscula a mano, manda.
        s.type(". ").glide("casa").expect("Hola. Casa. casa")
        Session().apply { field.shouting = true }.glide("hola", "ola", capital = true).expect("HOLA")
    }

    @Test fun `la tira ensena la elegida y las otras`() {
        val s = Session().glide("casa", "cosa", "caso", "casa")
        assertEquals("casa", s.suggestions.typed)
        assertEquals(listOf("cosa", "caso"), s.suggestions.words)
        assertNull(s.suggestions.correction)
        s.logic.hide("cosa")
        assertEquals(listOf("caso"), s.suggestions.words)
        assertTrue("la siguiente letra ya es de otra palabra", s.suggestions.odds != null)
    }

    @Test fun `elegir otra la cambia en el sitio`() {
        fun session() = Session().glide("la").glide("casa", "cosa").apply { logic.pick("cosa") }
        session().type(" ").expect("la cosa ")
        session().type(",").expect("la cosa, ")
        session().type("y ").expect("la cosa y ")
        session().glide("roja").expect("la cosa roja")
        val s = Session(text = "la  roja").apply { field.cursor = 3; logic.cursorMoved(3, false) }
        s.glide("casa", "cosa").expect("la casa roja").logic.pick("cosa")
        s.expect("la cosa roja")
        // La que ya está puesta también se puede tocar.
        Session().glide("casa", "cosa").apply { logic.pick("casa") }.type(" ").expect("casa ")
    }

    @Test fun `borrar la quita entera con el espacio que trajo`() {
        Session().glide("hola").glide("casa").type("<").expect("hola").type("<").expect("hol")
        Session(text = "hola ").glide("casa").type("<").expect("hola ").glide("que").expect("hola que")
        Session().type("manana").glide("casa").type("<").expect("mañana").glide("voy").expect("mañana voy")
        // Cerrada con un espacio ya es una palabra cualquiera.
        Session().glide("hola").type(" <").expect("hola").type("<").expect("hol")
        Session().glide("casa").apply { logic.deleteWord() }.expect("")
    }

    @Test fun `la palabra a medias se cierra corregida`() {
        val s = Session().type("manana").glide("voy").expect("mañana voy")
        assertEquals(listOf("<s> mañana"), s.done)
        Session().type("hola").glide("casa").expect("hola casa").type(" ").expect("hola casa ")
        // El dedo que se come la barra: juntar palabras no puede tocar la deslizada.
        Session().type("ro ").glide("o").type(" ").expect("ro o ")
    }

    @Test fun `la autocorreccion no toca una palabra deslizada`() {
        Session().glide("manana").type(" ").expect("manana ").type("<").type(" ").expect("manana ")
        Session().glide("manana").type(".").expect("manana.")
        Session().glide("manana").type("voy ").expect("manana voy ")
        Session().glide("manana").glide("voy").expect("manana voy")
    }

    @Test fun `aprende de lo que se da por bueno`() {
        val s = Session().glide("la").glide("casa", "cosa")
        assertEquals(listOf("la"), s.glided)
        s.type(" ")
        assertEquals(listOf("la", "casa"), s.glided)
        assertEquals(listOf("<s> la", "la casa"), s.done)
        s.glide("es").glide("roja", "coja").logic.pick("coja")
        assertEquals(listOf("la", "casa", "es", "coja"), s.glided)
        assertEquals("es coja", s.done.last())
        assertTrue("leer mal un trazo no es una falta: ${s.fixed}", s.fixed.isEmpty())
        assertTrue(s.kept.isEmpty())
        Session().glide("casa").apply { logic.finish() }.let { assertEquals(listOf("casa"), it.glided) }
        Session().glide("casa").apply { logic.enter() }.let { assertEquals(listOf("casa"), it.glided) }
        Session().glide("casa").apply { logic.abandon() }.let { assertEquals(listOf("casa"), it.glided) }
    }

    @Test fun `de lo que se borra no aprende`() {
        val s = Session().glide("la").glide("cosa").type("<").glide("casa").type(" ")
        s.expect("la casa ")
        assertEquals(listOf("la", "casa"), s.glided)
        assertEquals("borrar y repetir no es escribir dos veces la anterior", listOf("<s> la", "la casa"), s.done)
    }

    @Test fun `en incognito no aprende nada`() {
        val s = Session()
        s.logic.start(FieldTraits(learn = false), 0)
        s.glide("la").glide("casa", "cosa").apply { logic.pick("cosa") }.type("roja ").logic.finish()
        s.expect("la cosa roja ")
        assertTrue(s.glided.isEmpty() && s.done.isEmpty() && s.kept.isEmpty())
        assertTrue(s.model.stats.isEmpty())
    }

    @Test fun `en una direccion tampoco`() {
        val s = Session(text = "yo@").glide("casa").type(" ").expect("yo@casa ")
        assertTrue(s.glided.isEmpty() && s.done.isEmpty())
    }

    @Test fun `los trazos no tocan lo aprendido de los toques`() {
        fun taps(s: Session) = s.apply { logic.finish() }.model.stats.mapValues { it.value.n }
        val tapped = taps(Session().type("hola "))
        val s = Session()
        // Unos toques borrados justo donde luego va el trazo parecen erratas suyas, y no lo son.
        s.type("hola vs<<").glide("casa").glide("ca").type("<").glide("cama")
        assertEquals(tapped, taps(s))
        assertTrue(s.blames.isEmpty())
        assertEquals(5, s.stats.taps)
    }

    @Test fun `sustituye lo seleccionado`() {
        val s = Session(text = "la cosa roja")
        s.field.cursor = 3; s.field.selectionEnd = 7
        s.logic.cursorMoved(3, true)
        s.glide("casa").expect("la casa roja").type("<").expect("la  roja")
    }

    @Test fun `un trazo que no se lee deja todo como estaba`() {
        val s = Session().type("manan")
        val before = s.suggestions
        s.logic.aim()
        s.logic.aimless()
        assertEquals(before.words, s.suggestions.words)
        s.type("a ").expect("mañana ")
    }

    @Test fun `mover el cursor la deja escrita`() {
        val s = Session().glide("hola").glide("casa")
        s.field.cursor = 4
        s.logic.cursorMoved(4, false)
        s.expect("hola casa").type("<").expect("hol casa")
        assertEquals(listOf("hola"), s.glided)
    }

    @Test fun `sin sugerencias ni correcciones tambien se desliza`() {
        val s = Session()
        s.logic.start(FieldTraits(suggest = false, correct = false, glide = true), 0)
        s.glide("hola", "ola").expect("hola").type("<").expect("").glide("hola", "ola").type("y ").glide("que").expect("hola y que")
    }

    // --- Deslizar desde borrar -------------------------------------------------------------------

    private fun Session.sweep(vararg words: Int) = apply { logic.backspace(); words.forEach(logic::sweep); logic.sweepDone() }

    @Test fun `deslizar desde borrar se lleva palabras enteras`() {
        Session().type("uno dos tres").sweep(1).expect("uno dos ").type("y ").expect("uno dos y ")
        Session().type("uno dos tres ").sweep(1, 2).expect("uno ")
        Session().type("uno dos tres").sweep(1, 2, 3, 9).expect("")
        Session().glide("uno").glide("dos").sweep(1).expect("uno ").glide("tres").expect("uno tres")
    }

    @Test fun `si el dedo vuelve no se borra nada`() {
        Session().type("uno dos").sweep(1, 2, 1, 0).expect("uno dos").type(" ").expect("uno dos ")
        Session().type("hola ").sweep(1, 0).expect("hola ")
        Session().glide("uno").glide("dos").sweep(1, 0).expect("uno dos")
        // Al bajar deshizo una corrección, que también vuelve.
        Session().type("manana ").sweep(1, 0).expect("mañana ")
        Session(text = "ve 👨‍👩‍👧").sweep(1, 0).expect("ve 👨‍👩‍👧")
        assertTrue(Session().type("uno dos").sweep(1, 0).blames.isEmpty())
    }

    @Test fun `en un campo que no ensena selecciones se quitan y vuelven`() {
        val field = LocalField()
        val s = Session()
        val logic = InputLogic(Route(field), TypingMemory({ LETTERS }, s.model, s.stats), s) { null }
        logic.start(FieldTraits(), 0)
        logic.insert("uno dos tres")
        logic.backspace()
        for ((words, text) in listOf(1 to "uno dos ", 2 to "uno ", 1 to "uno dos ", 0 to "uno dos tres", 2 to "uno ")) {
            logic.sweep(words)
            assertEquals(text, field.text)
        }
        logic.sweepDone()
        assertEquals("uno ", field.text)
    }
}
