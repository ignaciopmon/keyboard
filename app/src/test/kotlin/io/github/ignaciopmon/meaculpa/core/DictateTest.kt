package io.github.ignaciopmon.meaculpa.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** Lo dictado, sobre un campo con las mismas reglas de mayúsculas que los de Android. */
class DictateTest : InputListener {
    private var field = LocalField()
    private lateinit var logic: InputLogic
    private var typed = ""

    override fun onSuggestions(suggestions: Suggestions) { typed = suggestions.typed }
    override fun onLearned(blames: List<Blame>) = Unit
    override fun onWordKept(word: String) = Unit
    override fun onWordDone(word: String, before: Before) = Unit
    override fun onCorrectionRejected(word: String, offered: String) = Unit

    private fun on(text: String = "", cursor: Int = text.length, traits: FieldTraits = FieldTraits()) {
        field = LocalField().apply { set(text, cursor) }
        logic = InputLogic(field, TypingMemory({ LETTERS }, TouchModel(), LearningStats()), this) { null }
        logic.start(traits, cursor)
    }

    private fun say(vararg partials: String) {
        partials.dropLast(1).forEach { logic.dictate(it, false) }
        logic.dictate(partials.last(), true)
    }

    private fun type(text: String) = text.forEach { if (it == '<') logic.backspace() else logic.type(it.toString(), null, 10_000) }

    @Test fun `cada parcial sustituye al anterior`() {
        on()
        logic.dictate("hola", false)
        assertEquals("Hola", field.text)
        logic.dictate("hola que", false)
        assertEquals("Hola que", field.text)
        logic.dictate("ola", false)
        assertEquals("Ola", field.text)
        logic.dictate("hola qué tal", true)
        assertEquals("Hola qué tal ", field.text)
    }

    @Test fun `las frases seguidas se separan solas`() {
        on()
        say("hola", "hola.")
        say("qué", "qué tal")
        say("y tú")
        assertEquals("Hola. Qué tal y tú ", field.text)
    }

    @Test fun `se separa de lo que hay delante y detras`() {
        on("te espero")
        say("en casa")
        assertEquals("te espero en casa ", field.text)
        on("te espero en casa", 9)
        say("mañana")
        assertEquals("te espero mañana en casa", field.text)
        on("(")
        say("a las cinco")
        assertEquals("(a las cinco ", field.text)
        on("Dijo «")
        say("vale")
        assertEquals("Dijo «vale ", field.text)
        on("uno\n")
        say("dos")
        assertEquals("uno\ndos ", field.text)
    }

    @Test fun `mayuscula solo al empezar frase`() {
        on("Hola.")
        say("nos vemos")
        assertEquals("Hola. Nos vemos ", field.text)
        on("Hola,")
        say("nos vemos")
        assertEquals("Hola, nos vemos ", field.text)
        on()
        say("¿qué tal?")
        assertEquals("¿Qué tal? ", field.text)
        on()
        say("¿")
        assertEquals("¿ ", field.text)
    }

    @Test fun `se puede seguir tecleando detras`() {
        on()
        say("hola")
        type(",que")
        assertEquals("Hola, que", field.text)
        on()
        say("hola")
        type(" que")
        assertEquals("Hola que", field.text)
        on()
        say("hola")
        type("<<")
        assertEquals("Hol", field.text)
    }

    @Test fun `la palabra a medias se da por escrita`() {
        on()
        type("voy")
        logic.dictate("a casa", false)
        assertEquals("voy a casa", field.text)
        logic.dictate("a casa ya", true)
        assertEquals("voy a casa ya ", field.text)
    }

    @Test fun `lo vacio no cambia nada`() {
        on("hola")
        logic.dictate("  ", true)
        logic.dictate("", false)
        assertEquals("hola", field.text)
        on()
        type("voy")
        logic.dictate("", false)
        assertEquals("", typed)
        assertEquals("voy", field.text)
        say("ya")
        assertEquals("voy ya ", field.text)
    }

    @Test fun `si el cursor se mueve a mitad de frase lo oido se queda y lo siguiente va aparte`() {
        on("uno tres")
        logic.dictate("cuatro", false)
        assertEquals("uno tres cuatro", field.text)
        field.moveCursor(-12)
        logic.cursorMoved(field.cursor, false)
        logic.dictate("dos", true)
        assertEquals("uno dos tres cuatro", field.text)
    }

    @Test fun `en una direccion no deja espacio detras`() {
        on(traits = FieldTraits(suggest = false, correct = false, spaceAfterPunctuation = false))
        say("elpais.com")
        assertEquals("Elpais.com", field.text)
    }
}
