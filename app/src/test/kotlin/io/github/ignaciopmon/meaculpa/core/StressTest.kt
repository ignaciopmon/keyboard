package io.github.ignaciopmon.meaculpa.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** Un campo que solo hace lo que promete Android: lo escrito cae sobre la selección o la palabra en curso. */
private class StrictField(var text: String, var cursor: Int, val recomposes: Boolean) : TextTarget {
    var selectionEnd = -1
    var start = -1
    var end = -1

    private fun put(new: String): Int {
        val from = if (start >= 0) start else cursor
        text = text.replaceRange(from, if (start >= 0) end else maxOf(cursor, selectionEnd), new)
        cursor = from + new.length
        selectionEnd = -1
        return from
    }

    override fun commit(text: String) { put(text); start = -1 }
    override fun compose(text: String) { val from = put(text); start = if (text.isEmpty()) -1 else from; end = cursor }
    override fun finishComposing() { start = -1 }
    override fun recompose(length: Int): Boolean {
        if (!recomposes || cursor < length) return false
        start = cursor - length; end = cursor
        return true
    }
    override fun deleteBefore(length: Int) {
        val to = if (start in 0 until cursor) start else cursor
        val from = maxOf(0, to - length)
        text = text.removeRange(from, to)
        cursor -= to - from
        if (start >= 0) { start -= to - from; end -= to - from }
    }
    override fun textBefore(length: Int) = text.substring(0, cursor).takeLast(length)
    override fun textAfter(length: Int) = text.substring(maxOf(cursor, selectionEnd)).take(length)
    override fun hasSelection() = selectionEnd > cursor
    override fun wantsCapital() = false
    override fun enter(): Boolean { commit("\n"); return true }
    override fun sendBackspace() = Unit
    override fun batch(block: () -> Unit) = block()
}

/** Miles de gestos al azar: lo que se ve, lo que se recuerda y lo que debería haber no se separan nunca. */
class StressTest {
    private val words = ("hola que tal como estas manana tambien rob o ro la casa cosa ala an de d q xq mariag lopez " +
        "com es wifi dont ñu murci gola nucho pexto").split(' ')

    private inner class Rig(val field: StrictField, private val learns: Boolean) : InputListener {
        val model = TouchModel()
        val habits = Habits()
        val memory = TypingMemory({ LETTERS }, model, LearningStats())
        val mix = LanguageMix(listOf(Expectation(dictionary("es"), context("es"), habits)))
        val rejected = HashSet<String>()
        var geometry = Geometry(LETTERS)
        var decoder = newDecoder()
        var shown = Suggestions.NONE
        val logic = InputLogic(field, memory, this) { decoder }

        private fun newDecoder() = Decoder(geometry, mix.sources(), rejected, habits, RUDE, CHAT)
        private fun learning() = assertTrue("aquí no se aprende", learns)
        override fun onSuggestions(suggestions: Suggestions) { shown = suggestions }
        override fun onLearned(blames: List<Blame>) { learning(); if (blames.isNotEmpty()) { geometry = Geometry(LETTERS, model.fit(LETTERS)); decoder = newDecoder() } }
        override fun onWordKept(word: String) = learning()
        override fun onWordDone(word: String, before: Before) { learning(); assertTrue(word.isNotEmpty()); habits.saw(word, before) }
        override fun onCorrectionRejected(word: String, offered: String) { learning(); rejected += word.lowercase(); habits.refused(word, offered); decoder = newDecoder() }
        override fun onCorrectionKept(typed: String, applied: String) { learning(); habits.fixed(typed, applied, false) }
        override fun onFixed(typed: String, meant: String, sure: Boolean) { learning(); habits.fixed(typed, meant, sure) }
    }

