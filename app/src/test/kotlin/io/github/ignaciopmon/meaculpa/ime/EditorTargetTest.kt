package io.github.ignaciopmon.meaculpa.ime

import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import io.github.ignaciopmon.meaculpa.core.Before
import io.github.ignaciopmon.meaculpa.core.Blame
import io.github.ignaciopmon.meaculpa.core.Decoder
import io.github.ignaciopmon.meaculpa.core.Expectation
import io.github.ignaciopmon.meaculpa.core.FieldTraits
import io.github.ignaciopmon.meaculpa.core.Geometry
import io.github.ignaciopmon.meaculpa.core.InputListener
import io.github.ignaciopmon.meaculpa.core.InputLogic
import io.github.ignaciopmon.meaculpa.core.LETTERS
import io.github.ignaciopmon.meaculpa.core.LearningStats
import io.github.ignaciopmon.meaculpa.core.Source
import io.github.ignaciopmon.meaculpa.core.Suggestions
import io.github.ignaciopmon.meaculpa.core.TouchModel
import io.github.ignaciopmon.meaculpa.core.TypingMemory
import io.github.ignaciopmon.meaculpa.core.context
import io.github.ignaciopmon.meaculpa.core.dictionary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.Random
import java.util.concurrent.Executor

/** La escritura contra las reglas de verdad de Android, con los avisos del cursor llegando tarde. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditorTargetTest {
    /** Campo que avisa de cada cambio con [lag] pulsaciones de retraso, como una app ocupada. Si es un [chat], Intro envía. */
    private class App(private val lag: Int, initial: String = "", chat: Boolean = false, decoder: Decoder? = null) : InputListener {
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
            /** Las teclas esperan su turno en otra cola: la primera pregunta se les adelanta. */
            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_ENTER) waiting = true
                return true
            }
            override fun performEditorAction(action: Int): Boolean { sent += text.toString(); text.clear(); report(); return true }
            override fun getTextBeforeCursor(n: Int, flags: Int) = super.getTextBeforeCursor(n, flags).also {
                if (waiting) { waiting = false; commitText("\n", 1) }
            }
        }
        private var waiting = false
        val sent = ArrayList<String>()
        val target = EditorTarget({ connection }, {})
        val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; if (chat) imeOptions = EditorInfo.IME_ACTION_SEND; initialSelStart = initial.length; initialSelEnd = initial.length }
        val logic = InputLogic(target, TypingMemory({ LETTERS }, TouchModel(), LearningStats()), this) { decoder }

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
                when (c) {
                    '<' -> logic.backspace()
                    '\n' -> logic.enter()
                    else -> logic.type(c.toString(), null, 1000L * ++keys)
                }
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

    @Test fun `ni una app que se queda parada varios segundos`() {
        val random = Random(14)
        repeat(300) { n ->
            val sequence = String(CharArray(90) { "aabe  aeb<,"[random.nextInt(11)] })
            for (lag in listOf(20, 40, 80, 1000)) for (lazy in listOf(false, true)) {
                val app = App(lag).also { it.lazy = lazy }
                // Un fotograma suelto entre medias: lo que cuenta ya es viejo.
                sequence.chunked(17).forEach { app.type(it); app.step() }
                app.deliver(all = true)
                assertEquals("«$sequence» con retraso $lag ($n)", plain(sequence), app.text.toString())
                assertEquals("«$sequence» con retraso $lag ($n)", app.text.length, app.target.position)
                // Y sigue sabiendo cuándo lo mueven de verdad.
                app.tapAt(0)
                assertEquals("x" + plain(sequence), app.type("x").text.toString())
            }
        }
    }

    @Test fun `la tecla intro de verdad tampoco lo revuelve`() {
        val random = Random(12)
        repeat(1500) { n ->
            val sequence = String(CharArray(14) { "aab  <\n\n"[random.nextInt(8)] })
            for (lag in 0..3) {
                val app = App(lag).type(sequence)
                assertEquals("«$sequence» con retraso $lag ($n)", plain(sequence), app.text.toString())
                assertEquals("«$sequence» con retraso $lag ($n)", app.text.length, app.target.position)
            }
        }
    }

    @Test fun `lo que se teclea nada mas enviar no se mezcla con lo de antes`() {
        val random = Random(13)
        repeat(2500) { n ->
            val sequence = String(CharArray(14) { "aab  <\n"[random.nextInt(7)] })
            for (lag in 0..3) {
                val app = App(lag, chat = true).type(sequence)
                assertEquals("«$sequence» con retraso $lag ($n)", sequence.split('\n').map(::plain), app.sent + app.text.toString())
                assertEquals("«$sequence» con retraso $lag ($n)", app.text.length, app.target.position)
            }
        }
    }

    @Test fun `enviar con todo seleccionado tampoco lo mezcla`() {
        for (lag in 0..3) {
            val app = App(lag, chat = true).type("hola que tal")
            app.tapAt(0, 12)
            app.type("\nbien y tu")
            assertEquals(listOf("hola que tal"), app.sent.toList())
            assertEquals("bien y tu", app.text.toString())
            assertEquals("con retraso $lag", app.text.length, app.target.position)
        }
    }

    @Test fun `tocar por donde el cursor acaba de pasar es moverlo`() {
        val decoder = Decoder(Geometry(LETTERS), listOf(Source(dictionary("es"))))
        for (lag in 0..3) {
            // Al cambiar «cassa» por «casa» y poner el espacio el cursor acaba donde estaba, y de lo de en medio no avisa nadie.
            val app = App(lag, decoder = decoder).type("mi cassa ")
            assertEquals("mi casa ", app.text.toString())
            app.deliver(all = true)
            // Le ha dado tiempo a comprobar lo que hay escrito: antes de borrarlo ya no lo vuelve a mirar.
            app.target.background = Executor { it.run() }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
            app.tapAt(7)
            assertEquals("con retraso $lag", 7, app.target.position)
            app.type("<")
            assertEquals("con retraso $lag", "mi cas ", app.text.toString())
        }
    }

    // --- Intro ---------------------------------------------------------------------------------------

    /** Lo que le llega a la app al pulsar Intro en un campo así. */
    private fun EditorInfo.enter(held: Boolean = false, mode: EnterMode = EnterMode.SEND): String {
        val got = ArrayList<String>()
        val connection = object : BaseInputConnection(View(RuntimeEnvironment.getApplication()), true) {
            override fun performEditorAction(action: Int) = got.add("acción $action")
            override fun commitText(text: CharSequence?, cursor: Int) = got.add("texto ${text.toString().replace("\n", "↵")}")
            override fun sendKeyEvent(event: KeyEvent): Boolean {
                assertEquals("como las de un teclado en pantalla", KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE, event.flags)
                if (event.keyCode == KeyEvent.KEYCODE_ENTER) got.add((if (event.isShiftPressed) "⇧" else "") + if (event.action == KeyEvent.ACTION_DOWN) "↓" else "↑")
                return true
            }
        }
        val target = EditorTarget({ connection }, { got.add("suelta $it") }) { mode }
        target.attach(this)
        if (held) target.holdEnter() else target.enter()
        return got.joinToString(" ")
    }

    private fun box(type: Int, options: Int = 0, label: String? = null) = EditorInfo().apply {
        inputType = type; imeOptions = options; actionLabel = label; actionId = if (label != null) 77 else 0
    }

    /** Tocar y mantener enviando siempre, y tocar y mantener según el campo. */
    private val modes = listOf(EnterMode.SEND, EnterMode.APP)
    private fun EditorInfo.all() = modes.flatMap { mode -> listOf(false, true).map { enter(it, mode) } }
    private fun EditorInfo.icons() = modes.flatMap { mode -> EnterKey(this, mode).let { listOf(it.shown, it.held) } }

    private val line = InputType.TYPE_CLASS_TEXT
    private val lines = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
    private val web = lines or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT
    private val quiet = EditorInfo.IME_FLAG_NO_ENTER_ACTION
    private val key = "↓ ↑"
    private val shifted = "⇧↓ ⇧↑"
    private val text = "texto ↵"

    @Test fun `con una accion declarada intro la hace aunque quepan varias lineas`() {
        for ((id, icon) in listOf(EditorInfo.IME_ACTION_SEND to EnterAction.SEND, EditorInfo.IME_ACTION_GO to EnterAction.GO, EditorInfo.IME_ACTION_SEARCH to EnterAction.SEARCH)) {
            val field = box(lines, id or quiet)
            // Un buscador al que se le olvidó decir que es de una línea no quiere párrafos con ningún ajuste.
            val send = icon == EnterAction.SEND
            assertEquals(listOf("acción $id", text) + if (send) listOf(text, "acción $id") else listOf("acción $id", text), field.all())
            assertEquals(listOf(icon, EnterAction.NEW_LINE) + if (send) listOf(EnterAction.NEW_LINE, icon) else listOf(icon, EnterAction.NEW_LINE), field.icons())
            // Así lo piden Compose y React Native: sin la marca, la app quiere la acción en los dos casos.
            assertEquals(listOf("acción $id", text, "acción $id", text), box(lines, id).all())
        }
    }

    @Test fun `la accion que pone Android por su cuenta no cuenta`() {
        for (id in listOf(EditorInfo.IME_ACTION_DONE, EditorInfo.IME_ACTION_NEXT, EditorInfo.IME_ACTION_NONE, EditorInfo.IME_ACTION_UNSPECIFIED)) {
            val field = box(lines, id or quiet)
            assertEquals(listOf(key, shifted, text, key), field.all())
            assertTrue(field.icons().toString(), field.icons().all { it == EnterAction.NEW_LINE })
        }
        assertEquals("pero en un campo sin la marca es de la app", "acción 6", box(lines, EditorInfo.IME_ACTION_DONE).enter())
    }

    @Test fun `en una sola linea no hay salto que dar`() {
        val field = box(line, EditorInfo.IME_ACTION_NEXT)
        assertEquals(List(4) { "acción 5" }, field.all())
        assertEquals(listOf(EnterAction.NEXT, null, EnterAction.NEXT, null), field.icons())
        assertEquals("sin acción, la tecla: un formulario la entiende", List(4) { key }, box(line).all())
        assertEquals(key, box(InputType.TYPE_CLASS_NUMBER, EditorInfo.IME_ACTION_NONE).enter(held = true))
        // Un chat que dice ser de una línea para que se vea su «enviar».
        assertEquals(listOf("acción 4", text, "acción 4", text), box(line, EditorInfo.IME_ACTION_SEND).all())
        // En una contraseña no se vería.
        assertEquals(List(4) { "acción 4" }, box(line or InputType.TYPE_TEXT_VARIATION_PASSWORD, EditorInfo.IME_ACTION_SEND).all())
    }

    @Test fun `en la web el salto a mano va con mayus`() {
        assertEquals(listOf(key, shifted, key, shifted), box(web, EditorInfo.IME_ACTION_NONE).all())
        assertEquals(listOf("acción 4", shifted, "acción 4", shifted), box(web, EditorInfo.IME_ACTION_SEND).all())
        // Firefox.
        val gecko = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT or InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE
        assertEquals(listOf(key, shifted, key, shifted), box(gecko, EditorInfo.IME_ACTION_NONE).all())
        assertEquals("una caja de búsqueda no tiene líneas", listOf(EnterAction.SEARCH, null), box(gecko, EditorInfo.IME_ACTION_SEARCH).icons().take(2))
    }

    @Test fun `en un terminal es siempre la tecla`() {
        assertEquals(listOf(key, shifted, key, shifted), box(InputType.TYPE_NULL).all())
    }

    @Test fun `el boton propio de la app lleva su numero`() {
        assertEquals("acción 77", box(line, label = "Pagar").enter())
        val field = box(lines, EditorInfo.IME_ACTION_DONE or quiet, "Publicar")
        assertEquals(listOf("acción 77", text, text, "acción 77"), field.all())
        assertEquals(EnterAction.GO, EnterKey(field, EnterMode.SEND).shown)
    }

    @Test fun `volver a poner una tilde atras no se toma por un movimiento de otro`() {
        for (lag in 0..3) {
            val view = Expectation(dictionary("es"), context("es"), null)
            val app = App(lag, decoder = Decoder(Geometry(LETTERS), listOf(Source(view.dictionary, view = view))))
            // Si se tomara por ajeno, se olvidaría la palabra de delante y la tilde siguiente no se pondría.
            assertEquals("con retraso $lag", "qué haces hoy. cómo estás? no sé dónde está ",
                app.type("que haces hoy. como estas <? no se donde esta ").text.toString())
            app.deliver(all = true)
            assertEquals("con retraso $lag", "qué haces hoy. cómo estás? no sé donde esta", app.type("<").text.toString())
        }
    }

    @Test fun `las tildes que se ponen no dependen de lo que tarden los avisos`() {
        val view = Expectation(dictionary("es"), context("es"), null)
        val decoder = Decoder(Geometry(LETTERS), listOf(Source(view.dictionary, view = view)))
        val words = "que haces como estas no se donde esta tu el mi si hoy vives".split(' ')
        for (seed in 0L until 20) {
            val random = Random(seed)
            val sequence = buildString {
                repeat(12) {
                    append(words[random.nextInt(words.size)]).append("     ,.?"[random.nextInt(8)])
                    if (random.nextInt(4) == 0) append("<".repeat(1 + random.nextInt(5)))
                }
            }
            val right = App(0, decoder = decoder).type(sequence).text.toString()
            for (lag in 1..4) assertEquals("«$sequence» con retraso $lag", right, App(lag, decoder = decoder).type(sequence).text.toString())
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
