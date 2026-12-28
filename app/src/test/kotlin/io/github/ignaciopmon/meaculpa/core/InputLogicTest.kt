package io.github.ignaciopmon.meaculpa.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputLogicTest {
    private fun Session.miss(meant: Char, dx: Float, dy: Float = 0f) {
        val key = LETTERS.keyFor(meant)!!
        press(key.cx + dx, key.cy + dy)
    }

    @Test fun `escribe y pone tildes`() {
        assertEquals("también mañana será más fácil ", Session().type("tambien manana sera mas facil ").field.text)
        assertEquals("Madrid está en España. ", Session().type("madrid esta en espana. ").field.text.replace("esta en", "está en"))
    }

    @Test fun `no toca lo que esta bien`() {
        val text = "hola que tal estas, yo bien gracias. nos vemos luego en casa "
        assertEquals(text, Session().type(text).field.text)
        assertEquals("jajaja ok wifi2 xq tkm ", Session().type("jajaja ok wifi2 xq tkm ").field.text)
    }

    @Test fun `al reescribir una letra vecina el teclado asume la culpa`() {
        val s = Session()
        s.type("ho")
        s.miss('l', 0.6f)                       // cae en la ñ
        assertEquals("hoñ", s.field.text)
        s.type("<la ").type("q")
        assertEquals("hola q", s.field.text)
        assertEquals(listOf("ñl"), s.blames.map { "${it.typed}${it.meant}" })
        assertTrue("la l debe crecer hacia la derecha", s.model.fit(LETTERS)[LETTERS.keys.indexOf(LETTERS.keyFor('l'))].dx > 0.1f)
    }

    @Test fun `tambien si se corrige despues del espacio`() {
        val s = Session()
        s.type("ho"); s.miss('l', 0.6f); s.type("a")
        s.type("<<la y").also { assertEquals("hola y", s.field.text) }
        assertEquals(1, s.blames.size)
    }

    @Test fun `tambien si se vuelve atras con el cursor`() {
        val s = Session()
        s.type("la ca"); s.miss('s', 0.6f); s.type("a roja ")
        val at = s.field.text.indexOf("ca") + 3
        if (s.field.text.startsWith("la cada")) {
            s.field.cursor = at
            s.logic.cursorMoved(at, false)
            s.type("<s")
            assertEquals("la casa roja ", s.field.text)
            s.field.cursor = s.field.text.length
            s.logic.cursorMoved(s.field.cursor, false)
            assertEquals(listOf("ds"), s.blames.map { "${it.typed}${it.meant}" })
        }
    }

    @Test fun `la autocorreccion tambien ensena`() {
        val s = Session()
        s.miss('h', -0.55f); s.type("ola a")
        assertEquals("hola a", s.field.text)
        assertEquals(listOf("gh"), s.blames.map { "${it.typed}${it.meant}" })
    }

    @Test fun `cambiar de idea no es culpa del teclado`() {
        val s = Session()
        s.type("casa<<da y")
        assertEquals("cada y", s.field.text)
        assertTrue(s.blames.isEmpty())
        s.type(" vurro<<<<<burro y")
        assertTrue(s.blames.isEmpty())
    }

    @Test fun `una palabra que existe solo se corrige si el toque fue dudoso`() {
        assertEquals("gola a", Session().type("gola a").field.text)
        val s = Session()
        s.miss('h', -0.55f)
        assertEquals("hola a", s.type("ola a").field.text)
    }

    @Test fun `borrar justo despues deshace la autocorreccion`() {
        val s = Session()
        s.miss('m', -0.55f); s.type("ucho ")
        assertEquals("mucho ", s.field.text)
        s.type("<")
        assertEquals("nucho", s.field.text)
        s.type(" a")
        assertEquals("nucho a", s.field.text)
        assertTrue(s.blames.isEmpty())
        assertTrue("nucho" in s.kept)
    }

    @Test fun `lo que se deshace una vez no se vuelve a corregir`() {
        val s = Session()
        assertEquals("público ", s.type("publico ").field.text)
        assertEquals("publico el video y publico ", s.type("< el video y publico ").field.text)
    }

    @Test fun `respeta el lenguaje de los mensajes`() {
        for (text in listOf(
            "mandame la ubi" to "mándame la ubi", "holaaa que tal" to "holaaa que tal", "uff que frio" to "uff que frio",
            "nos vemos en zoom" to "nos vemos en zoom", "ponme un cafe" to "ponme un café", "tqm bb xq si" to "tqm bb xq si",
            "llego en 5 min" to "llego en 5 min", "pasame el link" to "pásame el link", "ok vale jajajaja" to "ok vale jajajaja",
        )) assertEquals(text.second + " ", Session().type(text.first + " ").field.text)
    }

    @Test fun `sugerencias y espacio automatico`() {
        val s = Session()
        s.type("murciel")
        assertTrue(s.suggestions.words.toString(), "murciélago" in s.suggestions.words)
        s.logic.pick("murciélago")
        assertEquals("murciélago ", s.field.text)
        s.type(",")
        assertEquals("murciélago, ", s.field.text)
        s.type("si ")
        assertEquals("murciélago, si ", s.field.text)
    }

    @Test fun `doble espacio pone punto`() {
        val s = Session()
        s.type("hola")
        s.logic.type(" ", null, 10_000)
        s.logic.type(" ", null, 10_200)
        assertEquals("hola. ", s.field.text)
    }

    @Test fun `en mitad de una palabra no adivina`() {
        val s = Session(text = "cosa")
        s.field.cursor = 2
        s.logic.cursorMoved(2, false)
        s.type("rr")
        assertEquals("corrsa", s.field.text)
        assertEquals(-1, s.field.composeStart)
    }

    @Test fun `retoma la palabra al borrar el espacio`() {
        val s = Session()
        s.type("cas <")
        assertEquals("cas", s.field.text)
        assertEquals(0, s.field.composeStart)
        s.type("a ")
        assertEquals("casa ", s.field.text)
    }

    @Test fun `seleccion y emojis`() {
        val s = Session(text = "hola")
        s.field.cursor = 0; s.field.selectionEnd = 4
        s.type("a")
        assertEquals("a", s.field.text)
        for (emoji in listOf("😀", "👨‍👩‍👧", "🇪🇸", "👍🏽", "❤️", "é", "1️⃣")) {
            assertEquals(emoji, emoji.length, InputLogic.lastGrapheme("a$emoji"))
        }
        assertEquals("🇫🇷".length, InputLogic.lastGrapheme("🇪🇸🇫🇷"))
    }

    @Test fun `en incognito no aprende nada`() {
        val s = Session()
        s.logic.start(FieldTraits(learn = false), 0)
        s.type("ho"); s.miss('l', 0.6f); s.type("<la y todo lo demas ")
        s.logic.finish()
        assertTrue(s.model.stats.isEmpty())
        assertEquals(0, s.stats.taps)
        assertFalse(s.kept.isNotEmpty())
    }
}
