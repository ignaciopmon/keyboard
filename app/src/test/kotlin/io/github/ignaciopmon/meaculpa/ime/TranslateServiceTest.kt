package io.github.ignaciopmon.meaculpa.ime

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.inputmethodservice.InputMethodService
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import java.util.Random

/**
 * Traducir con el servicio de verdad: se tocan las teclas y se mira qué queda en la app, que avisa
 * del cursor como hace Android.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-w411dp-h891dp-port-420dpi")
class TranslateServiceTest {
    /** El campo de una app. Con [lag] mayor que cero, avisa del cursor con esos cambios de retraso. */
    private inner class Box(initial: String = "", type: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, options: Int = 0, val lag: Int = 0) {
        val text: Editable = Editable.Factory.getInstance().newEditable(initial).also { Selection.setSelection(it, it.length) }
        var info = EditorInfo().apply { inputType = type; imeOptions = options; initialSelStart = initial.length; initialSelEnd = initial.length }
        var actions = 0
        /** La ventana ya no es la que manda: Android tira lo que se le mande. */
        var dead = false
        /** No avisa de dónde está el cursor, ni al empezar ni después. */
        var mute = false
        private var depth = 0
        private var last = state()
        private val updates = ArrayDeque<Pair<List<Int>, List<Int>>>()

        val connection = object : BaseInputConnection(View(RuntimeEnvironment.getApplication()), true) {
            override fun getEditable() = text
            private fun run(change: () -> Boolean) = !dead && change().also { report() }
            override fun beginBatchEdit(): Boolean { depth++; return true }
            override fun endBatchEdit(): Boolean { if (--depth == 0) report(); return true }
            override fun commitText(t: CharSequence?, n: Int) = run { super.commitText(t, n) }
            override fun setComposingText(t: CharSequence?, n: Int) = run { super.setComposingText(t, n) }
            override fun setComposingRegion(a: Int, b: Int) = run { super.setComposingRegion(a, b) }
            override fun finishComposingText() = run { super.finishComposingText() }
            override fun deleteSurroundingText(a: Int, b: Int) = run { super.deleteSurroundingText(a, b) }
            override fun setSelection(a: Int, b: Int) = run { super.setSelection(a, b) }
            override fun performEditorAction(action: Int): Boolean { actions++; return true }
            override fun sendKeyEvent(event: KeyEvent) =
                event.action != KeyEvent.ACTION_DOWN || event.keyCode != KeyEvent.KEYCODE_ENTER || commitText("\n", 1)
        }

        private fun state() = listOf(Selection.getSelectionStart(text), Selection.getSelectionEnd(text),
            BaseInputConnection.getComposingSpanStart(text), BaseInputConnection.getComposingSpanEnd(text))

        fun report() {
            if (depth > 0) return
            val now = state()
            if (now != last && !mute) updates += last to now
            last = now
        }

        fun deliver(keep: Int = 0) {
            while (updates.size > keep) {
                val (old, new) = updates.removeFirst()
                service.onUpdateSelection(old[0], old[1], new[0], new[1], new[2], new[3])
            }
        }

        val composing get() = state().let { if (it[2] < 0) "" else text.substring(it[2], it[3]) }
        fun tapAt(position: Int) { Selection.setSelection(text, position); report(); deliver() }
    }

    private lateinit var service: MeaCulpaService
    private lateinit var method: InputMethodService.InputMethodImpl
    private lateinit var box: Box
    private val translator = FakeTranslator()
    private lateinit var settings: Settings

    @Before fun open() {
        Translator.replace(translator)
        // Aquí se prueba a traducir, no a corregir. El cerebro es el mismo en todas las pruebas.
        settings = Brain.get(RuntimeEnvironment.getApplication()).settings
        settings.prefs.edit().clear().commit()
        settings.correct = false
        settings.vibrate = false
        service = Robolectric.buildService(MeaCulpaService::class.java).create().get()
        method = service.onCreateInputMethodInterface() as InputMethodService.InputMethodImpl
        // Lo que haría el sistema al conectar el teclado.
        ReflectionHelpers.callInstanceMethod<Unit>(service.window, "setToken", ClassParameter.from(IBinder::class.java, Binder()))
        focus(Box())
    }

    @After fun close() = Translator.replace(null)

    private fun focus(to: Box) {
        box = to
        method.startInput(to.connection, to.info)
        ReflectionHelpers.setField(InputMethodService.InputMethodImpl::class.java, method, "mSystemCallingShowSoftInput", true)
        method.showSoftInput(0, null)
        idle()
        assertTrue(service.isInputViewShown)
    }

    private fun hide() {
        ReflectionHelpers.setField(InputMethodService.InputMethodImpl::class.java, method, "mSystemCallingHideSoftInput", true)
        method.hideSoftInput(0, null)
        idle(); box.deliver()
        assertFalse(service.isInputViewShown)
    }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private val deck: KeyboardDeck get() {
        fun look(view: View): KeyboardDeck? = view as? KeyboardDeck ?: (view as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { look(g.getChildAt(it)) } }
        return look(service.window!!.window!!.decorView)!!
    }
    private val bar get() = deck.bar as TranslateBar?
    private val field get() = opened!!.field
    private val opened get() = ReflectionHelpers.getField<Interpreter?>(service, "translation")

    private fun layout(wide: Float = 1f) {
        val metrics = service.resources.displayMetrics
        deck.measure(View.MeasureSpec.makeMeasureSpec((metrics.widthPixels * wide).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        deck.layout(0, 0, deck.measuredWidth, deck.measuredHeight)
    }

    private fun touch(view: View, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            MotionEvent.obtain(now, SystemClock.uptimeMillis(), action, x, y, 0).let { view.dispatchTouchEvent(it); it.recycle() }
            idle(20)
        }
        idle(60)
    }

    private fun press(id: String) {
        layout()
        val key = deck.keys.painter.keys.first { it.key.id == id }
        touch(deck.keys, key.cx, key.cy)
        box.deliver(box.lag)
    }

    /** < borra y | es Intro. */
    private fun type(text: String) { for (c in text) press(when (c) { ' ' -> "space"; '<' -> "backspace"; '|' -> "enter"; else -> c.toString() }) }

    private fun translate() { service.run(Shortcut.TRANSLATE); idle(); layout() }
    private fun answer() { translator.answer(); idle(); box.deliver(box.lag) }

    /** Lo primero que se ve o se lee en voz alta con [part]; con un = delante, que sea justo eso. */
    private fun label(part: String): View? {
        fun look(view: View): View? = when {
            view.visibility != View.VISIBLE -> null
            view is android.widget.TextView && (part in view.text || part == "=${view.text}") -> view
            view.contentDescription?.contains(part) == true -> view
            else -> (view as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { look(g.getChildAt(it)) } }
        }
        return look(deck.panel?.view ?: deck)
    }

    private fun click(part: String) { layout(); assertNotNull("No se ve «$part»", label(part)); label(part)!!.performClick(); idle(); layout() }

    // --- Escribir --------------------------------------------------------------------------------------

    @Test fun `la traduccion sale provisional y con Intro queda escrita`() {
        translate()
        type("hola")
        assertEquals("Hello", box.text.toString())
        assertEquals("todo es provisional", "Hello", box.composing)
        assertEquals("Hola", field.text)
        assertEquals(EnterAction.DONE, deck.keys.enterAction)
        type(" mundo")
        assertEquals("Hello world", box.composing)
        type("|")
        assertEquals("Hello world", box.text.toString())
        assertEquals("", box.composing)
        assertEquals("", field.text)
        assertEquals("con el campo vacío, Intro vuelve a ser el de la app", EnterAction.NEW_LINE, deck.keys.enterAction)
        type("adios")
        assertEquals("se separa de lo anterior", "Hello world Bye", box.text.toString())
        assertEquals("cada frase, por su lado", " Bye", box.composing)
        type("||")
        assertEquals("Hello world Bye\n", box.text.toString())
        assertNotNull(bar)
    }

    @Test fun `borrarlo todo quita lo provisional y nada mas`() {
        focus(Box("Nota: "))
        translate()
        type("hola<<<<")
        assertEquals("Nota: ", box.text.toString())
        type("<<")
        assertEquals("lo de la app no se borra desde la barra", "Nota: ", box.text.toString())
        type("casa")
        opened!!.clear(); idle(); box.deliver()
        assertEquals("Nota: ", box.text.toString())
        assertEquals("", field.text)
        type("mundo")
        assertEquals("Nota: World", box.text.toString())
    }

    @Test fun `con el campo vacio Intro hace lo de la app`() {
        focus(Box(type = InputType.TYPE_CLASS_TEXT, options = EditorInfo.IME_ACTION_SEND))
        translate()
        assertEquals(EnterAction.SEND, deck.keys.enterAction)
        type("hola|")
        assertEquals(0, box.actions)
        type("|")
        assertEquals(1, box.actions)
        assertEquals("Hello", box.text.toString())
    }

    @Test fun `mover el cursor donde ya no hay mas no repite la palabra`() {
        translate()
        type("hola")
        service.moveCursor(1)
        type("s")
        assertEquals("Holas", field.text)
    }

    @Test fun `los emojis y lo pegado van a la barra`() {
        translate()
        type("hola")
        service.insert("👍🏽")
        idle()
        assertEquals("Hola👍🏽", field.text)
        assertEquals("Hello👍🏽", box.text.toString())
        type("<")
        assertEquals("Hello", box.text.toString())
        service.insert(" mundo.\nadios amigo")
        idle()
        assertTrue(box.text.toString(), box.text.startsWith("Hello world."))
        type("|")
        val asked = translator.asked.size
        service.insert("🎉")
        idle()
        assertEquals("un emoji no se traduce", asked, translator.asked.size)
        assertTrue(box.text.endsWith("🎉"))
        assertEquals("🎉", field.text)
    }

    @Test fun `se puede retocar por el medio`() {
        translate()
        type("hola mundo")
        opened!!.moveTo(4)
        type("s")
        assertEquals("Holas mundo", field.text)
        type("<")
        service.moveCursor(-4)
        type("x")
        assertEquals("xhola mundo", field.text.lowercase())
        assertEquals("XHola world", box.text.toString())
        assertEquals("el cursor de la app, siempre al final", box.text.length, Selection.getSelectionStart(box.text))
    }

    // --- Respuestas que tardan ----------------------------------------------------------------------------

    @Test fun `solo hay una peticion a la vez y la siguiente es la ultima`() {
        translator.instant = false
        translate()
        type("hola mundo")
        assertEquals(listOf("H"), translator.asked)
        assertEquals("", box.text.toString())
        answer()
        assertEquals("sirve de adelanto", "H", box.text.toString())
        assertEquals("lo de en medio no se traduce", listOf("H", "Hola mundo"), translator.asked)
        answer()
        assertEquals("Hello world", box.text.toString())
        assertTrue(translator.waiting.isEmpty())
    }

    @Test fun `una respuesta vieja no pisa lo nuevo`() {
        translator.instant = false
        translate()
        type("hola")
        answer(); answer()
        assertEquals("Hello", box.text.toString())
        type("<<<<casa") // La primera petición, «Hol», sigue en el aire.
        assertEquals("", box.text.toString())
        assertEquals("Hol", translator.waiting.single().text)
        answer()
        assertEquals("no tiene nada que ver con lo de ahora", "", box.text.toString())
        answer()
        assertEquals("House", box.text.toString())
    }

    @Test fun `al cambiar de idioma se tira lo que estaba en camino`() {
        translator.instant = false
        translate()
        type("casa")
        answer(); answer()
        assertEquals("House", box.text.toString())
        type(" hola")
        val old = translator.waiting.removeFirst()
        opened!!.choose(source = false, "fr")
        assertEquals("fr", settings.translateTo)
        old.answer("OLD"); idle(); box.deliver()
        assertEquals("House", box.text.toString())
        answer()
        assertEquals("Housefr hellofr", box.text.toString())
        assertEquals("sigue siendo provisional", box.text.toString(), box.composing)
    }

    @Test fun `Intro sin esperar a la traduccion`() {
        translator.instant = false
        translate()
        type("hola")
        answer(); answer()
        type(" mundo|adios|casa")
        assertEquals("Casa", field.text)
        while (translator.waiting.isNotEmpty()) answer()
        assertEquals("Hello world Bye House", box.text.toString())
        assertEquals(" House", box.composing)
    }

    @Test fun `cerrar espera a la ultima traduccion`() {
        translator.instant = false
        translate()
        type("hola mundo")
        answer()
        translate()
        assertNotNull(bar)
        answer()
        assertNull(bar)
        assertEquals("Hello world", box.text.toString())
        assertEquals("", box.composing)
        assertTrue(translator.resting)
        type(" x")
        assertEquals("Hello world x", box.text.toString())
    }

    @Test fun `el traductor acaba de cerrarse mientras se busca un emoji`() {
        val ready = System.currentTimeMillis() + 10_000
        var emojis: Emojis? = null
        Emojis.load(service) { emojis = it }
        while (emojis == null && System.currentTimeMillis() < ready) { Thread.sleep(20); idle(1) }
        translator.instant = false
        translate()
        type("hola")
        answer()
        click("Cerrar la traducción")
        assertNotNull(opened)
        service.show(Place.EMOJI); idle()
        click("Buscar emojis")
        val search = deck.bar as EmojiSearchBar
        type("so")
        while (translator.waiting.isNotEmpty()) answer()
        assertNull(opened)
        assertEquals("Hello", box.text.toString())
        type("l")
        assertTrue("el buscador sigue ahí", deck.bar === search)
        assertEquals("sol", search.field.text)
        service.show(Place.KEYS); idle()
        assertNull(deck.bar)
        type(" x")
        assertEquals("Hello x", box.text.toString())
    }

    @Test fun `cerrar no espera para siempre`() {
        translator.instant = false
        translate()
        type("hola")
        answer(); answer()
        type(" mundo")
        translate()
        idle(3000)
        assertNull(bar)
        assertEquals("queda lo que se veía", "Hello", box.text.toString())
        while (translator.waiting.isNotEmpty()) answer()
        assertEquals("y si al final llega, se completa", "Hello world", box.text.toString())
        type(" y")
        assertEquals("Hello world y", box.text.toString())
    }

    @Test fun `esconder el teclado con una peticion en vuelo`() {
        translator.instant = false
        translate()
        type("hola")
        hide()
        assertEquals("nada de lo tecleado se pierde", "Hola", box.text.toString())
        while (translator.waiting.isNotEmpty()) answer()
        assertEquals("Hello", box.text.toString())
        assertEquals("", box.composing)
    }

    @Test fun `si la ultima traduccion falla queda lo tecleado, no un trozo`() {
        translator.instant = false
        translate()
        type("hola")
        answer(); answer()
        type(" mundo")
        assertEquals("Hello", box.text.toString())
        translator.broken = true
        hide()
        while (translator.waiting.isNotEmpty()) answer()
        assertEquals("Hola mundo", box.text.toString())
        assertEquals("", box.composing)
    }

    @Test fun `un espacio de mas no deshace la traduccion si la ultima falla`() {
        translator.instant = false
        translate()
        type("hola mundo")
        while (translator.waiting.isNotEmpty()) answer()
        type(" ")
        translator.broken = true
        hide()
        while (translator.waiting.isNotEmpty()) answer()
        assertEquals("Hello world", box.text.toString())
        assertEquals("", box.composing)
    }

    @Test fun `una traduccion vacia no se come la frase`() {
        translate()
        type("hola ")
        translator.empty = true
        type("mundo|")
        assertEquals("Hola mundo", box.text.toString())
        assertEquals("", field.text)
    }

    @Test fun `una traduccion que llega tarde no toca otra app`() {
        translator.instant = false
        translate()
        type("hola")
        val before = box
        val next = Box("Hola")
        focus(next)
        while (translator.waiting.isNotEmpty()) answer()
        assertEquals("Hola", next.text.toString())
        assertEquals("Hola", before.text.toString())
        assertNull(bar)
        type("x")
        assertEquals("Holax", next.text.toString())
    }

    @Test fun `ni lo que se haya escrito despues`() {
        translator.instant = false
        translate()
        type("hola")
        translate(); translate() // La segunda vez, sin esperar.
        assertNull(bar)
        type("s")
        while (translator.waiting.isNotEmpty()) answer()
        assertEquals("Holas", box.text.toString())
    }

    @Test fun `con avisos atrasados no se revuelve el texto`() {
        val random = Random(7)
        repeat(150) { n ->
            val lag = n % 4
            if (opened != null) { translate(); assertNull(bar) }
            focus(Box(lag = lag))
            translator.instant = n % 2 == 0
            translate()
            val sequence = String(CharArray(12) { "hola  <|"[random.nextInt(8)] })
            var phrase = ""
            val done = ArrayList<String>()
            for (c in sequence) {
                type(c.toString())
                if (!translator.instant && random.nextBoolean() && translator.waiting.isNotEmpty()) answer()
                when (c) {
                    '<' -> phrase = phrase.dropLast(1)
                    '|' -> if (phrase.isBlank()) done += "\n" else { done += phrase; phrase = "" }
                    else -> phrase += c
                }
            }
            // Un Intro con el campo vacío y algo pendiente no se sabe si llega antes: aquí no interesa.
            val now = field.text
            while (translator.waiting.isNotEmpty()) answer()
            box.deliver()
            val wanted = (done.filter { it != "\n" } + now).filter { it.isNotBlank() }.joinToString("") { FakeTranslator.say(it.trim()).lowercase() }.filter { it.isLetter() }
            assertEquals("«$sequence» con retraso $lag ($n)", wanted, box.text.toString().lowercase().filter { it.isLetter() })
        }
    }

    // --- La app también hace cosas ---------------------------------------------------------------------------

    @Test fun `tocar en otro sitio deja lo escrito y empieza otra frase`() {
        focus(Box("Uno dos"))
        translate()
        type("hola")
        assertEquals("Uno dos Hello", box.text.toString())
        box.tapAt(3)
        assertEquals("Uno dos Hello", box.text.toString())
        assertEquals("", box.composing)
        assertEquals("el cursor se queda donde se ha tocado", 3, Selection.getSelectionStart(box.text))
        assertEquals("", field.text)
        type("casa")
        assertEquals("Uno House dos Hello", box.text.toString())
    }

    @Test fun `tocar en otro sitio no pierde lo que aun no estaba traducido`() {
        focus(Box("Uno dos"))
        translate()
        translator.instant = false
        type("hola mu"); while (translator.waiting.isNotEmpty()) answer()
        type("ndo amigo")
        assertEquals("Uno dos Hello mu", box.text.toString())
        box.tapAt(3)
        assertEquals("Uno dos Hello mu", box.text.toString())
        assertEquals("lo que falta sigue en la barra", "mundo amigo", field.text)
        while (translator.waiting.isNotEmpty()) answer()
        type(" ")
        while (translator.waiting.isNotEmpty()) answer()
        assertEquals("Uno world friend dos Hello mu", box.text.toString())
    }

    @Test fun `tocar en otro sitio no pierde la frase que se dio por acabada a medio traducir`() {
        focus(Box("Uno dos"))
        translate()
        translator.instant = false
        type("hola"); while (translator.waiting.isNotEmpty()) answer()
        type(" amigo|casa")
        box.tapAt(3)
        while (translator.waiting.isNotEmpty()) answer()
        val text = box.text.toString()
        for (word in listOf("Hello", "friend", "ouse")) assertTrue("$word en «$text»", word in text)
    }

    @Test fun `la app envia el mensaje y vacia el campo`() {
        translate()
        type("hola")
        box.text.clear(); box.report(); box.deliver()
        assertEquals("", field.text)
        assertNotNull(bar)
        type("mundo")
        assertEquals("World", box.text.toString())
    }

    @Test fun `la app envia y reinicia el campo`() {
        translate()
        type("hola")
        box.text.clear(); box.report()
        restart()
        assertEquals("", field.text)
        type("mundo")
        assertEquals("World", box.text.toString())
    }

    private fun restart() {
        val end = if (box.mute) -1 else Selection.getSelectionStart(box.text)
        BaseInputConnection.removeComposingSpans(box.text)
        box.info = EditorInfo().apply { inputType = box.info.inputType; imeOptions = box.info.imeOptions; initialSelStart = end; initialSelEnd = end }
        method.restartInput(box.connection, box.info)
        idle(); box.report(); box.deliver()
    }

    @Test fun `si la app reinicia el mismo campo se sigue con la frase`() {
        translate()
        type("hola")
        restart()
        assertNotNull(bar)
        assertEquals("Hola", field.text)
        type(" mundo")
        assertEquals("Hola mundo", field.text)
        assertEquals("Hello world", box.text.toString())
        type("|")
        assertEquals("Hello world", box.text.toString())
    }

    @Test fun `la app reinicia el campo sin decir donde esta el cursor`() {
        translate()
        type("hola")
        box.mute = true
        restart()
        type(" mundo")
        assertEquals("nada repetido", "hello world", box.text.toString().lowercase())
    }

    @Test fun `la app olvida que el texto era provisional`() {
        translate()
        type("hola")
        BaseInputConnection.removeComposingSpans(box.text); box.report(); box.deliver()
        type(" mundo")
        assertEquals("Hello world", box.text.toString())
    }

    @Test fun `girar el movil no pierde ni duplica`() {
        translate()
        type("hola")
        for (turn in listOf(Configuration.ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_PORTRAIT)) {
            val land = turn == Configuration.ORIENTATION_LANDSCAPE
            RuntimeEnvironment.setQualifiers(if (land) "+land" else "+port")
            service.onConfigurationChanged(Configuration(service.resources.configuration))
            idle(); box.deliver()
            assertNotNull(bar)
            assertEquals("Hola", field.text.take(4))
            assertTrue(box.text.startsWith("Hello"))
            type(if (land) " mundo" else " casa")
        }
        assertEquals("Hello world house", box.text.toString())
        assertEquals("Hola mundo casa", field.text)
    }

    @Test fun `la app se recrea al girar`() {
        translate()
        type("hola")
        // La pantalla vieja ya no escucha; la nueva trae el texto que hubiera.
        box.dead = true
        focus(Box(box.text.toString()))
        assertNull(bar)
        assertEquals("Hello", box.text.toString())
        type("x")
        assertEquals("Hellox", box.text.toString())
    }

    @Test fun `cambiar el tema rehace la barra con la misma frase`() {
        translate()
        type("hola")
        val before = bar
        settings.theme = Theme.DARK
        idle()
        assertNotNull(bar)
        assertFalse(before === bar)
        type(" mundo")
        assertEquals("Hello world", box.text.toString())
    }

    @Test fun `cambiar un ajuste no saca el texto de la barra`() {
        translate()
        type("hola")
        settings.numberRow = true
        idle()
        type(" mundo")
        assertEquals("Hello world", box.text.toString())
        assertEquals("Hola mundo", field.text)
    }

    @Test fun `copiar, deshacer y seleccionar son cosa de la app`() {
        translate()
        type("hola")
        service.edit(Edit.SELECT_ALL)
        Selection.setSelection(box.text, 0, box.text.length) // Lo que haría la app.
        box.report(); box.deliver()
        assertEquals("Hello", box.text.toString())
        assertEquals("", box.composing)
        assertEquals("", field.text)
        type("casa")
        assertEquals("lo siguiente sustituye a lo seleccionado", "House", box.text.toString())
    }

    // --- Dónde se puede -----------------------------------------------------------------------------------------

    @Test fun `en contrasenas y numeros no se ofrece`() {
        for (type in listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_PHONE,
        )) {
            focus(Box(type = type))
            translate()
            assertNull(bar)
        }
        focus(Box(options = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING))
        translate()
        assertNotNull("en incógnito no se guarda nada: se puede", bar)
    }

    @Test fun `si el campo pasa a ser contrasena no se escribe en el`() {
        translate()
        type("hola")
        box.text.clear()
        box.info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; initialSelStart = 0; initialSelEnd = 0 }
        method.restartInput(box.connection, box.info)
        idle()
        assertNull(bar)
        assertEquals("", box.text.toString())
        type("x")
        assertEquals("x", box.text.toString())
    }

    @Test fun `en un idioma que el teclado no sabe no se sugiere`() {
        settings.translateFrom = "de"
        translate()
        type("hola")
        assertTrue(deck.strip.suggestions.words.isEmpty())
        assertEquals("Hello", box.text.toString())
    }

    // --- Idiomas y descargas ------------------------------------------------------------------------------------

    @Test fun `no baja nada sin que se lo pidan`() {
        translator.installed -= "es"
        translate()
        type("hola|")
        assertTrue(translator.downloads.isEmpty())
        assertEquals("Intro no se come la frase", "Hola", field.text)
        assertNotNull(label("Bajar español\u00A0↔\u00A0inglés (≈36\u00A0MB)"))
        click("=Bajar")
        assertEquals(listOf(setOf("es") to false), translator.downloads)
        assertNotNull(label("40 %"))
        translator.endDownload(); idle(); box.deliver()
        assertNull(label("40 %"))
        assertEquals("lo que esperaba se traduce", "Hello", box.text.toString())
        type("|")
        assertEquals("", field.text)
    }

    @Test fun `con datos moviles se pregunta`() {
        translator.installed -= "es"
        translator.network = Network.METERED
        translate()
        assertNotNull(label("datos móviles"))
        click("Esperar wifi")
        assertEquals(listOf(setOf("es") to true), translator.downloads)
        translator.percent = null
        idle(1500)
        assertNotNull(label("en cuanto haya wifi"))
        click("Cancelar")
        assertNotNull(label("datos móviles"))
        assertTrue(translator.waiting.isEmpty())
    }

    @Test fun `lo que espera al wifi lo sigue diciendo al volver a abrir`() {
        translator.installed -= "es"
        translator.network = Network.METERED
        translate()
        click("Esperar wifi")
        translator.percent = null
        translate()
        assertNull(bar)
        translate()
        assertEquals(setOf("es") to true, translator.downloads.last())
        assertNotNull(label("en cuanto haya wifi"))
    }

    @Test fun `el aviso de gastar datos se lee entero`() {
        translator.installed -= "es"
        translator.network = Network.METERED
        for (scale in listOf(1f, 1.3f)) {
            RuntimeEnvironment.setQualifiers("+w360dp")
            RuntimeEnvironment.setFontScale(scale)
            service.onConfigurationChanged(Configuration(service.resources.configuration))
            focus(Box())
            translate()
            repeat(2) { idle(); layout() }
            val note = (label("datos móviles") as android.widget.TextView).layout
            assertEquals("letra a $scale", 0, (0 until note.lineCount).sumOf(note::getEllipsisCount))
            picture("traducir-datos-360-$scale")
            translate()
        }
    }

    @Test fun `el aviso de gastar datos se lee a una mano y flotando`() {
        translator.installed -= "es"
        translator.network = Network.METERED
        RuntimeEnvironment.setQualifiers("+w360dp")
        for (scale in listOf(1f, 1.3f)) for (floating in listOf(false, true)) {
            RuntimeEnvironment.setFontScale(scale)
            service.onConfigurationChanged(Configuration(service.resources.configuration))
            settings.floating = floating
            settings.hand = Hand.LEFT
            settings.handWidth = Settings.MIN_HAND_WIDTH
            idle(1000)
            focus(Box())
            translate()
            // Mientras cambia de tamaño se mide con varios anchos.
            for (wide in listOf(1f, 0.6f, 1f)) { idle(); layout(wide) }
            picture("traducir-datos-estrecho-$scale-$floating")
            val note = label("datos móviles") as android.widget.TextView
            val lines = (0 until note.layout.lineCount).map { note.text.substring(note.layout.getLineStart(it), note.layout.getLineEnd(it)) }
            assertEquals("letra a $scale", 0, (0 until note.layout.lineCount).sumOf(note.layout::getEllipsisCount))
            assertTrue("se parten palabras: $lines", lines.dropLast(1).all { it.last().isWhitespace() })
            val texts = listOf(note, label("=Esperar wifi")!!, label("=Bajar")!!)
            for (button in texts.drop(1)) assertTrue("el texto y los botones se pisan", button.left >= note.right || button.top >= note.bottom)
            if (scale == 1f) for (name in listOf("=Español", "=Inglés")) {
                assertEquals("«$name» se corta", 0, (label(name) as android.widget.TextView).layout.getEllipsisCount(0))
            }
            for (view in texts) assertTrue("«${(view as android.widget.TextView).text}» se sale", view.left >= 0 && view.right <= (view.parent as View).width && view.bottom <= (view.parent as View).height)
            translate()
        }
    }

    @Test fun `sin red y sin sitio se dice`() {
        translator.installed -= "es"
        translator.network = Network.NONE
        translate()
        assertNotNull(label("Conéctate"))
        click("Reintentar")
        assertTrue("sin red ni lo intenta", translator.downloads.isEmpty())
        assertNotNull(label("Sin conexión"))
        translator.network = Network.METERED
        click("Reintentar")
        assertNotNull("antes de gastar datos, se pregunta", label("datos móviles"))
        opened!!.download(false); idle()
        translator.endDownload(Trouble.SPACE); idle(); layout()
        assertNotNull(label("No cabe"))
        translator.network = Network.FREE
        click("Reintentar")
        translator.endDownload(); idle()
        type("hola")
        assertEquals("Hello", box.text.toString())
    }

    @Test fun `cerrar sin haber podido traducir no pierde el texto`() {
        translator.installed -= "es"
        focus(Box("Nota:"))
        translate()
        type("hola")
        assertEquals("Nota:", box.text.toString())
        translate()
        assertNull(bar)
        assertEquals("Nota: Hola", box.text.toString())
    }

    @Test fun `si falla la traduccion se puede reintentar`() {
        translate()
        type("hola")
        translator.broken = true
        type(" mundo")
        assertEquals("Hello", box.text.toString())
        layout()
        assertNotNull(label("No he podido traducirlo"))
        translator.broken = false
        click("Reintentar")
        box.deliver()
        assertEquals("Hello world", box.text.toString())
        translator.broken = true
        type(" x|")
        assertEquals("con Intro tampoco se pierde", "Hola mundo x", field.text)
    }

    @Test fun `elegir idioma en la lista`() {
        translate()
        type("hola")
        click("Traducir a")
        assertTrue(deck.panel is LanguagePanel)
        assertNotNull("lo que falta por bajar se marca", label("Ruso, sin bajar"))
        click("Francés")
        assertNull(deck.panel)
        box.deliver()
        assertEquals("fr", settings.translateTo)
        assertEquals("Hellofr", box.text.toString())
        assertEquals(listOf("fr", "en", "es"), opened!!.recent)
        click("Traducir de")
        click("Francés")
        assertEquals("elegir el del otro lado es darles la vuelta", "fr" to "es", settings.translateFrom to settings.translateTo)
    }

    @Test fun `dar la vuelta traduce lo traducido`() {
        translate()
        type("hola")
        click("Intercambiar")
        box.deliver()
        assertEquals("en" to "es", settings.translateFrom to settings.translateTo)
        assertEquals("Hello", field.text)
        assertEquals("Helloes", box.text.toString())
        type("<")
        assertEquals("Hell", field.text)
        assertEquals("Helles", box.text.toString())
    }

    // --- Cómo se ve ----------------------------------------------------------------------------------------------

    private fun picture(name: String) {
        repeat(2) { idle(); layout() }
        val bitmap = Bitmap.createBitmap(deck.width, deck.height, Bitmap.Config.ARGB_8888)
        deck.draw(Canvas(bitmap))
        File("build/pictures").mkdirs()
        File("build/pictures/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val dp get() = service.resources.displayMetrics.density

    @Test fun `la barra en claro y en oscuro`() {
        settings.wallpaper = false
        for ((theme, mark) in listOf(Theme.LIGHT to "claro", Theme.DARK to "oscuro")) {
            settings.theme = theme
            focus(Box())
            translate()
            picture("traducir-vacia-$mark")
            assertEquals("la barra de Gboard mide 94 dp", 94f, bar!!.height / dp, 1f)
            type("hola mundo")
            picture("traducir-frase-$mark")
            assertEquals(94f, bar!!.height / dp, 1f)
            service.insert(", te escribo para contarte que mañana no puedo ir a la cena porque")
            picture("traducir-dos-lineas-$mark")
            val two = bar!!.height
            assertTrue(two > 94 * dp)
            service.insert(" tengo que trabajar hasta tarde y no sé a qué hora voy a salir de la oficina")
            picture("traducir-larga-$mark")
            assertEquals("no pasa de dos líneas", two, bar!!.height)
            click("Traducir a")
            picture("traducir-idiomas-$mark")
            service.show(Place.KEYS)
            translate()
        }
    }

    @Test fun `los avisos en claro y en oscuro`() {
        settings.wallpaper = false
        translator.installed -= "es"
        for ((theme, mark) in listOf(Theme.LIGHT to "claro", Theme.DARK to "oscuro")) {
            settings.theme = theme
            translator.network = Network.FREE
            focus(Box())
            translate()
            picture("traducir-bajar-$mark")
            translator.network = Network.METERED
            opened!!.retry()
            picture("traducir-datos-$mark")
            opened!!.download(false)
            picture("traducir-bajando-$mark")
            translator.endDownload(Trouble.NETWORK)
            picture("traducir-sin-red-$mark")
            translate()
        }
    }

    @Test fun `en horizontal la barra ocupa una linea`() {
        RuntimeEnvironment.setQualifiers("+w891dp-h411dp-land")
        service.onConfigurationChanged(Configuration(service.resources.configuration))
        settings.wallpaper = false
        settings.theme = Theme.LIGHT
        translate()
        type("hola mundo")
        picture("traducir-horizontal")
        assertTrue(bar!!.height < 50 * dp)
    }
}
