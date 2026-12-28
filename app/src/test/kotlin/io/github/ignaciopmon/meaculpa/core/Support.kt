package io.github.ignaciopmon.meaculpa.core

import java.io.File

val dictionaries = HashMap<String, Dictionary>()

fun dictionary(lang: String): Dictionary = dictionaries.getOrPut(lang) {
    File("src/main/assets/dict/$lang.txt").bufferedReader().use(Dictionary::read)
}

private val contexts = HashMap<String, ContextModel>()

fun context(lang: String): ContextModel = contexts.getOrPut(lang) {
    File("src/main/assets/context/$lang.bin").inputStream().use(ContextModel::read)
}

private fun list(name: String) = File("src/main/assets/dict/$name.txt").readText().split(Regex("\\s+")).toSet()
val RUDE = list("rude")
val CHAT = list("chat")

val LETTERS = Layouts.of(Page.LETTERS, false)

/** Toque sobre el centro de la tecla de [c], desplazado. */
fun tapOn(c: Char, dx: Float = 0f, dy: Float = 0f, geometry: Geometry = Geometry(LETTERS)): Pair<Char, Tap> {
    val key = LETTERS.keyFor(c)!!
    val x = key.cx + dx
    val y = key.cy + dy
    val hit = geometry.hitTest(x, y)
    return (hit.char ?: '#') to Tap(x, y, hit.id)
}

/** Campo de texto de mentira con las mismas reglas que un InputConnection. */
class FakeField(var text: String = "", var cursor: Int = text.length) : TextTarget {
    var composeStart = -1
    var composeEnd = -1
    var actions = 0
    /** Las veces que se ha mantenido pulsada Intro. */
    var holds = 0
    var onAction = {}
    var multiline = true
    var selectionEnd = -1

    private fun replaceComposing(new: String) {
        if (selectionEnd > cursor) { text = text.removeRange(cursor, selectionEnd); selectionEnd = -1 }
        val start = if (composeStart >= 0) composeStart else cursor
        val end = if (composeStart >= 0) composeEnd else cursor
        text = text.replaceRange(start, end, new)
        cursor = start + new.length
    }

    override fun commit(text: String) { replaceComposing(text); composeStart = -1 }
    override fun compose(text: String) {
        val start = if (composeStart >= 0) composeStart else cursor
        replaceComposing(text)
        composeStart = start; composeEnd = start + text.length
    }
    override fun finishComposing() { composeStart = -1 }
    override fun recompose(length: Int): Boolean { composeStart = cursor - length; composeEnd = cursor; return true }
    override fun deleteBefore(length: Int) { text = text.removeRange(cursor - length, cursor); cursor -= length }
    override fun textBefore(length: Int) = text.substring(0, cursor).takeLast(length)
    override fun textAfter(length: Int) = text.substring(maxOf(cursor, selectionEnd)).take(length)
    override fun hasSelection() = selectionEnd > cursor
    /** Pide mayúscula al empezar una frase; con [shouting], en todas las letras. */
    var sentences = false
    var shouting = false
    override fun wantsCapital() = shouting || sentences && textBefore(64).let { t -> t.isBlank() || t.last().isWhitespace() && t.trimEnd().last() in ".!?" }
    override fun select(length: Int): Boolean {
        val end = maxOf(cursor, selectionEnd)
        cursor = end - length
        selectionEnd = if (length > 0) end else -1
        return true
    }
    override fun enter(): Boolean { if (multiline) commit("\n") else { actions++; onAction() }; return multiline }
    override fun holdEnter(): Boolean { holds++; return false }
    override fun sendBackspace() = Unit
    override fun batch(block: () -> Unit) = block()
}

class Session(langs: List<String> = listOf("es"), text: String = "") : InputListener {
    val field = FakeField(text)
    val model = TouchModel()
    val stats = LearningStats()
    var geometry = Geometry(LETTERS)
    val blames = ArrayList<Blame>()
    val kept = ArrayList<String>()
    /** De esas, las que seguro que no son erratas. */
    val sure = ArrayList<String>()
    /** Y las que resultaron ser un trozo de otra. */
    val outgrown = ArrayList<String>()
    val cased = ArrayList<String>()
    val rejected = HashSet<String>()
    var suggestions = Suggestions.NONE
    val habits = Habits()
    val fixed = ArrayList<String>()
    val glided = ArrayList<String>()
    val done = ArrayList<String>()
    val mix = LanguageMix(langs.map { Expectation(dictionary(it), context(it), habits) })
    val memory = TypingMemory({ LETTERS }, model, stats)
    val logic = InputLogic(field, memory, this) { decoder }
    private var decoder = newDecoder()
    /** Si lo que se va escribiendo ayuda a leer cada toque. */
    var aim = true
    var clock = 0L

    private fun newDecoder() = Decoder(geometry, mix.sources(), rejected, habits, RUDE, CHAT)

    init { logic.start(FieldTraits(), field.cursor) }

    override fun onSuggestions(suggestions: Suggestions) { this.suggestions = suggestions }
    override fun onLearned(blames: List<Blame>) {
        this.blames += blames
        geometry = Geometry(LETTERS, model.fit(LETTERS))
        decoder = newDecoder()
    }
    override fun onWordKept(word: String) { kept += word }
    override fun onWordKept(word: String, sure: Boolean) { kept += word; if (sure) this.sure += word }
    override fun onWordOutgrown(word: String) { outgrown += word }
    override fun onCased(word: String, sure: Boolean) { cased += if (sure) "$word!" else word }
    override fun onGlided(word: String, trail: Trail) { glided += word }
    override fun onWordDone(word: String, before: Before) {
        done += "${before.first} $word"
        if (mix.saw(word)) decoder = newDecoder()
        if (mix.sources().any { it.frequency(word) >= 0 }) habits.saw(word, before)
    }
    override fun onWordUndone(word: String, before: Before) {
        done.removeAt(done.lastIndexOf("${before.first} $word"))
        if (mix.sources().any { it.frequency(word) >= 0 }) habits.unsaw(word, before)
    }
    override fun onCorrectionRejected(word: String, offered: String) {
        rejected += word.lowercase()
        habits.refused(word, offered)
        decoder = newDecoder()
    }
    override fun onCorrectionKept(typed: String, applied: String) { habits.kept++; habits.fixed(typed, applied, false); fixed += "$typed→$applied" }
    override fun onFixed(typed: String, meant: String, sure: Boolean) { habits.fixed(typed, meant, sure); fixed += "$typed${if (sure) "⇒" else "→"}$meant" }

    fun press(x: Float, y: Float) {
        clock += 1000
        val key = geometry.hitTest(x, y, suggestions.odds.takeIf { aim })
        when (key.kind) {
            KeyKind.CHAR, KeyKind.SPACE -> logic.type(key.char.toString(), Tap(x, y, key.id), clock)
            KeyKind.BACKSPACE -> logic.backspace()
            else -> Unit
        }
    }

    /** Teclea pulsando los centros; «<» borra. */
    fun type(text: String): Session {
        for (c in text) when (c) {
            '<' -> logic.backspace()
            else -> {
                val key = LETTERS.keyFor(c)
                if (key == null || Letters.base(c) != c) { clock += 1000; logic.type(c.toString(), null, clock) }
                else press(key.cx, key.cy)
            }
        }
        return this
    }
}
