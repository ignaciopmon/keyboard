package io.github.ignaciopmon.meaculpa.ime

import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.Selection
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import io.github.ignaciopmon.meaculpa.core.Before
import io.github.ignaciopmon.meaculpa.core.Blame
import io.github.ignaciopmon.meaculpa.core.CHAT
import io.github.ignaciopmon.meaculpa.core.Decoder
import io.github.ignaciopmon.meaculpa.core.Expectation
import io.github.ignaciopmon.meaculpa.core.FieldTraits
import io.github.ignaciopmon.meaculpa.core.Geometry
import io.github.ignaciopmon.meaculpa.core.Graphemes
import io.github.ignaciopmon.meaculpa.core.Habits
import io.github.ignaciopmon.meaculpa.core.InputListener
import io.github.ignaciopmon.meaculpa.core.InputLogic
import io.github.ignaciopmon.meaculpa.core.LETTERS
import io.github.ignaciopmon.meaculpa.core.LanguageMix
import io.github.ignaciopmon.meaculpa.core.LearningStats
import io.github.ignaciopmon.meaculpa.core.Letters
import io.github.ignaciopmon.meaculpa.core.RUDE
import io.github.ignaciopmon.meaculpa.core.Suggestions
import io.github.ignaciopmon.meaculpa.core.Tap
import io.github.ignaciopmon.meaculpa.core.TouchModel
import io.github.ignaciopmon.meaculpa.core.Trail
import io.github.ignaciopmon.meaculpa.core.TypingMemory
import io.github.ignaciopmon.meaculpa.core.context
import io.github.ignaciopmon.meaculpa.core.dictionary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import java.util.Random
import java.util.concurrent.Executor

