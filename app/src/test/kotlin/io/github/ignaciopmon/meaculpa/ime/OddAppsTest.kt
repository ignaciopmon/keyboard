package io.github.ignaciopmon.meaculpa.ime

import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.Selection
import android.text.Spanned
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
import io.github.ignaciopmon.meaculpa.core.InputListener
import io.github.ignaciopmon.meaculpa.core.InputLogic
import io.github.ignaciopmon.meaculpa.core.LETTERS
import io.github.ignaciopmon.meaculpa.core.LanguageMix
import io.github.ignaciopmon.meaculpa.core.LearningStats
import io.github.ignaciopmon.meaculpa.core.RUDE
import io.github.ignaciopmon.meaculpa.core.Suggestions
import io.github.ignaciopmon.meaculpa.core.Tap
import io.github.ignaciopmon.meaculpa.core.TouchModel
import io.github.ignaciopmon.meaculpa.core.TypingMemory
import io.github.ignaciopmon.meaculpa.core.Habits
import io.github.ignaciopmon.meaculpa.core.dictionary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Random
import java.util.concurrent.Executor

/**
 * Apps que cambian lo que se escribe, avisan tarde o no avisan, mueven el cursor o reinician el campo cuando les
 * parece. Escribir fiándose de la copia tiene que dejar lo mismo que preguntando a la app en cada tecla.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OddAppsTest {
    /** Lo que hace la app con el texto. */
    private enum class Whim(vararg val filters: InputFilter, val after: (Editable) -> Unit = {}) {
        NONE,
        CAPITALS(InputFilter.AllCaps()),
        SHORT(InputFilter.LengthFilter(9)),
        NO_SPACES(filter { it.filter { c -> c != ' ' } }),
        ONLY_LETTERS(filter { it.filter(Char::isLetter) }),
        EMOJI(after = { t -> t.indexOf(":)").let { if (it >= 0) t.replace(it, it + 2, "🙂") } }),
        BRACKETS(after = { t -> val at = Selection.getSelectionStart(t); if (at > 0 && t[at - 1] == '(' && t.getOrNull(at) != ')') { t.insert(at, ")"); Selection.setSelection(t, at) } }),
        MASK(after = { t ->
            val at = Selection.getSelectionStart(t); val bare = t.filter { it != '-' }.toString(); val masked = bare.chunked(4).joinToString("-")
            if (masked != t.toString()) { val n = t.take(at).count { it != '-' }; t.replace(0, t.length, masked); Selection.setSelection(t, minOf(masked.length, n + maxOf(0, n - 1) / 4)) }
        }),
    }

    /** [lag]: cuántas pulsaciones tarda en avisar; null, no avisa nunca. Con [busy], tarda en contestar más que en llegar la tecla siguiente. */
    private class App(private val whim: Whim, private val lag: Int?, private val asks: Boolean, private val tells: Boolean, private val decodes: Boolean, private val busy: Boolean) : InputListener {
        val text: Editable = Editable.Factory.getInstance().newEditable("").also { Selection.setSelection(it, 0); it.filters = arrayOf(*whim.filters) }
        private class Update(val old: List<Int>, val new: List<Int>, val key: Int)
        private var last = listOf(0, 0, -1, -1)
        private val updates = ArrayDeque<Update>()
        private var keys = 0
        private var clock = 0L
        private var depth = 0
        /** Veces que el teclado se ha quedado esperando a que la app conteste. */
        var questions = 0
        private var aside = false
        val mute get() = lag == null
        private val connection = object : BaseInputConnection(View(RuntimeEnvironment.getApplication()), true) {
            override fun getEditable() = text
            override fun getTextBeforeCursor(n: Int, f: Int) = super.getTextBeforeCursor(n, f).also { if (!aside) questions++ }
            override fun beginBatchEdit(): Boolean { depth++; return true }
            override fun endBatchEdit(): Boolean { depth--; report(); return true }
            private fun run(change: () -> Boolean) = change().also { whim.after(text); report() }
            override fun commitText(t: CharSequence?, n: Int) = run { super.commitText(t, n) }
            override fun setComposingText(t: CharSequence?, n: Int) = run { super.setComposingText(t, n) }
            override fun setComposingRegion(a: Int, b: Int) = run { super.setComposingRegion(a, b) }
            override fun finishComposingText() = run { super.finishComposingText() }
            override fun deleteSurroundingText(a: Int, b: Int) = run { super.deleteSurroundingText(a, b) }
            override fun setSelection(a: Int, b: Int) = run { super.setSelection(a, b) }
        }
        val target = EditorTarget({ connection }, {}).also { it.background = if (busy) Executor { read -> Handler(Looper.getMainLooper()).postDelayed({ quietly(read) }, 100) } else Executor(::quietly) }
        private fun quietly(read: Runnable) { aside = true; read.run(); aside = false }
        private val habits = Habits()
        private val decoder = if (decodes) Decoder(Geometry(LETTERS), LanguageMix(listOf(Expectation(dictionary("es"), null, habits))).sources(), emptySet(), habits, RUDE, CHAT) else null
        val logic = InputLogic(target, TypingMemory({ LETTERS }, TouchModel(), LearningStats()), this) { decoder }

        init {
            target.onNews = { wrong -> logic.reality(wrong, target.position) }
            restart()
        }

        fun restart() {
            updates.clear()
            last = state()
            target.attach(EditorInfo().apply {
                inputType = InputType.TYPE_CLASS_TEXT
                initialSelStart = Selection.getSelectionStart(text); initialSelEnd = Selection.getSelectionEnd(text)
                if (tells) setInitialSurroundingText(text.toString())
            })
            // A la app que cambia dos veces lo escrito ya se le pregunta siempre: así se escribía antes.
            if (asks) ReflectionHelpers.setField(target, "surprises", 99)
            logic.abandon()
            logic.start(FieldTraits(spaceAfterPunctuation = decodes), target.position)
            last = state()
        }

        private fun state() = listOf(Selection.getSelectionStart(text), Selection.getSelectionEnd(text), BaseInputConnection.getComposingSpanStart(text), BaseInputConnection.getComposingSpanEnd(text))

        private fun report() {
            if (depth > 0 || lag == null) return
            val now = state()
            if (now != last) updates += Update(last, now, keys)
            last = now
        }

        fun deliver(all: Boolean = false) {
            while (updates.isNotEmpty() && (all || updates.first().key <= keys - lag!!)) {
                val u = updates.removeFirst()
                if (target.observe(u.old[0], u.old[1], u.new[0], u.new[1])) logic.cursorMoved(u.new[0], u.new[0] != u.new[1])
            }
        }

        /** Pasa el tiempo: con [pause], de sobra para que se compruebe la copia. */
        fun pass(pause: Boolean) {
            val ms = if (pause) 400L else 60L
            clock += ms
            if (pause) deliver(all = true)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        }

        fun press(c: Char) {
            keys++
            when (c) {
                '<' -> logic.backspace()
                '«' -> logic.deleteWord()
                else -> logic.type(c.toString(), LETTERS.keyFor(c)?.let { Tap(it.cx, it.cy, it.id) }, clock)
            }
            deliver()
        }

        fun tapAt(at: Int) {
            Selection.setSelection(text, minOf(at, text.length))
            report(); deliver(all = true)
        }

        fun send() { text.clear(); Selection.setSelection(text, 0); restart() }

        override fun onSuggestions(suggestions: Suggestions) = Unit
        override fun onLearned(blames: List<Blame>) = Unit
        override fun onWordKept(word: String) = Unit
        override fun onWordDone(word: String, before: Before) = Unit
        override fun onCorrectionRejected(word: String, offered: String) = Unit
    }

    /** El mismo campo con una máquina de escribir: cada tecla, su letra. */
    private class Paper(private val whim: Whim) {
        val text: Editable = Editable.Factory.getInstance().newEditable("").also { Selection.setSelection(it, 0); it.filters = arrayOf(*whim.filters) }
        private val at get() = Selection.getSelectionStart(text)
        fun press(c: Char) {
            val n = when (c) {
                '<' -> Graphemes.last(text.take(at).toString())
                '«' -> text.take(at).let { t -> t.length - t.trimEnd().trimEnd { !it.isWhitespace() }.length }
                else -> { text.insert(at, c.toString()); 0 }
            }
            text.delete(at - n, at)
            whim.after(text)
        }
        fun tapAt(at: Int) = Selection.setSelection(text, minOf(at, text.length))
        fun send() { text.clear() }
    }

    /** Una tarde de escribir, borrar, tocar en otro sitio y enviar; devuelve lo que se ha hecho. */
    private fun play(app: App, seed: Int, keys: String, paper: Paper? = null): String {
        val r = Random(seed.toLong())
        val done = StringBuilder()
        repeat(40) {
            when (r.nextInt(60)) {
                // Quien no avisa de nada tampoco dice que se ha tocado en otro sitio: nadie puede saber dónde se escribe.
                0 -> if (!app.mute) { val at = r.nextInt(12); app.tapAt(at); paper?.tapAt(at); done.append('↕') }
                1 -> { app.restart(); done.append('↺') }
                2 -> { app.send(); paper?.send(); done.append('✉') }
                else -> keys[r.nextInt(keys.length)].let { app.press(it); paper?.press(it); done.append(it) }
            }
            val pause = r.nextInt(6) == 0
            app.pass(pause)
            if (pause) done.append('·')
        }
        app.pass(pause = true)
        return "«$done», semilla $seed"
    }

    @Test fun `sin que la app se coma nada queda lo mismo que preguntando siempre`() {
        for (whim in listOf(Whim.NONE, Whim.CAPITALS, Whim.EMOJI, Whim.BRACKETS)) for (lag in listOf(0, 1, 3, null)) for (tells in listOf(true, false)) for (decodes in listOf(false, true)) {
            var questions = 0; var before = 0
            for (seed in 0 until if (decodes) DECODED else PLAIN) {
                val keys = if (decodes) WORDS else SIGNS
                val old = App(whim, lag, asks = true, tells, decodes, busy = seed % 2 == 1)
                val new = App(whim, lag, asks = false, tells, decodes, busy = seed % 2 == 1)
                val what = play(old, seed, keys)
                play(new, seed, keys)
                assertEquals("$what en una app $whim que avisa con retraso $lag", old.text.toString(), new.text.toString())
                questions += new.questions; before += old.questions
            }
            assertTrue("se espera menos: $before → $questions", questions < before)
        }
    }

    /**
     * Aquí ni preguntando siempre queda lo tecleado: el cursor se cuenta sobre letras que la app no ha puesto. Que
     * fiarse de la copia no lo empeore: ni letras de más, ni perdidas.
     */
    @Test fun `en las apps que se comen o recolocan letras no se estropea mas texto que antes`() {
        for (whim in listOf(Whim.SHORT, Whim.NO_SPACES, Whim.ONLY_LETTERS, Whim.MASK)) {
            var before = 0; var now = 0
            // Letras de [a] que faltan en [b], estén donde estén.
            fun missing(a: CharSequence, b: CharSequence) = a.groupBy { it }.entries.sumOf { (c, all) -> maxOf(0, all.size - b.count { it == c }) }
            fun harm(text: CharSequence, meant: CharSequence) = missing(meant, text) + missing(text, meant)
            for (lag in listOf(0, 1, 3)) for (seed in 0 until ODD) {
                val paper = Paper(whim)
                val old = App(whim, lag, asks = true, tells = true, decodes = false, busy = seed % 2 == 1)
                val new = App(whim, lag, asks = false, tells = true, decodes = false, busy = seed % 2 == 1)
                play(old, seed, SIGNS, paper)
                play(new, seed, SIGNS)
                before += harm(old.text, paper.text)
                now += harm(new.text, paper.text)
            }
            // Donde no cabe más, la primera pulsación de borrar puede ir a una letra que no llegó a entrar.
            assertTrue("$whim: letras de más o de menos, preguntando siempre $before y con la copia $now", now <= before * 1.1)
        }
    }

    /** Un terminal se lleva lo que se escribe y deja su campo vacío: para borrar solo sirve la tecla. */
    @Test fun `en un terminal no se pierde ningun borrado`() {
        for (type in listOf(InputType.TYPE_NULL, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)) {
            val screen = StringBuilder()
            val connection = object : BaseInputConnection(View(RuntimeEnvironment.getApplication()), true) {
                override fun commitText(t: CharSequence?, n: Int): Boolean { screen.append(t); return true }
            }
            val target = EditorTarget({ connection }, { screen.setLength(screen.length - 1) }).also { it.background = Executor(Runnable::run) }
            target.attach(EditorInfo().apply { inputType = type; initialSelStart = 0; initialSelEnd = 0 })
            val logic = InputLogic(target, TypingMemory({ LETTERS }, TouchModel(), LearningStats()), Deaf) { null }
            logic.start(FieldTraits(suggest = false, correct = false), 0)
            for (c in "ls <<<cd") {
                if (c == '<') logic.backspace() else logic.type(c.toString(), null, 0)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
            }
            assertEquals("cd", screen.toString())
        }
    }

    /** Sin saber qué hay escrito no se puede calcular si toca mayúscula, pero la app sí lo sabe. */
    @Test fun `la app que no dice que hay escrito manda en las mayusculas`() {
        val text = Editable.Factory.getInstance().newEditable("").also { Selection.setSelection(it, 0) }
        val connection = object : BaseInputConnection(View(RuntimeEnvironment.getApplication()), true) {
            override fun getEditable() = text
            override fun getTextBeforeCursor(n: Int, f: Int): CharSequence? = null
            override fun getTextAfterCursor(n: Int, f: Int): CharSequence? = null
        }
        val target = EditorTarget({ connection }, {}).also { it.background = Executor(Runnable::run) }
        target.attach(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES; initialCapsMode = 1 })
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        assertTrue(target.wantsCapital())
        for ((written, capital) in listOf("H" to false, "o" to false, ". " to true)) {
            target.commit(written)
            assertEquals("tras «$text»", capital, target.wantsCapital())
        }
    }

    /** Una comprobación que iba por el camino no pisa lo que se acaba de preguntar. */
    @Test fun `la lectura mas vieja no gana a la mas nueva`() {
        val text = Editable.Factory.getInstance().newEditable("hola").also { Selection.setSelection(it, 4) }
        val connection = object : BaseInputConnection(View(RuntimeEnvironment.getApplication()), true) { override fun getEditable() = text }
        val target = EditorTarget({ connection }, {}).also { it.background = Executor(Runnable::run) }
        target.attach(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; initialSelStart = 4; initialSelEnd = 4 })
        // Se lee «hola», pero antes de que llegue la respuesta la app lo ha cambiado y se le ha vuelto a preguntar.
        shadowOf(Looper.getMainLooper()).runOneTask()
        text.replace(0, 4, "HOLA")
        assertEquals("HOLA", target.reread(4))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("HOLA", target.textBefore(4))
    }

    private object Deaf : InputListener {
        override fun onSuggestions(suggestions: Suggestions) = Unit
        override fun onLearned(blames: List<Blame>) = Unit
        override fun onWordKept(word: String) = Unit
        override fun onWordDone(word: String, before: Before) = Unit
        override fun onCorrectionRejected(word: String, offered: String) = Unit
    }

    private companion object {
        /** Partidas por cada clase de app. */
        const val PLAIN = 100
        const val DECODED = 12
        const val ODD = 300
        const val SIGNS = "aabbe   <<<«.,:)(1"
        const val WORDS = "holaquetmnsre    <<.,«"
    }
}

private fun filter(change: (String) -> String) = InputFilter { source, start, end, _: Spanned, _, _ ->
    val piece = source.subSequence(start, end).toString()
    change(piece).takeIf { it != piece }
}
