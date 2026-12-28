package io.github.ignaciopmon.meaculpa.ime

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.inputmethodservice.InputMethodService
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.speech.SpeechRecognizer
import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import io.github.ignaciopmon.meaculpa.core.KeyKind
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
import org.robolectric.shadows.ShadowSpeechRecognizer
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File
import java.time.Duration

/**
 * Lo que pasa cuando dos cosas del teclado coinciden: dictar mientras se traduce, buscar un emoji
 * mientras se cierra la traducción, cambiar de campo con algo en la tira…
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-rES-w411dp-h891dp-port-420dpi")
class CrossingsServiceTest {
    /** El campo de una app: agrupa los cambios y avisa de ellos un poco más tarde. */
    private inner class Field(type: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE) {
        val text: Editable = Editable.Factory.getInstance().newEditable("").also { Selection.setSelection(it, 0) }
        private val later = Handler(Looper.getMainLooper())
        private var depth = 0
        private var last = state()
        val info = info(type)

        private fun info(type: Int) = EditorInfo().apply { inputType = type; initialSelStart = Selection.getSelectionStart(text); initialSelEnd = Selection.getSelectionEnd(text) }
        private fun state() = listOf(Selection.getSelectionStart(text), Selection.getSelectionEnd(text), BaseInputConnection.getComposingSpanStart(text), BaseInputConnection.getComposingSpanEnd(text))

        val connection = object : BaseInputConnection(View(RuntimeEnvironment.getApplication()), true) {
            override fun getEditable() = text
            private fun run(change: () -> Boolean) = change().also { tell() }
            override fun beginBatchEdit(): Boolean { depth++; return true }
            override fun endBatchEdit(): Boolean { depth--; tell(); return depth > 0 }
            override fun commitText(t: CharSequence?, n: Int) = run { super.commitText(t, n) }
            override fun setComposingText(t: CharSequence?, n: Int) = run { super.setComposingText(t, n) }
            override fun setComposingRegion(a: Int, b: Int) = run { super.setComposingRegion(a, b) }
            override fun finishComposingText() = run { super.finishComposingText() }
            override fun deleteSurroundingText(a: Int, b: Int) = run { super.deleteSurroundingText(a, b) }
            override fun setSelection(a: Int, b: Int) = run { super.setSelection(a, b) }
        }

        fun tell() {
            if (depth > 0) return
            val old = last
            last = state()
            val new = last
            if (new != old) later.postDelayed({ if (field === this) service.onUpdateSelection(old[0], old[1], new[0], new[1], new[2], new[3]) }, 15)
        }

        /** Lo que hace una app de mensajes al enviar: vacía el campo, y Android vuelve a empezar en él. */
        fun send() {
            BaseInputConnection.removeComposingSpans(text)
            text.clear(); Selection.setSelection(text, 0)
            last = state()
            method.restartInput(connection, info(info.inputType))
            pass(50)
        }
    }

    private lateinit var service: MeaCulpaService
    private lateinit var method: InputMethodService.InputMethodImpl
    private lateinit var field: Field
    private lateinit var settings: Settings
    private lateinit var brain: Brain
    private val translator = FakeTranslator()
    private val text get() = field.text.toString()

    @Before fun open() {
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
        Translator.replace(translator)
        ShadowSpeechRecognizer.reset()
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        brain = Brain.get(RuntimeEnvironment.getApplication())
        until { brain.sources.isNotEmpty() }
        settings = brain.settings
        settings.prefs.edit().clear().commit()
        settings.vibrate = false
        brain.forget(); brain.clearPersonal()
        var emojis: Emojis? = null
        Emojis.load(RuntimeEnvironment.getApplication()) { emojis = it }
        until { emojis != null }
        service = Robolectric.buildService(MeaCulpaService::class.java).create().get()
        shadowOf(service.application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        method = service.onCreateInputMethodInterface() as InputMethodService.InputMethodImpl
        ReflectionHelpers.callInstanceMethod<Unit>(service.window, "setToken", ClassParameter.from(IBinder::class.java, Binder()))
        focus(Field())
    }

    @After fun close() { service.onDestroy(); Translator.replace(null) }

    private fun until(ready: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 20_000
        while (!ready() && System.currentTimeMillis() < deadline) { Thread.sleep(20); pass(1) }
        assertTrue(ready())
    }

    private fun focus(to: Field) {
        field = to
        method.startInput(to.connection, to.info)
        show()
    }

    private fun show() {
        ReflectionHelpers.setField(InputMethodService.InputMethodImpl::class.java, method, "mSystemCallingShowSoftInput", true)
        method.showSoftInput(0, null)
        pass(50)
        assertTrue(service.isInputViewShown)
    }

    private fun hide() {
        ReflectionHelpers.setField(InputMethodService.InputMethodImpl::class.java, method, "mSystemCallingHideSoftInput", true)
        method.hideSoftInput(0, null)
        pass(50)
        assertFalse(service.isInputViewShown)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun views(root: View): Sequence<View> =
        sequenceOf(root) + if (root is ViewGroup) (0 until root.childCount).asSequence().flatMap { views(root.getChildAt(it)) } else emptySequence()
    private val deck get() = views(service.window.window!!.decorView).filterIsInstance<KeyboardDeck>().first()
    private val translation get() = ReflectionHelpers.getField<Interpreter?>(service, "translation")
    private val ear get() = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
    private fun hear(text: String) { ear.triggerOnPartialResults(Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text)) }); pass(20) }

    private fun touch(view: View, action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        MotionEvent.obtain(now, now, action, x, y, 0).let { view.dispatchTouchEvent(it); it.recycle() }
        pass(20)
    }

    private fun tap(x: Float, y: Float) { touch(deck.keys, MotionEvent.ACTION_DOWN, x, y); touch(deck.keys, MotionEvent.ACTION_UP, x, y); pass(30) }
    private fun key(id: String) = deck.keys.painter.keys.first { it.key.id == id }
    private fun type(text: String) { for (c in text) key(when (c) { ' ' -> "space"; '<' -> "backspace"; '|' -> "enter"; else -> c.toString() }).let { tap(it.cx, it.cy) } }

    private fun label(label: String) = views(deck).firstOrNull { it.isShown && (it.contentDescription?.toString() == label || (it as? TextView)?.text?.toString() == label) }
    /** Un toque de verdad, que pasa antes por quien contiene la vista. */
    private fun press(label: String) {
        val view = label(label) ?: error("No se ve «$label»")
        val at = IntArray(2).also(view::getLocationInWindow)
        val decor = service.window.window!!.decorView
        val x = at[0] + view.width / 2f; val y = at[1] + view.height / 2f
        touch(decor, MotionEvent.ACTION_DOWN, x, y); touch(decor, MotionEvent.ACTION_UP, x, y); pass(50)
    }

    private fun search() { service.run(Shortcut.EMOJI); pass(50); press("Buscar emojis"); assertTrue(deck.bar is EmojiSearchBar) }

    // --- Lo que se espera teclear, solo en las letras ------------------------------------------------

    @Test fun `en los simbolos manda el dedo y no la palabra`() {
        settings.correct = false
        type("q")
        assertNotNull("con las letras delante sí ayuda", deck.keys.odds)
        type("<")
        val wrong = ArrayList<String>()
        for (word in listOf("q", "ho", "qu")) for (side in listOf(-0.44f, 0.44f)) for (i in 0 until 26) {
            type(word)
            key("page").let { tap(it.cx, it.cy) }
            val symbol = deck.keys.painter.keys.filter { it.key.kind == KeyKind.CHAR }.getOrNull(i) ?: break
            tap(symbol.cx + side * symbol.key.width * deck.keys.painter.unitX, symbol.cy)
            if (text.last().toString() != symbol.key.id) wrong += "$word: ${symbol.key.id} salió ${text.last()}"
            key("page").let { tap(it.cx, it.cy) }
            field.send()
        }
        assertEquals("tocados dentro de su tecla", emptyList<String>(), wrong)
        type("q")
        assertNotNull("de vuelta en las letras, otra vez", deck.keys.odds)
    }

    // --- Lo que se aprende al vaciarse el campo --------------------------------------------------------

    @Test fun `al enviar se aprende la ultima palabra, y al borrar un buscador no`() {
        type("wixkuy")
        field.send()
        assertEquals("", text)
        assertEquals("en un chat estaba entera", 1, brain.waiting())
        focus(Field(InputType.TYPE_CLASS_TEXT).apply { info.imeOptions = EditorInfo.IME_ACTION_SEARCH })
        repeat(2) {
            type("zurikx")
            assertEquals("zurikx", text.lowercase())
            // El aspa del buscador.
            BaseInputConnection.removeComposingSpans(field.text)
            field.text.clear(); field.tell(); pass(50)
        }
        assertTrue("${brain.ownWords()}", brain.ownWords().isEmpty() && brain.waiting() == 1)
    }

    // --- Dictado --------------------------------------------------------------------------------------

    @Test fun `lo dictado no vuelve a escribirse tras enviar el mensaje`() {
        service.onMic(); pass(10)
        hear("hola"); hear("hola qué tal")
        assertEquals("hola qué tal", text)
        field.send()
        assertEquals("", text)
        assertFalse(deck.strip.listening)
        type("y")
        assertEquals("y", text)
    }

    @Test fun `si la app reinicia el campo con lo dictado dentro no se pierde`() {
        service.onMic(); pass(10)
        hear("hola"); hear("hola qué tal")
        method.restartInput(field.connection, EditorInfo().apply { inputType = field.info.inputType; initialSelStart = 12; initialSelEnd = 12 }); pass(50)
        assertEquals("hola qué tal", text.trim())
        type("y")
        assertEquals("no la sustituye", "hola qué tal", text.take(12))
    }

    @Test fun `tocar la barra de traducir deja de escuchar`() {
        service.run(Shortcut.TRANSLATE); pass(20)
        service.onMic(); pass(10)
        hear("hola"); hear("hola mundo")
        assertEquals("Hola mundo", translation!!.field.text.trim())
        press("Intercambiar los idiomas")
        assertFalse("sigue escuchando", deck.strip.listening)
        val phrase = translation!!.field.text
        hear("hola mundo amigo")
        assertEquals(phrase, translation!!.field.text)
    }

    @Test fun `cerrar la traduccion mientras se dicta no deja la frase sin traducir`() {
        service.run(Shortcut.TRANSLATE); pass(20)
        service.onMic(); pass(10)
        hear("hola"); hear("hola mundo")
        assertEquals("Hello world", text)
        press("Cerrar la traducción")
        hear("hola mundo amigo")
        assertEquals("Hello world", text)
        assertFalse(deck.strip.listening)
    }

    @Test fun `borrar la busqueda de emojis mientras se dicta la deja vacia`() {
        search()
        service.onMic(); pass(10)
        hear("fue"); hear("fuego")
        val bar = deck.bar as EmojiSearchBar
        assertEquals("fuego", bar.field.text.trim())
        press("Borrar búsqueda")
        assertEquals("", bar.field.text)
        hear("fuego y agua")
        assertEquals("", bar.field.text)
        assertFalse(deck.strip.listening)
    }

    @Test fun `cambiar un ajuste mientras se dicta no repite la frase`() {
        service.onMic(); pass(10)
        hear("hola"); hear("hola qué")
        settings.footprints = !settings.footprints; pass(20)
        hear("hola qué tal")
        assertEquals("hola qué", text.trim())
        assertFalse(deck.strip.listening)
    }

    @Test fun `lo dictado no vuelve al campo que se vacia y se deja`() {
        service.onMic(); pass(10)
        hear("hola"); hear("hola qué tal")
        val old = field
        BaseInputConnection.removeComposingSpans(old.text); old.text.clear()
        focus(Field())
        assertEquals("", old.text.toString())
        assertEquals("", text)
    }

    @Test fun `lo dictado no se repite al girar si la app se rehace con su texto`() {
        service.onMic(); pass(10)
        hear("hola"); hear("hola qué tal")
        val old = field
        RuntimeEnvironment.setQualifiers("+land")
        service.onConfigurationChanged(Configuration(service.resources.configuration)); pass(20)
        focus(Field().also { it.text.append(old.text.toString()); Selection.setSelection(it.text, it.text.length); it.info.initialSelStart = it.text.length; it.info.initialSelEnd = it.text.length })
        assertEquals("hola qué tal", text.trim())
        assertEquals("hola qué tal", old.text.toString().trim())
    }

    @Test fun `dictar mientras se cierra la traduccion no repite la frase`() {
        settings.correct = false
        service.run(Shortcut.TRANSLATE); pass(20)
        translator.instant = false
        type("hola ")
        service.run(Shortcut.TRANSLATE); pass(20)
        assertNotNull("espera a la última palabra", translation)
        service.onMic(); pass(10)
        hear("mundo")
        pass(3_000)
        assertNull(translation)
        assertFalse(deck.strip.listening)
        hear("mundo grande")
        while (translator.waiting.isNotEmpty()) { translator.answer(); pass(20) }
        assertEquals(text, 1, Regex("mundo|world").findAll(text).count())
    }

    @Test fun `tocar el texto de la app no pierde lo dictado en la barra de traducir`() {
        settings.correct = false
        type("uno dos ")
        service.run(Shortcut.TRANSLATE); pass(20)
        translator.instant = false
        service.onMic(); pass(10)
        hear("hola"); hear("hola mundo")
        Selection.setSelection(field.text, 0); field.tell(); pass(50)
        assertFalse(deck.strip.listening)
        type("s")
        assertEquals("hola mundo", translation!!.field.text.lowercase().take(10))
        assertEquals('s', translation!!.field.text.last())
    }

    @Test fun `la traduccion que llega tarde no repite lo que se dicta en el buscador`() {
        settings.correct = false
        service.run(Shortcut.TRANSLATE); pass(20)
        translator.instant = false
        type("hola")
        service.run(Shortcut.TRANSLATE); pass(3_000)
        assertNull(translation)
        search()
        service.onMic(); pass(10)
        hear("fue")
        while (translator.waiting.isNotEmpty()) { translator.answer(); pass(20) }
        hear("fuego")
        assertEquals("fuego", (deck.bar as EmojiSearchBar).field.text.trim())
    }

    // --- Traducir y buscar emojis ---------------------------------------------------------------------

    @Test fun `la traduccion que acaba de cerrarse no se lleva el buscador de emojis`() {
        settings.correct = false
        service.run(Shortcut.TRANSLATE); pass(20)
        translator.instant = false
        type("hola")
        service.run(Shortcut.TRANSLATE); pass(20)
        assertNotNull("espera a la última palabra", translation)
        search()
        while (translator.waiting.isNotEmpty()) { translator.answer(); pass(20) }
        pass(3_000)
        assertNull(translation)
        assertTrue("el buscador sigue a la vista", deck.bar is EmojiSearchBar)
        val before = text
        type("sol")
        assertEquals("se escribe en el buscador", "sol", (deck.bar as EmojiSearchBar).field.text)
        assertEquals(before, text)
        press("Volver a los emojis"); press("Letras")
        assertNull(deck.bar)
        type("x")
        assertEquals(before + "x", text)
    }

    @Test fun `una letra a medias al volver del buscador no acaba en la app`() {
        search()
        val bar = deck.bar as EmojiSearchBar
        val k = key("s")
        touch(deck.keys, MotionEvent.ACTION_DOWN, k.cx, k.cy)
        press("Volver a los emojis")
        touch(deck.keys, MotionEvent.ACTION_UP, k.cx, k.cy)
        pass(50)
        assertEquals("", text)
        assertEquals("s", bar.field.text)
    }

    @Test fun `buscar un emoji desde un campo numerico devuelve los numeros`() {
        focus(Field(InputType.TYPE_CLASS_NUMBER))
        val numbers = deck.keys.painter.keys.map { it.key.id }
        search()
        service.run(Shortcut.EMOJI); pass(20)
        service.show(Place.KEYS); pass(20)
        assertEquals(numbers, deck.keys.painter.keys.map { it.key.id })
    }

    @Test fun `lo que se busca en los emojis no se aprende`() {
        type("casa ")
        search()
        repeat(6) { type("zorrupio ") }
        press("Volver a los emojis")
        service.show(Place.KEYS); pass(20)
        hide()
        assertFalse("zorrupio" in brain.ownWords())
    }

    // --- La tira --------------------------------------------------------------------------------------

    @Test fun `las fichas de un campo no siguen en el siguiente`() {
        type("hola")
        service.run(Shortcut.UNDO); pass(20)
        assertEquals(2, deck.strip.chips.size)
        hide()
        show()
        assertEquals("al volver a abrir", 0, deck.strip.chips.size)
        service.onHoldWord("hola")
        assertEquals(2, deck.strip.chips.size)
        focus(Field())
        assertEquals("en otro campo", 0, deck.strip.chips.size)
    }

    @Test fun `lo copiado se sigue ofreciendo en el campo siguiente`() {
        // Robolectric fecha lo copiado con su reloj, no con el de verdad.
        val clips = ReflectionHelpers.getField<ClipStore>(service, "clips")
        for (part in listOf(clips, ReflectionHelpers.getField<ClipChip>(service, "chip"))) ReflectionHelpers.setField(part, "now", SystemClock::uptimeMillis)
        until { ReflectionHelpers.getField(clips, "ready") }
        service.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, "mundo"))
        until { deck.strip.chips.size == 1 }
        hide(); show()
        assertEquals(1, deck.strip.chips.size)
        focus(Field())
        assertEquals(1, deck.strip.chips.size)
        deck.strip.chips.single().run(); pass(50)
        assertEquals("mundo", text)
        assertEquals(0, deck.strip.chips.size)
        hide(); show()
        assertEquals("ya se ha usado", 0, deck.strip.chips.size)
    }

    @Test fun `la ficha de lo copiado sigue al girar y al cambiar de tema`() {
        val clips = ReflectionHelpers.getField<ClipStore>(service, "clips")
        for (part in listOf(clips, ReflectionHelpers.getField<ClipChip>(service, "chip"))) ReflectionHelpers.setField(part, "now", SystemClock::uptimeMillis)
        until { ReflectionHelpers.getField(clips, "ready") }
        service.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, "mundo"))
        until { deck.strip.chips.size == 1 }
        RuntimeEnvironment.setQualifiers("+land")
        service.onConfigurationChanged(Configuration(service.resources.configuration)); pass(50)
        assertEquals("al girar", 1, deck.strip.chips.size)
        RuntimeEnvironment.setQualifiers("+night")
        service.onConfigurationChanged(Configuration(service.resources.configuration)); pass(50)
        assertEquals("con otro tema", 1, deck.strip.chips.size)
        type("a")
        RuntimeEnvironment.setQualifiers("+notnight")
        service.onConfigurationChanged(Configuration(service.resources.configuration)); pass(50)
        assertEquals("ya se había quitado al escribir", 0, deck.strip.chips.size)
        RuntimeEnvironment.setQualifiers("+port")
        service.onConfigurationChanged(Configuration(service.resources.configuration)); pass(50)
        assertEquals("ya se había quitado al escribir", 0, deck.strip.chips.size)
    }

    // --- El tamaño de las teclas ----------------------------------------------------------------------

    @Test fun `tras entrenar a lo ancho las teclas de una mano vuelven a la suya`() {
        settings.hand = Hand.RIGHT; pass(600)
        val narrow = brain.portrait.keyWidth
        hide()
        // Lo que hace la pantalla de entrenar, que ocupa todo el ancho.
        assertTrue(brain.portrait.fitTo(41f, 54f))
        show()
        assertEquals(narrow, brain.portrait.keyWidth, 0.1f)
    }

    @Test fun `ir y venir de una mano no gasta lo aprendido`() {
        val layout = io.github.ignaciopmon.meaculpa.core.Layouts.of(io.github.ignaciopmon.meaculpa.core.Page.LETTERS, false, true)
        val profile = brain.portrait
        for (key in layout.keys) repeat(40) { profile.model.learn(key, key.cx + 0.21f, key.cy + 0.17f + it * 0.002f, 1f) }
        val before = profile.geometry(layout, now = false)
        repeat(60) {
            settings.hand = if (settings.hand == Hand.BOTH) Hand.RIGHT else Hand.BOTH; pass(600)
            if (it % 5 == 0) { hide(); show() }
            if (it % 7 == 0) { settings.floating = true; pass(600); settings.floating = false; pass(600) }
            if (it % 11 == 0) { settings.numberRow = true; pass(100); settings.numberRow = false; pass(100) }
            val again = Profile("portrait").also { p -> Codec.decode(Codec.encode(profile), p) }
            assertEquals(profile.keyWidth, again.keyWidth, 0f)
        }
        assertEquals(Hand.BOTH, settings.hand)
        assertTrue("${before.distanceTo(profile.geometry(layout, now = false))}", before.distanceTo(profile.geometry(layout, now = false)) < 0.001f)
    }

    @Test fun `cambiar el tamano en un campo de numeros tambien cuenta al volver a las letras`() {
        focus(Field(InputType.TYPE_CLASS_NUMBER))
        settings.hand = Hand.RIGHT; pass(600)
        focus(Field())
        pass(100)
        assertEquals(deck.keys.painter.unitX / service.resources.displayMetrics.density, brain.portrait.keyWidth, 0.06f)
    }

    @Test fun `flotando se ve entero el boton de activar el portapapeles`() {
        settings.floating = true
        val cut = ArrayList<String>()
        for (width in listOf(Settings.FLOAT_WIDTH, Settings.MIN_FLOAT_WIDTH)) {
            settings.clipboard = false; settings.floatWidth = width; pass(600)
            service.show(Place.CLIPBOARD); pass(300)
            // El interruptor de arriba se llama igual: este es el que lo lleva escrito.
            val button = views(deck).first { (it as? TextView)?.text?.toString() == "Activar portapapeles" }
            val balloon = button.parent as View
            if (button.height == 0 || button.bottom > balloon.height - balloon.paddingBottom) cut += "a $width % acaba en ${button.bottom} de ${balloon.height - balloon.paddingBottom}"
            else {
                val at = IntArray(2).also(button::getLocationInWindow)
                val decor = service.window.window!!.decorView
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) touch(decor, action, at[0] + button.width / 2f, at[1] + button.height / 2f)
                pass(50)
                assertTrue("a $width %", settings.clipboard)
            }
            service.show(Place.KEYS)
        }
        assertEquals(emptyList<String>(), cut)
    }

    // --- Rehacer las vistas ---------------------------------------------------------------------------

    @Test fun `cambiar de tema con el portapapeles abierto no deja el panel viejo escuchando`() {
        val clips = ReflectionHelpers.getField<ClipStore>(service, "clips")
        fun listening() = ReflectionHelpers.getField<Collection<*>>(clips, "listeners").size
        val before = listening()
        service.show(Place.CLIPBOARD); pass(20)
        RuntimeEnvironment.setQualifiers("+night")
        service.onConfigurationChanged(Configuration(service.resources.configuration)); pass(50)
        assertEquals(before, listening())
    }

    // --- Los paneles de verdad en cada forma del teclado ------------------------------------------------

    private fun picture(name: String) {
        pass(400)
        val window = service.window.window!!
        val bitmap = Bitmap.createBitmap(window.decorView.width, window.decorView.height, Bitmap.Config.ARGB_8888)
        android.view.PixelCopy.request(window, bitmap, {}, Handler(Looper.getMainLooper()))
        pass(30)
        File("build/pictures/cruces").mkdirs()
        File("build/pictures/cruces/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun hold(view: View) {
        val at = IntArray(2).also(view::getLocationInWindow)
        val decor = service.window.window!!.decorView
        val x = at[0] + view.width / 2f; val y = at[1] + view.height / 2f
        touch(decor, MotionEvent.ACTION_DOWN, x, y); pass(700); touch(decor, MotionEvent.ACTION_UP, x, y); pass(100)
    }

    /** Todos los paneles, tal como quedan; se miran a ojo en `build/pictures/cruces`. */
    private fun album(name: String) {
        // Robolectric fecha lo copiado con su reloj, no con el de verdad.
        val clips = ReflectionHelpers.getField<ClipStore>(service, "clips")
        for (part in listOf(clips, ReflectionHelpers.getField<ClipChip>(service, "chip"))) ReflectionHelpers.setField(part, "now", SystemClock::uptimeMillis)
        until { ReflectionHelpers.getField(clips, "ready") }
        settings.clipboard = false
        service.show(Place.CLIPBOARD); picture("$name-00-portapapeles-apagado")
        service.show(Place.KEYS); settings.clipboard = true
        for (text in listOf("Calle Mayor 12, 3.º B", "hola", "Un texto bastante largo que no cabe en una línea y hay que partir en varias para poder leerlo", "https://ejemplo.es/una/direccion")) {
            service.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, text)); pass(30)
        }
        picture("$name-01-ficha")
        type("ho"); picture("$name-02-teclas")
        service.onHoldWord("hola"); pass(20); picture("$name-03-no-proponer")
        type("<<")
        service.show(Place.SHORTCUTS); picture("$name-04-accesos")
        (deck.panel as ShortcutsPanel).customize(); picture("$name-05-personalizar")
        service.show(Place.KEYS); service.show(Place.EMOJI); picture("$name-06-emojis")
        views(deck).first { it.isShown && it.contentDescription == "Emoticonos" }.performClick(); picture("$name-07-emoticonos")
        service.show(Place.CLIPBOARD); picture("$name-08-portapapeles")
        views(deck).first { it.isShown && (it as? TextView)?.text?.startsWith("hola") == true }.let(::hold); picture("$name-09-portapapeles-menu")
        service.show(Place.KEYS); service.show(Place.EDITING); picture("$name-10-editar")
        search(); type("sol"); picture("$name-11-buscar")
        service.show(Place.KEYS)
        service.run(Shortcut.TRANSLATE); type("hola mundo"); picture("$name-12-traducir")
        views(deck).first { it.isShown && it.contentDescription?.startsWith("Traducir a") == true }.performClick(); picture("$name-13-idiomas")
        service.show(Place.KEYS)
        translation!!.choose(false, "it"); picture("$name-14-bajar")
        service.show(Place.EMOJI); picture("$name-15-emojis-traduciendo")
        service.show(Place.CLIPBOARD); picture("$name-16-portapapeles-traduciendo")
        service.run(Shortcut.TRANSLATE); service.run(Shortcut.TRANSLATE); pass(3_000)
        service.run(Shortcut.RESIZE); picture("$name-17-tamano")
        stageOf().resizing = false
    }

    private fun stageOf() = views(service.window.window!!.decorView).filterIsInstance<DeckStage>().first()

    @Test fun `album a una mano`() { settings.hand = Hand.LEFT; pass(600); album("mano-izquierda") }
    @Test fun `album a una mano estrecha y oscuro`() { settings.theme = Theme.DARK; settings.hand = Hand.RIGHT; settings.handWidth = 60; pass(600); album("mano-minima") }
    @Test fun `album flotando`() { settings.floating = true; pass(600); album("flotando") }
    @Test fun `album flotando estrecho y oscuro`() { settings.theme = Theme.DARK; settings.floating = true; settings.floatWidth = 60; pass(600); album("flotando-minimo") }
    @Test @Config(qualifiers = "es-rES-w891dp-h411dp-land-420dpi") fun `album en horizontal`() { album("horizontal") }
    @Test @Config(qualifiers = "es-rES-w891dp-h411dp-land-night-420dpi") fun `album en horizontal flotando`() { settings.floating = true; pass(600); album("horizontal-flotando") }
    @Test @Config(qualifiers = "es-rES-w891dp-h411dp-land-420dpi") fun `album en horizontal a una mano`() { settings.hand = Hand.RIGHT; pass(600); album("horizontal-mano") }
    @Test @Config(qualifiers = "es-rES-w360dp-h740dp-port-night-480dpi") fun `album en un movil estrecho`() { settings.height = 80; pass(600); album("movil-estrecho") }
}
