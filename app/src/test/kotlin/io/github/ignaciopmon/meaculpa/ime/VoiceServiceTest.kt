package io.github.ignaciopmon.meaculpa.ime

import android.Manifest
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.inputmethodservice.InputMethodService
import android.os.Bundle
import android.os.Handler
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
import android.view.inputmethod.InputConnection
import android.widget.TextView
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowContextWrapper
import org.robolectric.shadows.ShadowSpeechRecognizer
import java.io.File
import java.time.Duration

/** Lo que Android le da al teclado: el campo de la app y saber si está a la vista. */
@Implements(InputMethodService::class)
open class ShadowKeyboardService : ShadowContextWrapper() {
    @Implementation fun getCurrentInputConnection(): InputConnection? = connection
    @Implementation fun getCurrentInputEditorInfo(): EditorInfo? = info
    @Implementation fun isInputViewShown() = info != null

    companion object {
        var connection: InputConnection? = null
        var info: EditorInfo? = null
    }
}

/** El dictado y el buscador de emojis dentro del servicio de verdad, contra un campo con las reglas de Android. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-rES-w411dp-h891dp-port-420dpi", shadows = [ShadowKeyboardService::class])
class VoiceServiceTest {
    private lateinit var service: MeaCulpaService
    private lateinit var activity: Activity
    private val text: Editable = Editable.Factory.getInstance().newEditable("")
    private lateinit var info: EditorInfo
    private lateinit var root: View
    private val deck get() = (root as ViewGroup).getChildAt(0) as KeyboardDeck

    @Before fun prepare() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        Translator.replace(FakeTranslator())
        ShadowSpeechRecognizer.reset()
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        val brain = Brain.get(activity)
        val deadline = System.currentTimeMillis() + 20_000
        while (brain.sources.isEmpty() && System.currentTimeMillis() < deadline) { Thread.sleep(20); pass(1) }
        brain.clearPersonal()
        service = Robolectric.buildService(MeaCulpaService::class.java).create().get()
        shadowOf(service.application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ShadowKeyboardService.connection = AppField()
        focus(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        val ready = System.currentTimeMillis() + 10_000
        var emojis: Emojis? = null
        Emojis.load(activity) { emojis = it }
        while (emojis == null && System.currentTimeMillis() < ready) { Thread.sleep(20); pass(1) }
    }

    @After fun close() = Translator.replace(null)

    /** Como el campo de una app: agrupa los cambios y avisa de ellos un poco más tarde. */
    private inner class AppField : BaseInputConnection(View(activity), true) {
        private val later = Handler(Looper.getMainLooper())
        private var depth = 0
        private var last = listOf(0, 0, -1, -1)

        override fun getEditable() = text
        override fun beginBatchEdit(): Boolean { depth++; return true }
        override fun endBatchEdit(): Boolean { depth--; tell(); return depth > 0 }
        override fun commitText(text: CharSequence, at: Int) = super.commitText(text, at).also { tell() }
        override fun setComposingText(text: CharSequence, at: Int) = super.setComposingText(text, at).also { tell() }
        override fun setComposingRegion(start: Int, end: Int) = super.setComposingRegion(start, end).also { tell() }
        override fun finishComposingText() = super.finishComposingText().also { tell() }
        override fun deleteSurroundingText(before: Int, after: Int) = super.deleteSurroundingText(before, after).also { tell() }
        override fun setSelection(start: Int, end: Int) = super.setSelection(start, end).also { tell() }

        private fun tell() {
            if (depth > 0) return
            val old = last
            last = listOf(Selection.getSelectionStart(text), Selection.getSelectionEnd(text), getComposingSpanStart(text), getComposingSpanEnd(text))
            val new = last
            if (new != old) later.postDelayed({ service.onUpdateSelection(old[0], old[1], new[0], new[1], new[2], new[3]) }, 15)
        }
    }

    private fun focus(type: Int) {
        info = EditorInfo().apply { inputType = type; initialSelStart = Selection.getSelectionStart(text).coerceAtLeast(0); initialSelEnd = initialSelStart }
        if (Selection.getSelectionStart(text) < 0) Selection.setSelection(text, 0)
        ShadowKeyboardService.info = info
        service.onStartInput(info, false)
        root = service.onCreateInputView()
        activity.setContentView(root, ViewGroup.LayoutParams(-1, -2))
        service.onStartInputView(info, false)
        pass(50)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private val ear get() = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
    private fun words(text: String) = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text)) }

    private fun type(word: String) {
        for (c in word) {
            val key = deck.keys.painter.keys.first { it.key.id == when (c) { ' ' -> "space"; '<' -> "backspace"; '\n' -> "enter"; else -> c.toString() } }
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val now = SystemClock.uptimeMillis()
                deck.keys.dispatchTouchEvent(MotionEvent.obtain(now, now, action, key.cx, key.cy, 0)); pass(30)
            }
        }
    }

    private fun all(view: View): List<View> = listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList()
    private fun press(label: String) { all(deck).first { it.isShown && (it.contentDescription == label || (it as? TextView)?.text == label) }.performClick(); pass(50) }

    private fun picture(name: String) {
        val bitmap = Bitmap.createBitmap(deck.width, deck.height, Bitmap.Config.ARGB_8888)
        deck.draw(Canvas(bitmap))
        File("build/pictures").mkdirs()
        File("build/pictures/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** El usuario toca en otro sitio del texto. */
    private fun touchText(at: Int) {
        pass(50)
        ShadowKeyboardService.connection!!.setSelection(at, at); pass(50)
    }

    @Test fun `dictar escribe en la app y teclear lo detiene`() {
        service.onMic(); pass(10)
        assertTrue(deck.strip.listening)
        ear.triggerOnPartialResults(words("hola"))
        ear.triggerOnPartialResults(words("hola qué tal"))
        assertEquals("Hola qué tal", text.toString())
        type("y")
        assertFalse(deck.strip.listening)
        assertEquals("Hola qué tal y", text.toString())
        assertTrue(ear.isDestroyed)
        // Y al revés: lo dictado va detrás de la palabra a medias.
        service.onMic(); pass(10)
        ear.triggerOnResults(words("tú")); pass(10)
        assertEquals("Hola qué tal y tú ", text.toString())
        service.onMic()
        assertFalse(deck.strip.listening)
    }

    @Test fun `los avisos de lo que escribe el dictado no lo cortan`() {
        type("bueno")
        service.onMic(); pass(10)
        assertEquals("la tira queda libre para el aviso", "", deck.strip.suggestions.typed)
        picture("dictado-habla")
        for (partial in listOf("qué", "que tal", "qué tal", "qué tal es", "qué tal estás")) {
            ear.triggerOnPartialResults(words(partial)); pass(100)
            assertTrue(partial, deck.strip.listening)
            assertEquals("Bueno $partial", text.toString())
        }
        picture("dictado-escuchando")
        ear.triggerOnResults(words("¿qué tal estás?")); pass(100)
        ear.triggerOnPartialResults(words("yo")); ear.triggerOnPartialResults(words("yo bien")); pass(100)
        assertTrue(deck.strip.listening)
        assertEquals("Bueno ¿qué tal estás? Yo bien", text.toString())
        // Y con ocho segundos callado, se apaga dejándolo escrito.
        pass(8_100)
        assertFalse(deck.strip.listening)
        assertEquals("Bueno ¿qué tal estás? Yo bien ", text.toString())
    }

    @Test fun `lo dictado sustituye a lo seleccionado`() {
        type("uno dos ")
        ShadowKeyboardService.connection!!.setSelection(4, 7); pass(50)
        service.onMic(); pass(10)
        ear.triggerOnPartialResults(words("tr")); pass(50)
        ear.triggerOnResults(words("tres")); pass(50)
        assertEquals("Uno tres ", text.toString())
        assertTrue(deck.strip.listening)
    }

    @Test fun `mover el cursor deja de escuchar sin cambiar el texto`() {
        service.onMic(); pass(10)
        ear.triggerOnPartialResults(words("hola qué tal"))
        val old = ear
        touchText(4)
        assertFalse(deck.strip.listening)
        old.triggerOnResults(words("hola qué tal estás")); pass(20)
        assertEquals("Hola qué tal", text.toString())
        type("s")
        assertEquals("Holas qué tal", text.toString())
    }

    @Test fun `en contrasenas el microfono no se enciende`() {
        focus(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        service.onMic(); pass(10)
        assertFalse(deck.strip.listening)
        assertNull(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
    }

    @Test fun `buscar un emoji y volver a escribir en la app`() {
        type("va ")
        service.run(Shortcut.EMOJI)
        press("Buscar emojis")
        assertNull(deck.panel)
        val bar = deck.bar as EmojiSearchBar
        type("fuego")
        assertEquals("fuego", bar.field.text)
        assertEquals("Va ", text.toString())
        press("🔥")
        assertEquals("Va 🔥", text.toString())
        service.moveCursor(-1)
        type("x")
        assertEquals("fuegxo", bar.field.text)
        press("Volver a los emojis")
        assertNull(deck.bar)
        assertTrue(deck.panel is EmojiPanel)
        press("Letras")
        assertNull(deck.panel)
        type("ya")
        assertEquals("Va 🔥ya", text.toString())
    }

    @Test fun `la busqueda se cierra al tocar la app, el menu u otro acceso`() {
        fun search() { service.run(Shortcut.EMOJI); press("Buscar emojis"); assertNotNull(deck.bar) }
        type("uno dos ")
        search(); type("sol")
        touchText(3)
        assertNull(deck.bar)
        type("s")
        assertEquals("Unos dos ", text.toString())
        search()
        service.onMenu(); pass(20)
        assertNull(deck.bar)
        assertTrue(deck.panel is ShortcutsPanel)
        search()
        service.run(Shortcut.TRANSLATE); pass(20)
        assertTrue(deck.bar is TranslateBar)
        // Con la traducción puesta, el emoji va a la frase por traducir y al acabar vuelve su barra.
        search(); type("sol")
        press((deck.bar as EmojiSearchBar).results.first())
        service.show(Place.KEYS)
        pass(20)
        assertTrue(deck.bar is TranslateBar)
        assertEquals("Unos☀️ dos ", text.toString())
        service.run(Shortcut.TRANSLATE); pass(20)
        assertNull(deck.bar)
        assertEquals("Unos☀️ dos ", text.toString())
    }

    @Test fun `cambiar un ajuste mientras se busca no saca las teclas del buscador`() {
        service.run(Shortcut.EMOJI); press("Buscar emojis")
        type("so")
        service.settings.popups = !service.settings.popups; pass(20)
        type("l")
        assertEquals("sol", (deck.bar as EmojiSearchBar).field.text)
        assertEquals("", text.toString())
        service.settings.popups = true
    }

    @Test fun `dictar la busqueda`() {
        service.run(Shortcut.EMOJI); press("Buscar emojis")
        service.onMic(); pass(10)
        ear.triggerOnResults(words("corazón")); pass(10)
        val bar = deck.bar as EmojiSearchBar
        assertEquals("corazón ", bar.field.text)
        assertEquals("❤️", bar.results.first())
        service.onMic()
        assertEquals("", text.toString())
    }
}
