package io.github.ignaciopmon.meaculpa.core

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Teclea diálogos como si cada uno fuera de una persona y cuenta cuánto ayuda lo que se va aprendiendo de ella.
 * Los textos no van en el repositorio; se lanza a mano: -Dtextos=archivo [-Dlang=es] [-Dlines=900], con un
 * mensaje por línea y "\f" entre persona y persona.
 */
class LearnBench {
    private val lang = System.getProperty("lang", "es")
    private val lines = Integer.getInteger("lines", 900)
    /** Sin tildes: "telefono" no es una palabra de nadie, es "teléfono" sin la suya. */
    private val common by lazy { File("src/main/assets/dict/$lang.txt").readLines().mapTo(HashSet()) { Letters.bare(it.substringBefore('\t').lowercase()) } }

    /** Un campo que se vacía al enviar y un teclado que aprende igual que el de verdad (ver `Brain`). */
    private inner class Phone : InputListener {
        val field = FakeField().apply { sentences = true; multiline = false }
        val dictionary = dictionary(lang)
        val habits = Habits()
        val own = OwnWords()
        val refused = HashSet<String>()
        val spoken = Expectation(dictionary, context(lang), habits)
        var suggestions = Suggestions.NONE
        var decoder = newDecoder()
        val logic = InputLogic(field, TypingMemory({ LETTERS }, TouchModel(), LearningStats()), this) { decoder }

        init { logic.start(FieldTraits(), 0) }

        fun newDecoder() = Decoder(
            Geometry(LETTERS), listOf(Source(dictionary, view = spoken)) + listOfNotNull(own.dictionary()?.let { Source(it, personal = true, view = Expectation(it, null, habits)) }),
            refused, habits, RUDE, CHAT,
        )
        fun knows(word: String) = word.startsWith("<") || dictionary.frequency(word) >= 0 || own.has(word)

        override fun onSuggestions(suggestions: Suggestions) { this.suggestions = suggestions }
        override fun onLearned(blames: List<Blame>) = Unit
        override fun onWordKept(word: String) = onWordKept(word, false)
        override fun onWordKept(word: String, sure: Boolean) {
            if (dictionary.frequency(word) < 0 && own.keep(word, sure, 0, listOf(dictionary))) decoder = newDecoder()
        }
        override fun onCased(word: String, sure: Boolean) {
            if (!knows(word)) return
            habits.cased(word, dictionary.spelling(word).takeIf { dictionary.frequency(word) >= 0 }, sure)
            if (habits.form(word.lowercase())?.let(own::spell) == true) decoder = newDecoder()
        }
        private fun known(before: Before) = Before(before.first.takeIf(::knows) ?: "<?>", before.second?.takeIf(::knows))
        override fun onWordDone(word: String, before: Before) { if (knows(word)) habits.saw(word, known(before)) }
        override fun onWordUndone(word: String, before: Before) { if (knows(word)) habits.unsaw(word, known(before)) }
        override fun onWordOutgrown(word: String) {
            if (own.times(word) !in 1..2 || (habits.words[word.lowercase()] ?: 0f) > 2) return
            habits.unlearn(setOf(word.lowercase()))
            if (own.forget(word)) decoder = newDecoder()
        }
        override fun onCorrectionRejected(word: String, offered: String) {
            habits.refused(word, offered); refused += word.lowercase(); decoder = newDecoder()
        }
        override fun onCorrectionKept(typed: String, applied: String) { habits.kept++; habits.fixed(typed, applied, false) }
        override fun onFixed(typed: String, meant: String, sure: Boolean) = habits.fixed(typed, meant, sure)

        fun type(c: Char) {
            val key = LETTERS.keyFor(c.lowercaseChar())?.takeIf { Letters.base(c.lowercaseChar()) == c.lowercaseChar() }
            logic.type((if (field.wantsCapital()) c.uppercaseChar() else c).toString(), key?.let { Tap(it.cx, it.cy, it.id) }, 0)
        }

        fun send() {
            logic.enter()
            field.text = ""; field.cursor = 0; field.composeStart = -1
            logic.cursorMoved(0, false)
        }
    }

    private class Tally { var hits = 0; var all = 0; fun saw(hit: Boolean) { all++; if (hit) hits++ }; override fun toString() = "%.1f %%".format(100.0 * hits / maxOf(all, 1)) }

    @Test fun aprendiendo() {
        val file = System.getProperty("textos")
        assumeTrue(file != null)
        val people = File(file!!).readText().split("\u000c\n").map { it.trim().lines() }
        val next = List(4) { Tally() }; val saved = List(4) { Tally() }; val broken = List(4) { Tally() }; val offered = List(4) { Tally() }
        for (person in people) {
            val phone = Phone()
            val said = person.take(lines)
            said.forEachIndexed { n, line ->
                val quarter = 4 * n / said.size
                for ((i, word) in line.split(' ').withIndex()) {
                    val plain = word.trim { !it.isLetter() }
                    val mine = plain.length > 1 && Letters.bare(plain.lowercase()) !in common
                    var seen = if (phone.suggestions.words.any { it.equals(plain, true) }) 0 else -1
                    if (i > 0) next[quarter].saw(seen == 0)
                    val start = phone.field.text.length
                    word.forEachIndexed { k, c -> phone.type(c); if (seen < 0 && phone.suggestions.words.any { it.equals(plain, true) }) seen = k + 1 }
                    for (k in 0..word.length) saved[quarter].saw(seen in 0 until k)
                    if (mine) offered[quarter].saw(seen in 0 until plain.length)
                    if (i == line.count { it == ' ' }) break
                    phone.type(' ')
                    if (mine) broken[quarter].saw(!phone.field.text.drop(start).trim().equals(word, true))
                }
                phone.send()
            }
        }
        println("$lang: ${people.size} personas, por cuartos, según van escribiendo")
        println("la siguiente, entre las 3 de la barra | $next")
        println("pulsaciones ahorradas | $saved")
        println("las suyas, propuestas antes de acabarlas | $offered")
        println("las suyas, estropeadas | $broken")
    }
}
