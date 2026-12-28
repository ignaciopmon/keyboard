package io.github.ignaciopmon.meaculpa.ime

import android.inputmethodservice.InputMethodService
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File
import java.time.Duration
import java.util.concurrent.Executor

/**
 * Escribir deprisa en una app ocupada. Cada pregunta a la app (qué hay escrito, si toca mayúscula…) deja el
 * teclado parado hasta que contesta: en las letras, los espacios y los borrados de siempre no puede haber ninguna.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-rES-w411dp-h891dp-port-420dpi")
class HasteServiceTest {
    /** El campo de una app que tarda [slow] en contestar y apunta quién la hace esperar. */
    private inner class Field(private val slow: Long = 0, initial: String = "", private val tells: Boolean = true) {
        val text: Editable = Editable.Factory.getInstance().newEditable(initial).also { Selection.setSelection(it, it.length) }
        private val later = Handler(Looper.getMainLooper())
        private var depth = 0
        private var last = state()
        val info = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            initialSelStart = initial.length; initialSelEnd = initial.length
            // Como hace TextView; hay apps que no lo cuentan.
            if (tells) setInitialSurroundingText(initial)
        }
        private fun state() = listOf(Selection.getSelectionStart(text), Selection.getSelectionEnd(text), BaseInputConnection.getComposingSpanStart(text), BaseInputConnection.getComposingSpanEnd(text))

        private fun <T> asked(what: String, answer: () -> T): T {
            if (Looper.myLooper() == Looper.getMainLooper()) { questions += what; if (slow > 0) Thread.sleep(slow) }
            return synchronized(text) { answer() }
        }
        private fun <T> told(change: () -> T): T = synchronized(text) { change() }.also { tell() }

        val connection = object : BaseInputConnection(View(RuntimeEnvironment.getApplication()), true) {
            override fun getEditable() = text
            override fun getTextBeforeCursor(length: Int, flags: Int) = asked("antes") { super.getTextBeforeCursor(length, flags) }
            override fun getTextAfterCursor(length: Int, flags: Int) = asked("después") { super.getTextAfterCursor(length, flags) }
            override fun getSelectedText(flags: Int) = asked("selección") { super.getSelectedText(flags) }
            override fun getCursorCapsMode(type: Int) = asked("mayúscula") { super.getCursorCapsMode(type) }
            override fun getSurroundingText(before: Int, after: Int, flags: Int) = asked("alrededor") { super.getSurroundingText(before, after, flags) }
            override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? = asked("todo") { super.getExtractedText(request, flags) }
            override fun beginBatchEdit(): Boolean { depth++; return true }
            override fun endBatchEdit(): Boolean { depth--; tell(); return depth > 0 }
            override fun commitText(t: CharSequence?, n: Int) = told { super.commitText(t, n) }
            override fun setComposingText(t: CharSequence?, n: Int) = told { super.setComposingText(t, n) }
            override fun setComposingRegion(a: Int, b: Int) = told { super.setComposingRegion(a, b) }
            override fun finishComposingText() = told { super.finishComposingText() }
            override fun deleteSurroundingText(a: Int, b: Int) = told { super.deleteSurroundingText(a, b) }
            override fun setSelection(a: Int, b: Int) = told { super.setSelection(a, b) }
        }

        private fun tell() {
            if (depth > 0) return
            val old = last
            val new = state()
            last = new
            if (new != old) later.postDelayed({ if (field === this) service.onUpdateSelection(old[0], old[1], new[0], new[1], new[2], new[3]) }, 40)
        }
    }

    /** Lo que se le ha preguntado a la app con el teclado esperando. */
    private val questions = ArrayList<String>()
    private lateinit var service: MeaCulpaService
    private lateinit var method: InputMethodService.InputMethodImpl
    private lateinit var field: Field
    private lateinit var brain: Brain

    /** Lo que mide la máquina de Java: no está en Android, así que se llama por su nombre. */
    private val bean = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
    private val gauge = Class.forName("com.sun.management.ThreadMXBean")
    private val cpuTime = gauge.getMethod("getCurrentThreadCpuTime")
    private val allocated = gauge.getMethod("getThreadAllocatedBytes", Long::class.java)
    private fun cpu() = cpuTime.invoke(bean) as Long
    private fun bytes() = allocated.invoke(bean, Thread.currentThread().id) as Long

    @Before fun open() {
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
        brain = Brain.get(RuntimeEnvironment.getApplication())
        val deadline = System.currentTimeMillis() + 20_000
        while (brain.sources.isEmpty() && System.currentTimeMillis() < deadline) { Thread.sleep(20); pass(1) }
        assertTrue(brain.sources.isNotEmpty())
        brain.settings.prefs.edit().clear().commit()
        brain.settings.vibrate = false
        brain.forget(); brain.clearPersonal()
        // Teclados de otras pruebas que nadie cerró: pondrían al día lo aprendido a la vez que este, y aquí se mide.
        ReflectionHelpers.getField<MutableSet<*>>(brain, "listeners").clear()
        service = Robolectric.buildService(MeaCulpaService::class.java).create().get()
        method = service.onCreateInputMethodInterface() as InputMethodService.InputMethodImpl
        ReflectionHelpers.callInstanceMethod<Unit>(service.window, "setToken", ClassParameter.from(IBinder::class.java, Binder()))
    }

    @After fun close() = service.onDestroy()

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun focus(to: Field) {
        field = to
        method.startInput(to.connection, to.info)
        ReflectionHelpers.setField(InputMethodService.InputMethodImpl::class.java, method, "mSystemCallingShowSoftInput", true)
        method.showSoftInput(0, null)
        pass(50)
        assertTrue(service.isInputViewShown)
    }

    private fun views(root: View): Sequence<View> =
        sequenceOf(root) + if (root is ViewGroup) (0 until root.childCount).asSequence().flatMap { views(root.getChildAt(it)) } else emptySequence()
    private val deck by lazy { views(service.window.window!!.decorView).filterIsInstance<KeyboardDeck>().first() }

    private fun at(c: Char) = deck.keys.painter.keys.first { it.key.id == when (c) { ' ' -> "space"; '<' -> "backspace"; else -> c.toString() } }.let { it.cx to it.cy }

    private fun send(action: Int, vararg fingers: Pair<Int, Char>) {
        val now = SystemClock.uptimeMillis()
        val ids = Array(fingers.size) { i -> MotionEvent.PointerProperties().apply { id = fingers[i].first; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val spots = Array(fingers.size) { i -> MotionEvent.PointerCoords().apply { at(fingers[i].second).let { x = it.first; y = it.second }; pressure = 1f; size = 1f } }
        MotionEvent.obtain(now, now, action, fingers.size, ids, spots, 0, 0, 1f, 1f, 0, 0, 0, 0).let { deck.keys.dispatchTouchEvent(it); it.recycle() }
    }

    private class Cost(val questions: Int, val cpu: Long, val bytes: Long)

    private fun <T> cost(into: MutableList<Cost>, block: () -> T): T {
        val asked = questions.size
        val bytes = bytes()
        val cpu = cpu()
        val out = block()
        into += Cost(questions.size - asked, cpu() - cpu, bytes() - bytes)
        return out
    }

    /** Lo que ha costado cada pulsación, según lo que hace. */
    private class Bill {
        val letters = ArrayList<Cost>()
        val spaces = ArrayList<Cost>()
        val erasures = ArrayList<Cost>()
        /** Borrar que ha devuelto lo tecleado antes de corregir: cambia texto ya escrito y sí se comprueba. */
        val undos = ArrayList<Cost>()
        val rest = ArrayList<Cost>()
    }

    /** Teclea [text]; «<» es borrar. Entre tecla y tecla pasa lo que tardan dos pulgares con prisa. */
    private fun type(text: String, bill: Bill = Bill()) {
        for (c in text) {
            val before = field.text.toString()
            val cost = ArrayList<Cost>()
            cost(cost) { send(MotionEvent.ACTION_DOWN, 0 to c); send(MotionEvent.ACTION_UP, 0 to c) }
            when {
                c == ' ' -> bill.spaces
                c != '<' -> bill.letters
                field.text.toString() == before.dropLast(1) -> bill.erasures
                else -> bill.undos
            } += cost
            cost(bill.rest) { pass(70) }
        }
    }

    private val lines = File("src/test/resources/frases-es.txt").readLines().map { line -> line.lowercase().filter { it == ' ' || it in 'a'..'z' || it == 'ñ' } }

    /** Frases con sus borrados: de una letra a medio escribir, de un espacio y de una palabra ya cerrada. */
    private fun script(from: Int, count: Int) = lines.drop(from).take(count).mapIndexed { i, line ->
        val last = line.trim().last()
        line.trim() + when (i % 3) { 0 -> "<$last "; 1 -> " < "; else -> " <<$last " }
    }.joinToString("")

    @Test fun `ni letras ni espacios ni borrados esperan a la app`() {
        focus(Field())
        type(script(0, 12))
        val bill = Bill()
        type(script(12, Integer.getInteger("lines", 30)), bill)
        println("pulsación | veces | preguntas a la app: media, máximo | CPU en µs: p50, p95, p99 | KB reservados: media")
        for ((name, costs) in listOf("letra" to bill.letters, "espacio" to bill.spaces, "borrar" to bill.erasures, "deshacer una corrección" to bill.undos, "entre teclas" to bill.rest)) {
            if (costs.isEmpty()) continue
            val cpu = costs.map { it.cpu / 1000 }.sorted()
            fun p(q: Double) = cpu[((cpu.size - 1) * q).toInt()]
            println("%s | %d | %.2f, %d | %d, %d, %d | %.1f".format(name, costs.size, costs.map { it.questions }.average(), costs.maxOf { it.questions }, p(.5), p(.95), p(.99), costs.map { it.bytes / 1024.0 }.average()))
        }
        fun asked(costs: List<Cost>) = costs.sumOf { it.questions }
        assertEquals("letras que esperan a la app", 0, asked(bill.letters))
        assertEquals("espacios que esperan a la app", 0, asked(bill.spaces))
        assertEquals("borrados que esperan a la app", 0, asked(bill.erasures))
        assertEquals("esperas entre tecla y tecla", 0, asked(bill.rest))
        assertTrue("al deshacer se lee una vez, por delante y por detrás", bill.undos.all { it.questions <= 2 })
    }

    @Test fun `abrir el teclado no espera a la app`() {
        for (tells in listOf(true, false)) {
            val costs = ArrayList<Cost>()
            repeat(20) { i ->
                val to = Field(initial = "Lo que ya había escrito, número $i ", tells = tells)
                cost(costs) { focus(to) }
                assertEquals("con «${to.text}» toca minúscula", Shift.OFF, deck.keys.shift)
                type("ya ")
                assertEquals("Lo que ya había escrito, número $i ya ", to.text.toString())
            }
            val cpu = costs.drop(5).map { it.cpu / 1000 }.sorted()
            println("abrir, ${if (tells) "contando" else "sin contar"} la app qué hay: ${costs.maxOf { it.questions }} preguntas, ${cpu[cpu.size / 2]} µs, ${costs.drop(5).map { it.bytes / 1024 }.average().toInt()} KB")
            assertEquals("al abrir", 0, costs.sumOf { it.questions })
        }
    }

    @Test fun `al abrir junto a una palabra se ofrece cambiarla sin esperar a la app`() {
        for (tells in listOf(true, false)) {
            focus(Field(slow = 5, initial = "Hola que", tells = tells))
            val until = System.currentTimeMillis() + 5_000
            while (deck.strip.suggestions.typed != "que" && System.currentTimeMillis() < until) { Thread.sleep(5); pass(1) }
            assertEquals("que", deck.strip.suggestions.typed)
            assertTrue("${deck.strip.suggestions.words}", "qué" in deck.strip.suggestions.words)
            assertEquals(emptyList<String>(), questions)
            type("rida ")
            assertEquals("Hola querida ", field.text.toString())
        }
    }

    @Test fun `si la app reinicia el campo a media palabra tampoco se la espera`() {
        for (tells in listOf(true, false)) {
            focus(Field(initial = "Voy a ", tells = tells))
            type("cas")
            pass(400)
            questions.clear()
            field = Field(slow = 5, initial = field.text.toString(), tells = tells)
            method.restartInput(field.connection, field.info)
            assertEquals(emptyList<String>(), questions)
            val until = System.currentTimeMillis() + 5_000
            while (deck.strip.suggestions.typed != "cas" && System.currentTimeMillis() < until) { Thread.sleep(5); pass(1) }
            type("a ")
            assertEquals("Voy a casa ", field.text.toString())
            assertEquals(emptyList<String>(), questions)
        }
    }

    /** Aquí sí se espera: es la única manera de acertar con la primera letra. */
    @Test fun `escribir antes de que la app conteste no cambia la mayúscula`() {
        ReflectionHelpers.getField<EditorTarget>(service, "target").background = Executor { }
        for ((initial, guess, expected) in listOf(
            Triple("", 0, "Hola que tal"),
            Triple("Ya. ", 0, "Ya. Hola que tal"),
            Triple("Ya ", 0, "Ya hola que tal"),
            Triple("Ya ", InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, "Ya hola que tal"),
        )) {
            focus(Field(initial = initial, tells = false).also { it.info.initialCapsMode = guess })
            questions.clear()
            type("hola que tal")
            assertEquals(expected, field.text.toString())
            assertEquals("se pregunta una vez, por delante y por detrás", 2, questions.size)
        }
    }

    @Test fun `una app que tarda en contestar no retrasa la escritura`() {
        focus(Field(slow = 30, initial = "Hola. "))
        questions.clear()
        val start = System.nanoTime()
        type("esto va deprisa y sin parar< <r ")
        println("esperando a la app: ${questions.size * 30} ms de ${(System.nanoTime() - start) / 1_000_000}")
        assertEquals("Hola. Esto va deprisa y sin parar ", field.text.toString())
        assertEquals(emptyList<String>(), questions)
    }

    @Test fun `a dos pulgares no se pierde ni se cambia de orden ninguna letra`() {
        brain.settings.correct = false
        focus(Field(slow = 5))
        val text = lines.take(6).joinToString(" ") { it.trim() }.trim()
        var finger = 0
        var before: Char? = null
        // Cada pulgar baja antes de que se levante el otro.
        for (c in text) {
            val last = before
            if (last == null) send(MotionEvent.ACTION_DOWN, finger to c) else {
                send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), finger to last, 1 - finger to c)
                pass(15)
                send(MotionEvent.ACTION_POINTER_UP, finger to last, 1 - finger to c)
                finger = 1 - finger
            }
            before = c
            pass(25)
        }
        send(MotionEvent.ACTION_UP, finger to before!!)
        pass(500)
        assertEquals(text, field.text.toString().lowercase())
    }
}
