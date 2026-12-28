package io.github.ignaciopmon.meaculpa.ime

import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import io.github.ignaciopmon.meaculpa.core.Before
import io.github.ignaciopmon.meaculpa.core.Blame
import io.github.ignaciopmon.meaculpa.core.FieldTraits
import io.github.ignaciopmon.meaculpa.core.InputListener
import io.github.ignaciopmon.meaculpa.core.InputLogic
import io.github.ignaciopmon.meaculpa.core.LETTERS
import io.github.ignaciopmon.meaculpa.core.LearningStats
import io.github.ignaciopmon.meaculpa.core.Suggestions
import io.github.ignaciopmon.meaculpa.core.TouchModel
import io.github.ignaciopmon.meaculpa.core.TypingMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Random

/** La escritura contra las reglas de verdad de Android, con los avisos del cursor llegando tarde. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditorTargetTest {
    /** Campo que avisa de cada cambio con [lag] pulsaciones de retraso, como una app ocupada. */
    private class App(private val lag: Int, initial: String = "") : InputListener {
        /** Como en Compose o en Chrome, avisa una vez por fotograma: lo que dura menos no se llega a saber. */
        var lazy = false
        private class Update(val oldStart: Int, val oldEnd: Int, val start: Int, val end: Int, val key: Int)

        val text: Editable = Editable.Factory.getInstance().newEditable(initial).also { Selection.setSelection(it, it.length) }
        private var last = listOf(initial.length, initial.length, -1, -1)
        private val updates = ArrayDeque<Update>()
        private var keys = 0
        private var depth = 0
        private val connection = object : BaseInputConnection(View(RuntimeEnvironment.getApplication()), true) {
            override fun getEditable() = text
            override fun beginBatchEdit(): Boolean { depth++; return true }
            override fun endBatchEdit(): Boolean { if (--depth == 0) report(); return true }
            override fun commitText(t: CharSequence?, n: Int) = super.commitText(t, n).also { report() }
            override fun setComposingText(t: CharSequence?, n: Int) = super.setComposingText(t, n).also { report() }
            override fun setComposingRegion(a: Int, b: Int) = super.setComposingRegion(a, b).also { report() }
            override fun finishComposingText() = super.finishComposingText().also { report() }
            override fun deleteSurroundingText(a: Int, b: Int) = super.deleteSurroundingText(a, b).also { report() }
            override fun setSelection(a: Int, b: Int) = super.setSelection(a, b).also { report() }
        }
        val target = EditorTarget({ connection }, {})
        val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; initialSelStart = initial.length; initialSelEnd = initial.length }
        val logic = InputLogic(target, TypingMemory({ LETTERS }, TouchModel(), LearningStats()), this) { null }

        init {
            target.attach(info)
            logic.start(FieldTraits(), target.position)
        }

        private fun report(frame: Boolean = false) {
            if (depth > 0 || lazy && !frame) return
            val now = listOf(Selection.getSelectionStart(text), Selection.getSelectionEnd(text),
                BaseInputConnection.getComposingSpanStart(text), BaseInputConnection.getComposingSpanEnd(text))
            if (now != last) updates += Update(last[0], last[1], now[0], now[1], keys)
            last = now
        }

        fun deliver(all: Boolean = false) {
            while (updates.isNotEmpty() && (all || updates.first().key <= keys - lag)) {
                val u = updates.removeFirst()
                if (target.observe(u.oldStart, u.oldEnd, u.start, u.end)) logic.cursorMoved(u.start, u.start != u.end)
            }
        }

        fun type(sequence: String) = apply {
            for (c in sequence) {
                if (c == '<') logic.backspace() else logic.type(c.toString(), null, 1000L * ++keys)
                keys++
                deliver()
            }
        }

        /** Algo que no es una tecla, pero que también le da tiempo a la app a avisar. */
        fun step() { report(frame = true); keys++; deliver() }

        fun tapAt(from: Int, to: Int = from) { Selection.setSelection(text, from, to); report(frame = true); deliver(all = true) }

        override fun onSuggestions(suggestions: Suggestions) = Unit
        override fun onLearned(blames: List<Blame>) = Unit
        override fun onWordKept(word: String) = Unit
        override fun onWordDone(word: String, before: Before) = Unit
        override fun onCorrectionRejected(word: String, offered: String) = Unit
    }

    /** Lo que debería quedar, borrando y escribiendo sobre una cadena normal. */
    private fun plain(sequence: String) = sequence.fold("") { t, c -> if (c == '<') t.dropLast(1) else t + c }

    @Test fun `los avisos atrasados no revuelven el texto`() {
        assertEquals("casas manana ", App(1).type("casa <s manana ").text.toString())
        assertEquals("voy al cine ", App(1).type("voy a <l cine ").text.toString())
        val random = Random(11)
        repeat(3000) { n ->
            val sequence = String(CharArray(14) { "aabe  <<,"[random.nextInt(9)] })
            for (lag in 0..3) assertEquals("«$sequence» con retraso $lag ($n)", plain(sequence), App(lag).type(sequence).text.toString())
        }
    }

    @Test fun `seleccionar palabras con los avisos atrasados`() {
        val random = Random(5)
        repeat(1000) { n ->
            val text = List(2 + random.nextInt(4)) { listOf("ab", "ba", "a")[random.nextInt(3)] }.joinToString(" ")
            for (lag in 0..3) {
                val app = App(lag).type(text)
                app.logic.backspace(); app.deliver()
                val steps = List(1 + random.nextInt(5)) { random.nextInt(4) }
                for (words in steps) { app.logic.sweep(words); app.step() }
                app.logic.sweepDone(); app.step()
                val kept = text.split(" ").dropLast(steps.last()).joinToString(" ")
                val left = if (steps.last() > 0 && kept.isNotEmpty()) "$kept " else kept
                assertEquals("«$text» $steps con retraso $lag ($n)", left, app.text.toString())
                app.type("ab")
                assertEquals("«$text» $steps con retraso $lag ($n)", left + "ab", app.text.toString())
                app.deliver(all = true)
                app.type("a")
                assertEquals("«$text» $steps con retraso $lag ($n)", left + "aba", app.text.toString())
            }
        }
    }

    @Test fun `al reabrir el teclado sabe donde esta el cursor`() {
        val app = App(0, "nota")
        app.type(" larga de hoy")
        app.target.attach(app.info) // Android repite la información de cuando se abrió el campo.
        app.logic.start(FieldTraits(), app.target.position)
        assertTrue(app.target.moveCursor(-1))
        assertEquals("nota larga de ho".length, Selection.getSelectionStart(app.text))
    }

    @Test fun `el movimiento de otro se nota`() {
        val app = App(1).type("hola mundo ")
        app.deliver(all = true)
        app.tapAt(4)
        assertEquals("holas mundo ", app.type("s").text.toString())
        app.deliver(all = true)
        app.tapAt(0)
        assertEquals("Xholas mundo ", app.type("X").text.toString())
    }

    @Test fun `lo que seleccionan los demas no se confunde con lo que se iba a borrar`() {
        val app = App(0).type("uno dos tres")
        app.lazy = true
        app.logic.backspace(); app.step()
        app.logic.sweep(1); app.logic.sweepDone(); app.step()
        app.type("casa"); app.step()
        app.tapAt(8, 12)
        assertTrue("no se ha enterado de la selección", app.target.hasSelection())
        assertEquals("uno dos x", app.type("x").text.toString())
    }

    @Test fun `el cursor salta los emojis enteros`() {
        for (emoji in listOf("😀", "👨‍👩‍👧", "🇪🇸", "👍🏽", "❤️")) {
            val app = App(0, "a$emoji")
            assertTrue(app.target.moveCursor(-1))
            assertEquals(emoji, 1, Selection.getSelectionStart(app.text))
            assertTrue(app.target.moveCursor(1))
            assertEquals(emoji, 1 + emoji.length, Selection.getSelectionStart(app.text))
            assertFalse(app.target.moveCursor(1))
            app.target.moveCursor(-5)
            assertEquals(0, Selection.getSelectionStart(app.text))
        }
    }

    @Test fun `con texto seleccionado el cursor sale por su lado`() {
        for ((text, end, by, expected) in listOf(
            listOf("hola mundo", 4, 1, 5), listOf("😀 hola", 2, 1, 3), listOf("hola", 4, 1, 4), listOf("hola", 4, -1, 0),
        ).map { (a, b, c, d) -> Case(a as String, b as Int, c as Int, d as Int) }) {
            val app = App(0, text)
            Selection.setSelection(app.text, 0, end)
            app.target.observe(text.length, text.length, 0, end)
            assertTrue(app.target.moveCursor(by))
            assertEquals(text, expected, Selection.getSelectionStart(app.text))
            assertEquals(text, expected, Selection.getSelectionEnd(app.text))
        }
    }

    private data class Case(val text: String, val end: Int, val by: Int, val expected: Int)
}