/**
 * Todo mezclado al azar (tildes en palabras anteriores, Intro, borrar, deslizar, elegir, seleccionar, girar, enviar…)
 * en apps de todas clases, contra una máquina de escribir: lo único que puede cambiar son las tildes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MixTest {
    /** Qué hace Intro en la app: salto (con la tecla de verdad), acción declarada en una o varias líneas, o la tecla envía. */
    private enum class Enter { KEY, ACTION, ACTION_LINES, SENDS_KEY, LINES }

    /** Con [mute] no dice nunca qué hay escrito, con [lazy] solo avisa una vez por fotograma y con [lag], tantas pulsaciones tarde. */
    private class Kind(
        val enter: Enter, val lag: Int, val tells: Boolean, val busy: Boolean = false, val restarts: Boolean = false,
        val recomposes: Boolean = true, val lazy: Boolean = false, val mute: Boolean = false, val filter: InputFilter? = null,
    ) {
        override fun toString() = "$enter, retraso $lag${if (tells) ", cuenta" else ""}${if (busy) ", ocupada" else ""}${if (restarts) ", reinicia" else ""}" +
            "${if (recomposes) "" else ", no reabre"}${if (lazy) ", perezosa" else ""}${if (mute) ", muda" else ""}${if (filter != null) ", filtra" else ""}"
    }

    private class App(val kind: Kind, initial: String, at: Int, to: Int = at, val learns: Boolean = true) : InputListener {
        private class Update(val old: List<Int>, val new: List<Int>, val key: Int)

        val text: Editable = Editable.Factory.getInstance().newEditable(initial).also { t ->
            Selection.setSelection(t, at, to)
            kind.filter?.let { t.filters = arrayOf(it) }
        }
        val sent = ArrayList<String>()
        private var last = state()
        private val updates = ArrayDeque<Update>()
        private var keys = 0
        private var depth = 0
        var clock = 0L
        /** Veces que se le ha preguntado algo con el teclado esperando. */
        var questions = 0
        private var checking = false
        /** La tecla Intro espera su turno en otra cola: la primera pregunta se le adelanta. */
        private var waiting: Boolean? = null
        private var restarting = false

        private fun state() = listOf(Selection.getSelectionStart(text), Selection.getSelectionEnd(text), BaseInputConnection.getComposingSpanStart(text), BaseInputConnection.getComposingSpanEnd(text))
        val composing get() = state().let { if (it[2] >= 0) text.substring(it[2], it[3]) else "" }

        private fun report(frame: Boolean = false) {
            if (depth > 0 || kind.lazy && !frame) return
            val now = state()
            if (now != last) updates += Update(last, now, keys)
            last = now
        }

        private val connection = object : BaseInputConnection(View(RuntimeEnvironment.getApplication()), true) {
            override fun getEditable() = text
            private fun asked(answer: () -> CharSequence?): CharSequence? {
                if (!checking) questions++
                return if (kind.mute) null else answer()
            }
            override fun getTextBeforeCursor(n: Int, flags: Int) = asked { super.getTextBeforeCursor(n, flags) }.also {
                waiting?.let { shifted -> waiting = null; if (kind.enter == Enter.SENDS_KEY && !shifted) send() else commitText("\n", 1) }
            }
            override fun getTextAfterCursor(n: Int, flags: Int) = asked { super.getTextAfterCursor(n, flags) }
            override fun beginBatchEdit(): Boolean { depth++; return true }
            override fun endBatchEdit(): Boolean { if (--depth == 0) report(); return true }
            override fun commitText(t: CharSequence?, n: Int) = super.commitText(t, n).also { report() }
            override fun setComposingText(t: CharSequence?, n: Int) = super.setComposingText(t, n).also { report() }
            override fun setComposingRegion(a: Int, b: Int) = kind.recomposes && super.setComposingRegion(a, b).also { report() }
            override fun finishComposingText() = super.finishComposingText().also { report() }
            override fun deleteSurroundingText(a: Int, b: Int) = super.deleteSurroundingText(a, b).also { report() }
            override fun setSelection(a: Int, b: Int) = super.setSelection(a, b).also { report() }
            override fun performEditorAction(action: Int): Boolean { send(); return true }
            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_ENTER) waiting = event.isShiftPressed
                return true
            }
        }

        /** La app envía el mensaje, con Intro o con su botón, y vacía el campo. */
        fun send() {
            sent += text.toString(); text.clear(); report()
            restarting = kind.restarts
        }

        /** Borrar en un campo del que no se sabe nada: la tecla de verdad. */
        private fun erase() {
            val (a, b) = state()
            if (b > a) connection.commitText("", 1) else connection.deleteSurroundingText(Graphemes.last(text.substring(0, a)), 0)
        }

        val target = EditorTarget({ connection }, { erase() }) { if (kind.enter >= Enter.SENDS_KEY) EnterMode.SEND else EnterMode.APP }.also {
            it.background = Executor { check -> Handler(Looper.getMainLooper()).postDelayed({ checking = true; check.run(); checking = false }, if (kind.busy) 100 else 5) }
        }
        private val decoder = Habits().let { habits ->
            Decoder(Geometry(LETTERS), LanguageMix(listOf(Expectation(dictionary("es"), context("es"), habits))).sources(), emptySet(), habits, RUDE, CHAT)
        }
        var shown = Suggestions.NONE
        /** Avisos del cursor que se han tomado por movimientos de otro. */
        var foreign = 0
        private val counted = HashMap<Pair<String, Before>, Int>()
        lateinit var memory: TypingMemory
        lateinit var logic: InputLogic
        private lateinit var info: EditorInfo

        init {
            target.onNews = { wrong -> logic.reality(wrong, target.position) }
            attach()
            begin()
        }

        private fun attach() {
            last = state(); updates.clear()
            info = EditorInfo().apply {
                inputType = InputType.TYPE_CLASS_TEXT or if (kind.enter != Enter.ACTION) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0
                imeOptions = if (kind.enter == Enter.ACTION || kind.enter == Enter.ACTION_LINES) EditorInfo.IME_ACTION_SEND else 0
                initialSelStart = Selection.getSelectionStart(text); initialSelEnd = Selection.getSelectionEnd(text)
                if (kind.tells) setInitialSurroundingText(text.toString())
            }
            target.attach(info)
        }

        /** Como hace el teclado: cada vez que empieza, todo nuevo. */
        fun begin(offer: Boolean = true) {
            if (::logic.isInitialized) logic.abandon(target.position)
            memory = TypingMemory({ LETTERS }, TouchModel(), LearningStats())
            logic = InputLogic(target, memory, this) { decoder }
            logic.start(FieldTraits(learn = learns), target.position, offer)
        }

        fun restart() { deliver(all = true); attach(); begin() }
        fun hide() { logic.finish(); connection.finishComposingText(); report(frame = true); deliver(all = true) }
        fun show(same: Boolean) { if (same) target.attach(info) else attach(); begin() }

        fun deliver(all: Boolean = false) {
            if (all) report(frame = true)
            while (updates.isNotEmpty() && (all || updates.first().key <= keys - kind.lag)) {
                val u = updates.removeFirst()
                if (target.observe(u.old[0], u.old[1], u.new[0], u.new[1])) { foreign++; logic.cursorMoved(u.new[0], u.new[0] != u.new[1]) }
            }
            if (restarting) { restarting = false; attach(); begin() }
        }

        /** Acaba una pulsación, y la app avisa de lo que ya le toque. */
        fun did() { report(frame = true); keys++; deliver() }

        fun pass(ms: Long) {
            clock += ms
            if (ms >= 400) deliver(all = true)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        }

        fun press(text: String) = logic.type(text, text.singleOrNull()?.let(LETTERS::keyFor)?.let { Tap(it.cx, it.cy, it.id) }, clock)

        /** Quien escribe toca en otro sitio del texto, o selecciona. */
        fun tap(from: Int, to: Int) { deliver(all = true); Selection.setSelection(text, from, to); expecting { deliver(all = true) } }

        /** Lo que hace la app sí son movimientos de otro. */
        fun expecting(block: () -> Unit) { val f = foreign; block(); foreign = f }

        private fun learning() = assertTrue("aquí no se aprende", learns)
        override fun onSuggestions(suggestions: Suggestions) { shown = suggestions }
        override fun onLearned(blames: List<Blame>) = learning()
        override fun onWordKept(word: String) = learning()
        override fun onWordDone(word: String, before: Before) { learning(); counted.merge(word.lowercase() to before, 1, Int::plus) }
        override fun onWordUndone(word: String, before: Before) {
            learning()
            assertTrue("«$word» detrás de $before no se había contado", counted.merge(word.lowercase() to before, -1, Int::plus)!! >= 0)
        }
        override fun onCorrectionRejected(word: String, offered: String) = learning()
        override fun onCorrectionKept(typed: String, applied: String) = learning()
        override fun onGlided(word: String, trail: Trail) = learning()
        override fun onFixed(typed: String, meant: String, sure: Boolean) = learning()
    }

    /** Bien escritas, o a falta de la tilde: no se corrigen de ninguna otra manera. */
    private val words = ("que como si el tu mi esta se cuando donde te de mas solo estas haces vives quieres viene vino paso llego casa yo no lo " +
        "y a aqui hola tal dia manana tambien hermano sabes tienes llamas eres soy he publico termino creo dijo quien cual cuanto por para es voy").split(' ')

    private fun plain(text: String) = Letters.bare(text).lowercase()

    /** Devuelve todo lo que ha pasado y cómo ha quedado. */
    private fun play(seed: Long, kind: Kind, steps: Int = 50): String {
        val r = Random(seed)
        val initial = listOf("", "", "Hola que", "hola que ", "ya casa, adios mundo.", "uno dos\ntres cuatro", "me voy a")[r.nextInt(7)]
        var text = initial
        var at = if (r.nextInt(3) > 0) text.length else r.nextInt(text.length + 1)
        /** Final de lo seleccionado, o -1. */
        var to = if (at < text.length && r.nextInt(3) == 0) at + 1 + r.nextInt(text.length - at) else -1
        /** El último espacio lo ha puesto el teclado al elegir una palabra. */
        var auto = false
        /** La palabra en curso es deslizada, y si trajo su espacio. */
        var glide: Pair<String, Boolean>? = null
        val sent = ArrayList<String>()
        val app = App(kind, initial, at, maxOf(at, to), learns = seed % 7 != 0L)
        val log = ArrayList<String>()

        fun put(new: String) { text = text.replaceRange(at, maxOf(at, to), new); at += new.length; to = -1 }
        fun same(a: String, b: String) = plain(a) == plain(b)
        fun loose() { glide = null; auto = false }
        fun check(what: String) {
            log += what
            val where = "semilla $seed, $kind, «$initial»: ${log.takeLast(14)}"
            if (!same(text, app.text.toString())) assertEquals(where, text, app.text.toString())
            assertEquals(where, at, Selection.getSelectionStart(app.text))
            assertEquals(where, maxOf(at, to), Selection.getSelectionEnd(app.text))
            // A quien no cuenta nada no se le puede seguir el cursor cuando se le mandan teclas.
            if (kind.mute) return
            assertEquals("cursor creído, $where", at, app.target.position)
            assertEquals("cursor recordado, $where", at, app.memory.absoluteCursor)
            assertEquals("avisos tomados por ajenos, $where", 0, app.foreign)
        }
        fun did(what: String) { app.did(); check(what); app.pass(if (r.nextInt(6) == 0) 450L else 60L) }
        fun quotes() = text.substring(0, at).takeLast(64).count { it == '"' } % 2
        fun key(c: String) {
            app.clock += 1000
            val ch = c.singleOrNull()
            val apart = if (ch == null) !c[0].isWhitespace() && c[0] !in ".,;:!?)" else ch.isLetterOrDigit() || ch in "([{¿¡«“‘#" || ch == '"' && quotes() == 0
            if (glide != null && apart) put(" ")
            glide = null
            app.press(c)
            when {
                to >= 0 || !auto || c.length > 1 || c[0] !in " .,;:!?)" -> { put(c); auto = false }
                c == " " -> auto = false
                else -> { text = text.removeRange(at - 1, at); at--; put("$c ") }
            }
            did("«$c»")
        }
        fun back() {
            app.logic.backspace()
            val n = glide?.let { (word, space) -> word.length + if (space) 1 else 0 } ?: if (at > 0) Graphemes.last(text.substring(0, at)) else 0
            if (to > at) put("") else { text = text.removeRange(at - n, at); at -= n }
            loose()
            did("borrar")
        }
        /** Lo que haya a medias es una palabra de las de arriba: si no, al cerrarla se corregiría. */
        fun closable() = glide != null || app.composing.isEmpty() || Letters.fold(app.composing) in words
        fun empty() { text = ""; at = 0; to = -1; loose() }
        fun wordless(t: String) = t.trimEnd().dropLastWhile { !it.isWhitespace() }
        val marks = listOf(".", ",", "?", "!", ")", "…", "¿", "«", "-", "'", "@", "/", "3", "\"", "😀", "👨‍👩‍👧")

        check("abrir")
        repeat(steps) {
            val dice = r.nextInt(100)
            // Quien no cuenta nada no deja borrar palabras ni deslizar con sus espacios.
            if (kind.mute && (dice in 71..78 || dice in 86..90 || dice > 97)) return@repeat
            when (dice) {
                in 0..49 -> {
                    if (app.composing.isEmpty() || glide != null) for (c in words[r.nextInt(words.size)]) key("$c")
                    if (!closable()) return@repeat back()
                    key(if (r.nextInt(4) > 0) " " else marks[r.nextInt(marks.size)])
                }
                in 50..60 -> repeat(1 + r.nextInt(7)) { back() }
                in 61..65 -> {
                    if (!closable()) return@repeat back()
                    val held = r.nextInt(4) == 0
                    app.logic.enter(held)
                    if (!held && kind.enter != Enter.KEY && kind.enter != Enter.LINES) { sent += text; empty() } else { loose(); put("\n") }
                    did(if (held) "intro mantenida" else "intro")
                }
                in 66..70 -> {
                    app.pass(450)
                    val free = (0..text.length).filter { i -> i == 0 || i == text.length || listOf(text[i - 1], text[i]).none { it.isSurrogate() || it == '\u200d' } }
                    val from = free[r.nextInt(free.size)]
                    val until = if (r.nextInt(3) == 0) free.filter { it > from }.let { if (it.isEmpty()) from else it[r.nextInt(it.size)] } else from
                    app.tap(from, until)
                    if (from != at || until != maxOf(at, to)) loose()
                    at = from; to = if (until > from) until else -1
                    did("tocar $from-$until")
                }
                in 71..78 -> {
                    if (!closable()) return@repeat back()
                    val read = List(1 + r.nextInt(3)) { words[r.nextInt(words.size)] }.distinct()
                    app.clock += 1000
                    app.logic.aim()
                    if (r.nextInt(8) == 0) { app.logic.aimless(); return@repeat check("trazo que no se lee") }
                    val typed = glide == null && app.composing.isNotEmpty()
                    app.logic.glide(read, Trail(), capital = false, lock = false, app.clock)
                    if (to >= 0) put("")
                    val ahead = text.substring(0, at)
                    val space = typed || ahead.isNotEmpty() && ahead.last().let { !it.isWhitespace() && if (it == '"') quotes() == 0 else it !in "([{¿¡«“‘\"'/@#-_" }
                    if (space) put(" ")
                    put(read[0]); glide = read[0] to space; auto = false
                    did("trazo $read")
                }
                in 79..85 -> {
                    val now = glide?.first ?: app.composing
                    if (now.isEmpty() && (at < text.length || to >= 0)) return@repeat
                    val options = if (glide != null || now.isEmpty()) app.shown.words else (app.shown.words + app.shown.typed).filter { same(it, now) }
                    if (options.isEmpty()) return@repeat
                    val pick = options[r.nextInt(options.size)]
                    val size = app.text.length
                    app.logic.pick(pick)
                    text = text.replaceRange(at - now.length, at, pick); at += pick.length - now.length
                    glide = null
                    auto = app.text.length > size - now.length + pick.length
                    if (auto) put(" ")
                    did("elegir $pick")
                }
                in 86..87 -> {
                    if (to >= 0) return@repeat
                    app.logic.deleteWord()
                    val from = glide?.let { (word, space) -> at - word.length - if (space) 1 else 0 } ?: wordless(text.substring(0, at)).length
                    text = text.removeRange(from, at); at = from
                    loose()
                    did("borrar palabra")
                }
                in 88..90 -> {
                    // Al empezar a deslizar desde borrar ya se ha borrado una letra, que vuelve.
                    val old = (text to at).takeIf { to < 0 }
                    back()
                    val (all, end) = old ?: (text to at)
                    repeat(1 + r.nextInt(3)) {
                        val n = r.nextInt(4)
                        app.logic.sweep(n)
                        at = (1..n).fold(all.substring(0, end)) { t, _ -> wordless(t) }.length
                        text = all.removeRange(at, end)
                        app.did()
                    }
                    app.logic.sweepDone()
                    did("deslizar desde borrar")
                }
                in 91..92 -> listOf("😀", "pegado", " x ")[r.nextInt(3)].let {
                    if (glide != null && !it[0].isWhitespace()) put(" ")
                    loose()
                    app.logic.insert(it); put(it)
                    did("insertar «$it»")
                }
                93 -> { app.restart(); loose(); did("la app reinicia el campo") }
                94 -> { app.hide(); app.pass(if (r.nextBoolean()) 450 else 60); app.show(same = r.nextBoolean()); loose(); did("esconder y volver") }
                95 -> { app.begin(offer = false); loose(); did("cambia un ajuste") }
                in 96..97 -> {
                    app.pass(450)
                    app.send(); sent += text; empty()
                    app.expecting { app.deliver(all = true) }
                    did("enviar con el botón")
                }
                else -> if (closable() && app.composing.isNotEmpty() && glide == null && to < 0 && at == text.length) {
                    app.clock += 1000
                    app.press(" "); app.did(); app.clock += 100; app.press(" "); put(". "); auto = false
                    did("doble espacio")
                }
            }
        }
        app.pass(450)
        check("fin")
        assertEquals("semilla $seed, $kind", sent.map(::plain), app.sent.map(::plain))
        return "${app.sent + app.text.toString()} $log"
    }

    private fun kind(seed: Long, mute: Boolean = false) = Random(seed * 31 + 7).let { r ->
        Kind(Enter.entries[r.nextInt(5)], r.nextInt(4), r.nextBoolean(), r.nextBoolean(), r.nextInt(3) == 0, r.nextInt(5) > 0, r.nextInt(4) == 0, mute)
    }
    private val from = java.lang.Long.getLong("from", 0)
    private val seeds = java.lang.Long.getLong("seeds", 100)

    @Test fun `mezclandolo todo solo cambian las tildes`() {
        for (seed in from until from + seeds) play(seed, kind(seed))
    }

    @Test fun `en una app que no cuenta que hay escrito tampoco`() {
        for (seed in from until from + seeds) play(seed, kind(seed, mute = true))
    }

    @Test fun `que la app avise tarde no cambia nada`() {
        for (seed in from until from + seeds / 2) {
            val k = kind(seed)
            fun kind(lag: Int, lazy: Boolean) = Kind(k.enter, lag, tells = true, restarts = k.restarts, recomposes = k.recomposes, lazy = lazy)
            assertEquals("semilla $seed, $k", play(seed, kind(0, lazy = false)), play(seed, kind(1 + k.lag, k.lazy)))
        }
    }

    private val lines = File("src/test/resources/frases-es.txt").readLines().map { line -> line.map { if (it == 'ñ') it else Letters.bare("$it")[0] }.joinToString("") }

    @Test fun `en una app que se come los espacios no se pierde ni se repite ninguna letra`() {
        val spaceless = InputFilter { new, a, b, _, _, _ -> new.subSequence(a, b).toString().let { t -> if (' ' in t) t.replace(" ", "") else null } }
        for ((i, line) in lines.take(60).withIndex()) {
            val app = App(Kind(Enter.LINES, i % 4, tells = true, busy = i % 2 == 0, filter = spaceless), "", 0)
            for (c in "$line ") { app.clock += 180; app.press("$c"); app.did(); app.pass(180) }
            assertEquals(line.length - line.count { it == ' ' }, app.text.length)
        }
    }

    /** Cambiar lo ya escrito sin mirar podría estropearlo; en lo demás, la app no hace esperar a nadie. */
    @Test fun `solo se pregunta a la app cuando se pone una tilde en una palabra anterior`() {
        for (tells in listOf(true, false)) {
            var spaces = 0; var asked = 0; var behind = 0
            for (line in lines.take(60)) {
                val app = App(Kind(Enter.LINES, 1, tells, busy = !tells), "", 0)
                app.pass(450)
                for (c in "$line ") {
                    val before = app.text.toString().substringBeforeLast(' ', "")
                    val questions = app.questions
                    app.clock += 180; app.press("$c")
                    val changed = c == ' ' && app.text.trimEnd().toString().substringBeforeLast(' ', "") != before
                    if (c == ' ') spaces++
                    if (changed) behind++
                    if (app.questions > questions) asked++
                    assertEquals("«$c» en «$line»: por delante y por detrás", if (changed) 2 else 0, app.questions - questions)
                    app.did(); app.pass(180)
                }
            }
            println("$spaces palabras, $behind con tilde en una de delante, $asked esperas a la app")
            assertTrue(behind > 0)
        }
    }
}