    /** Con [exact], sin correcciones, el texto tiene que ser justo el que saldría de una máquina de escribir. */
    private fun play(seed: Long, traits: FieldTraits, exact: Boolean, recomposes: Boolean) {
        val r = Random(seed)
        val start = if (r.nextBoolean()) "" else "hola casa, adios mundo."
        val field = StrictField(start, r.nextInt(start.length + 1), recomposes)
        val rig = Rig(field, traits.learn)
        val logic = rig.logic
        logic.start(traits, field.cursor)
        var text = start
        var at = field.cursor
        var to = -1
        var clock = 0L

        fun put(new: String) { if (exact) { text = text.replaceRange(at, maxOf(at, to), new); at += new.length; to = -1 } }
        fun check(what: String) {
            val where = "semilla $seed, tras $what"
            if (exact) { assertEquals(where, text, field.text); assertEquals(where, at, field.cursor) }
            assertEquals("cursor recordado, $where", field.cursor, rig.memory.absoluteCursor)
            if (field.start >= 0) assertEquals("cursor tras la palabra, $where", field.end, field.cursor)
        }
        fun move(from: Int, until: Int) {
            field.cursor = from; field.selectionEnd = until; field.start = -1
            logic.cursorMoved(from, until > from)
            at = from; to = until
            check("mover a $from-$until")
        }
        fun type(c: Char) {
            clock += if (exact || r.nextInt(4) > 0) 1000 else 200
            val key = LETTERS.keyFor(c)
            if (key == null || Letters.base(c) != c) { logic.type(c.toString(), null, clock); put(c.toString()); return check("«$c»") }
            val x = (key.cx + r.nextGaussian() * 0.25).toFloat().coerceIn(0f, 9.99f)
            val y = (key.cy + r.nextGaussian() * 0.2).toFloat().coerceIn(0f, 3.99f)
            val hit = rig.geometry.hitTest(x, y, rig.shown.odds)
            val char = hit.char?.toString() ?: return
            logic.type(char, Tap(x, y, hit.id), clock); put(char); check("«$char»")
        }
        repeat(50) {
            when (val dice = r.nextInt(100)) {
                in 0..54 -> { words[r.nextInt(words.size)].forEach(::type); if (r.nextInt(5) > 0) type(' ') }
                in 55..62 -> type(".,;?!)@'-(:5"[r.nextInt(12)])
                in 63..76 -> repeat(1 + r.nextInt(6)) {
                    logic.backspace(dice == 63)
                    if (to > at) put("") else if (exact && at > 0) {
                        val n = Graphemes.last(text.substring(0, at))
                        text = text.removeRange(at - n, at); at -= n
                    }
                    check("borrar")
                }
                in 77..79 -> if (!field.hasSelection()) {
                    logic.deleteWord()
                    if (exact) {
                        val from = text.substring(0, at).trimEnd().indexOfLast(Char::isWhitespace) + 1
                        text = text.removeRange(from, at); at = from
                    }
                    check("borrar palabra")
                }
                in 80..86 -> move(r.nextInt(field.text.length + 1), -1)
                in 87..89 -> if (field.text.isNotEmpty()) {
                    val from = r.nextInt(field.text.length)
                    move(from, from + 1 + r.nextInt(field.text.length - from))
                }
                in 90..92 -> listOf("😀", "pegado", " x ")[r.nextInt(3)].let { logic.insert(it); put(it); check("insertar «$it»") }
                in 93..94 -> { logic.enter(); put("\n"); check("intro") }
                in 95..96 -> if (!exact) rig.shown.words.firstOrNull()?.let { logic.pick(it); check("elegir $it") }
                97 -> { logic.finish(); field.finishComposing(); logic.start(traits, field.cursor); check("volver al campo") }
                98 -> if (!exact) { logic.dictate("hola", false); logic.dictate("hola que tal.", true); check("dictar") }
                else -> { logic.type("🎉", null, clock); put("🎉"); check("emoji") }
            }
        }
        if (!traits.learn) assertTrue(rig.model.stats.isEmpty())
        for (s in rig.model.stats.values) assertTrue(listOf(s.n, s.x, s.y, s.xx, s.yy).all { it.isFinite() })
    }

    @Test fun `sin correcciones sale justo lo tecleado`() {
        for (seed in 0L until 40) for (recomposes in listOf(true, false)) for (suggest in listOf(true, false)) {
            play(seed, FieldTraits(suggest = suggest, correct = false, spaceAfterPunctuation = false), exact = true, recomposes)
        }
    }

    @Test fun `corrigiendo no se pierde el sitio`() {
        for (seed in 0L until 60) for (recomposes in listOf(true, false)) play(seed, FieldTraits(), exact = false, recomposes)
    }

    @Test fun `en incognito no se aprende nada`() {
        for (seed in 0L until 20) for (recomposes in listOf(true, false)) play(seed, FieldTraits(learn = false), exact = false, recomposes)
    }
}
