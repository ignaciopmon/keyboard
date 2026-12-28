package io.github.ignaciopmon.meaculpa.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** Un campo que solo hace lo que promete Android: lo escrito cae sobre la selección o la palabra en curso. */
private class StrictField(var text: String, var cursor: Int, val recomposes: Boolean, val selects: Boolean = true) : TextTarget {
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
    override fun select(length: Int): Boolean {
        if (!selects) return false
        val to = maxOf(cursor, selectionEnd)
        cursor = to - length; selectionEnd = if (length > 0) to else -1; start = -1
        return true
    }
    override fun wantsCapital() = false
    override fun enter(): Boolean { commit("\n"); return true }
    override fun sendBackspace() = Unit
    override fun batch(block: () -> Unit) = block()
}

/** Miles de gestos al azar: lo que se ve, lo que se recuerda y lo que debería haber no se separan nunca. */
class StressTest {
    private val words = ("hola que tal como estas manana tambien rob o ro la casa cosa ala an de d q xq mariag lopez " +
        "com es wifi dont ñu murci gola nucho pexto que haces donde vives el mi tu se esta").split(' ')

    private inner class Rig(val field: StrictField, private val learns: Boolean) : InputListener {
        val model = TouchModel()
        val habits = Habits()
        val memory = TypingMemory({ LETTERS }, model, LearningStats())
        val mix = LanguageMix(listOf(Expectation(dictionary("es"), context("es"), habits)))
        val rejected = HashSet<String>()
        /** Lo contado y no descontado: solo se puede descontar lo que se contó. */
        val counted = HashMap<Pair<String, Before>, Int>()
        var geometry = Geometry(LETTERS)
        var decoder = newDecoder()
        var shown = Suggestions.NONE
        val logic = InputLogic(field, memory, this) { decoder }
        val glided = ArrayList<String>()

        private fun newDecoder() = Decoder(geometry, mix.sources(), rejected, habits, RUDE, CHAT)
        private fun learning() = assertTrue("aquí no se aprende", learns)
        override fun onSuggestions(suggestions: Suggestions) { shown = suggestions }
        override fun onLearned(blames: List<Blame>) { learning(); if (blames.isNotEmpty()) { geometry = Geometry(LETTERS, model.fit(LETTERS)); decoder = newDecoder() } }
        override fun onWordKept(word: String) = learning()
        override fun onWordDone(word: String, before: Before) { learning(); assertTrue(word.isNotEmpty()); habits.saw(word, before); counted.merge(word.lowercase() to before, 1, Int::plus) }
        override fun onWordUndone(word: String, before: Before) {
            learning(); habits.unsaw(word, before)
            assertTrue("«$word» detrás de $before no se había contado", (counted.merge(word.lowercase() to before, -1, Int::plus) ?: 0) >= 0)
        }
        override fun onCorrectionRejected(word: String, offered: String) { learning(); rejected += word.lowercase(); habits.refused(word, offered); decoder = newDecoder() }
        override fun onCorrectionKept(typed: String, applied: String) { learning(); habits.fixed(typed, applied, false) }
        override fun onGlided(word: String, trail: Trail) { learning(); glided += word }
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
            if (!exact && r.nextInt(3) == 0) {
                if (r.nextInt(5) == 0) {
                    val old = field.text
                    val selected = field.hasSelection()
                    logic.backspace()
                    val back = r.nextInt(3) == 0
                    repeat(1 + r.nextInt(3)) { logic.sweep(r.nextInt(3)) }
                    if (back) logic.sweep(0)
                    logic.sweepDone()
                    if (back && !selected) assertEquals("semilla $seed", old, field.text)
                    return@repeat check("deslizar desde borrar")
                }
                val word = words[r.nextInt(words.size)]
                val doubles = Regex("  ").findAll(field.text).count()
                logic.aim(); logic.glide(listOf(word, "hola"), Trail(), false, false, clock)
                check("trazo $word")
                assertTrue("semilla $seed «${field.text}»", field.text.substring(0, field.cursor).endsWith(word))
                assertTrue("semilla $seed «${field.text}»", Regex("  ").findAll(field.text).count() <= doubles)
                if (r.nextInt(3) == 0) { rig.shown.words.firstOrNull()?.let { logic.pick(it); check("elegir $it") } }
                return@repeat
            }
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

    /** Deslizando entre toques: el texto, con sus espacios, es el que saldría de escribirlo a mano. */
    private fun slide(seed: Long, traits: FieldTraits, recomposes: Boolean, selects: Boolean) {
        val r = Random(seed)
        val start = listOf("", "hola casa, adios mundo.", "uno dos\ntres cuatro")[r.nextInt(3)]
        val field = StrictField(start, r.nextInt(start.length + 1), recomposes, selects)
        val rig = Rig(field, traits.learn)
        val logic = rig.logic
        logic.start(traits, field.cursor)
        var text = start
        var at = field.cursor
        var to = -1
        var clock = 0L
        /** La palabra deslizada que aún se puede cambiar o quitar, y si trajo un espacio. */
        var word: Pair<String, Boolean>? = null
        /** El espacio que puso solo al elegir de la tira. */
        var auto = false
        val learned = ArrayList<String>()
        val log = ArrayList<String>()

        fun put(new: String) { text = text.replaceRange(at, maxOf(at, to), new); at += new.length; to = -1 }
        // De lo que va pegado a una arroba no se aprende.
        fun known() = text[maxOf(0, at - word!!.first.length - 1)] != '@'
        fun keep() { if (word != null && known()) learned += word!!.first; word = null }
        fun check(what: String) {
            log += what
            val where = "semilla $seed, ${log.takeLast(6)}"
            assertEquals(where, text, field.text)
            assertEquals(where, at, field.cursor)
            assertEquals(where, to, field.selectionEnd)
            assertEquals("cursor recordado, $where", field.cursor, rig.memory.absoluteCursor)
            assertEquals(where, if (traits.learn) learned else emptyList<String>(), rig.glided)
            word?.let { assertEquals("en curso, $where", it.first, field.text.substring(field.start, field.end)) }
        }
        fun quotes() = text.substring(0, at).takeLast(64).count { it == '"' } % 2
        fun type(c: Char) {
            clock += 1000
            if (word != null && (c.isLetterOrDigit() || c in "([¿" || c == '"' && quotes() == 0)) { keep(); put(" ") }
            keep()
            logic.type(c.toString(), LETTERS.keyFor(c)?.let { Tap(it.cx, it.cy, it.id) }, clock)
            when {
                to >= 0 || !auto || c !in " .,;:!?)" -> { put(c.toString()); auto = false }
                c == ' ' -> auto = false
                else -> { text = text.removeRange(at - 1, at); at--; put("$c ") }
            }
            check("«$c»")
        }
        fun erase() {
            val w = word
            word = null
            auto = false
            when {
                w != null -> { val n = w.first.length + if (w.second) 1 else 0; text = text.removeRange(at - n, at); at -= n }
                to > at -> put("")
                at > 0 -> { val n = Graphemes.last(text.substring(0, at)); text = text.removeRange(at - n, at); at -= n }
            }
        }
        repeat(60) {
            when (r.nextInt(100)) {
                in 0..24 -> { words[r.nextInt(words.size)].forEach(::type); if (r.nextInt(3) > 0) type(' ') }
                in 25..54 -> {
                    clock += 1000
                    logic.aim()
                    if (r.nextInt(8) == 0) { logic.aimless(); check("trazo que no se lee"); return@repeat }
                    val read = List(1 + r.nextInt(3)) { listOf("hola", "que", "mañana", "Madrid", "o", "tu")[r.nextInt(6)] }
                    logic.glide(read, Trail(), capital = false, lock = false, clock)
                    if (to < 0) keep() else word = null
                    put("")
                    val before = text.substring(0, at)
                    val space = before.isNotEmpty() && before.last().let { !it.isWhitespace() && if (it == '"') quotes() == 0 else it !in "([¿@-" }
                    if (space) put(" ")
                    put(read[0])
                    word = read[0] to space
                    auto = false
                    check("trazo $read")
                    if (r.nextInt(4) == 0) {
                        val other = rig.shown.words.firstOrNull() ?: read[0]
                        if (known()) learned += other
                        logic.pick(other)
                        text = text.replaceRange(at - read[0].length, at, other); at += other.length - read[0].length
                        word = null
                        auto = at == text.length || text[at] == '\n'
                        if (auto) put(" ")
                        check("elegir $other")
                    }
                }
                in 55..64 -> type(".,;?!)@-(:\""[r.nextInt(11)])
                in 65..72 -> repeat(1 + r.nextInt(3)) { logic.backspace(); erase(); check("borrar") }
                in 73..80 -> {
                    val whole = to < 0
                    val old = text to at
                    logic.backspace()
                    erase()
                    if (whole) { text = old.first; at = old.second }
                    val (all, end) = text to at
                    repeat(1 + r.nextInt(4)) {
                        val n = r.nextInt(4)
                        logic.sweep(n)
                        val rest = (1..n).fold(all.substring(0, end)) { t, _ -> t.trimEnd().dropLastWhile { !it.isWhitespace() } }.length
                        text = all.removeRange(rest, end); at = rest
                    }
                    logic.sweepDone()
                    check("deslizar desde borrar")
                }
                in 81..88 -> {
                    word = null
                    auto = false
                    val from = r.nextInt(text.length + 1)
                    val until = if (r.nextInt(3) == 0 && from < text.length) from + 1 + r.nextInt(text.length - from) else -1
                    field.cursor = from; field.selectionEnd = until; field.start = -1
                    logic.cursorMoved(from, until > from)
                    at = from; to = until
                    check("mover a $from-$until")
                }
                in 89..92 -> listOf("😀", "pegado")[r.nextInt(2)].let { if (word != null) { keep(); put(" ") }; auto = false; logic.insert(it); put(it); check("insertar «$it»") }
                in 93..95 -> { logic.enter(); keep(); auto = false; put("\n"); check("intro") }
                in 96..97 -> { logic.finish(); keep(); auto = false; field.finishComposing(); logic.start(traits, field.cursor); check("volver al campo") }
                else -> { logic.abandon(); keep(); auto = false; logic.start(traits, field.cursor); check("el campo se reinicia") }
            }
        }
        if (!traits.learn) assertTrue(rig.model.stats.isEmpty())
    }

    @Test fun `deslizando sale justo lo que se ha hecho`() {
        for (seed in 0L until 3) for (way in 0 until 8) {
            slide(seed, FieldTraits(suggest = way and 1 == 0, correct = false, learn = seed % 3 > 0, spaceAfterPunctuation = false), way and 2 == 0, way and 4 == 0)
        }
    }

    private val accentless = ("que como si el tu mi esta se cuando donde te de mas solo estas haces vives quieres viene vino paso llego casa yo no lo " +
        "y a aqui hola tal dia manana tambien hermano sabes tienes llamas eres soy he publico termino creo dijo quien cual cuanto por para es voy").split(' ')

    /**
     * Palabras enteras y sin erratas, escritas sin tildes: lo único que puede cambiar el teclado es alguna tilde.
     * Ni letras, ni espacios, ni el sitio del cursor, que al volver a las de delante se borra y se escribe de nuevo.
     */
    private fun accents(seed: Long, langs: List<String>, learns: Boolean) {
        val r = Random(seed)
        val s = Session(langs)
        val traits = FieldTraits(learn = learns, spaceAfterPunctuation = false)
        s.logic.start(traits, 0)
        val field = s.field
        var text = ""
        var at = 0
        fun composing() = if (field.composeStart >= 0) field.text.substring(field.composeStart, field.composeEnd) else ""
        fun put(new: String) { text = text.replaceRange(at, at, new); at += new.length }
        fun check(what: String) {
            val where = "semilla $seed, tras $what"
            assertEquals(where, Letters.bare(text).lowercase(), Letters.bare(field.text).lowercase())
            assertEquals(where, at, field.cursor)
            assertEquals("cursor recordado, $where", at, s.memory.absoluteCursor)
        }
        fun back() {
            s.logic.backspace()
            if (at > 0) { val n = Graphemes.last(text.substring(0, at)); text = text.removeRange(at - n, at); at -= n }
            check("borrar")
        }
        fun word() { for (c in accentless[r.nextInt(accentless.size)]) { s.type("$c"); put("$c"); check("«$c»") } }
        repeat(60) {
            when (r.nextInt(20)) {
                in 0..12 -> {
                    if (composing().isEmpty()) word()
                    // A medio borrar ya no es una palabra, y cerrarla sería pedir que la corrija.
                    if (Letters.fold(composing()) !in accentless) return@repeat back()
                    val sign = if (r.nextInt(3) > 0) " " else listOf(".", ",", "?", "!", ")", "…", "¿", "«", "-", "'", "@", "/", "3", "😀", "👨‍👩‍👧", "\n")[r.nextInt(16)]
                    s.clock += 1000
                    when (sign) { "\n" -> s.logic.enter(); " " -> s.type(sign); else -> s.logic.type(sign, null, s.clock) }
                    put(sign); check("«$sign»")
                }
                in 13..15 -> repeat(1 + r.nextInt(7)) { back() }
                in 16..17 -> {
                    // Nunca en medio de un emoji: de ahí no se sale borrando uno entero.
                    val free = (0..text.length).filter { i -> i == 0 || i == text.length || listOf(text[i - 1], text[i]).none { it.isSurrogate() || it == '\u200d' } }
                    at = free[r.nextInt(free.size)]
                    field.cursor = at; field.composeStart = -1
                    s.logic.cursorMoved(at, false); check("mover a $at")
                }
                18 -> {
                    val offered = (s.suggestions.words + s.suggestions.typed).filter { it.isNotEmpty() && Letters.bare(it).equals(Letters.bare(composing()), true) }
                    if (offered.isEmpty()) return@repeat
                    val pick = offered[r.nextInt(offered.size)]
                    val size = field.text.length - composing().length + pick.length
                    s.logic.pick(pick)
                    // El espacio lo pone según lo que haya detrás; lo que venga ahora es otra palabra, que no se lo come.
                    if (field.text.length > size) put(" ")
                    check("elegir $pick"); if (field.text.length > size) word()
                }
                else -> { s.logic.finish(); s.logic.start(traits, at); check("volver al campo") }
            }
        }
    }

    @Test fun `poniendo tildes no cambia ni una letra`() {
        for (seed in 0L until 80) accents(seed, if (seed % 4 == 3L) listOf("es", "en") else listOf("es"), learns = seed % 5 != 0L)
    }
}
