package io.github.ignaciopmon.meaculpa.ime

import android.app.Activity
import android.inputmethodservice.InputMethodService
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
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
import java.time.Duration

/** Intro con el servicio entero, tocando la tecla, contra los campos de texto de verdad de Android. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-w411dp-h891dp-port-420dpi")
class EnterServiceTest {
    private lateinit var activity: Activity
    private lateinit var service: MeaCulpaService
    private lateinit var form: LinearLayout
    private lateinit var field: EditText
    private lateinit var settings: Settings
    private var known = listOf(0, 0)
    private val sent = ArrayList<String>()
    private val translator = FakeTranslator()

    private val deck get() = ReflectionHelpers.getField<KeyboardDeck>(service, "deck")
    private val text get() = field.text.toString()

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Before fun prepare() {
        Translator.replace(translator)
        val brain = Brain.get(RuntimeEnvironment.getApplication())
        settings = brain.settings
        settings.prefs.edit().clear().commit()
        settings.vibrate = false
        settings.enter = EnterMode.SEND
        activity = Robolectric.buildActivity(Activity::class.java).setup().windowFocusChanged(true).get()
        form = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        activity.setContentView(FrameLayout(activity).apply { addView(form, FrameLayout.LayoutParams(-1, -2)) })
        service = Robolectric.buildService(MeaCulpaService::class.java).create().get()
        val deadline = System.currentTimeMillis() + 20_000
        while (brain.sources.isEmpty() && System.currentTimeMillis() < deadline) { Thread.sleep(20); pass(1) }
        brain.forget(); brain.clearPersonal()
        val view = service.onCreateInputView()
        activity.addContentView(view, FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM))
        ReflectionHelpers.setField(InputMethodService::class.java, service, "mDecorViewVisible", true)
    }

    @After fun leave() { service.onDestroy(); Translator.replace(null) }

    private fun open(type: Int, options: Int = 0, dress: EditText.() -> Unit = {}): EditorInfo {
        field = EditText(activity).apply { inputType = type; imeOptions = options; dress() }
        form.addView(field, 0)
        field.requestFocus()
        pass(50)
        known = listOf(0, 0)
        val info = EditorInfo()
        val connection = field.onCreateInputConnection(info)
        ReflectionHelpers.callInstanceMethod<Void>(
            InputMethodService::class.java, service, "doStartInput",
            ClassParameter.from(InputConnection::class.java, connection), ClassParameter.from(EditorInfo::class.java, info),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        service.onStartInputView(info, false)
        pass(50)
        assertTrue(service.isInputViewShown)
        return info
    }

    /** Un chat: lo que hay en el campo sale y el campo se vacía. */
    private fun send() { sent += text; field.text.clear() }

    /** Lo que hace Android tras cada cambio: avisar de dónde ha quedado el cursor. */
    private fun report() {
        pass(20)
        val now = listOf(field.selectionStart, field.selectionEnd)
        if (now == known) return
        val old = known
        known = now
        service.onUpdateSelection(old[0], old[1], now[0], now[1], BaseInputConnection.getComposingSpanStart(field.text), BaseInputConnection.getComposingSpanEnd(field.text))
        pass(20)
    }

    private fun touch(action: Int, id: String, dx: Float = 0f, dy: Float = 0f) {
        val key = deck.keys.painter.keys.first { it.key.id == id }
        val now = SystemClock.uptimeMillis()
        MotionEvent.obtain(now, now, action, key.cx + dx * deck.keys.painter.unitX, key.cy + dy * deck.keys.painter.unitY, 0)
            .let { deck.keys.dispatchTouchEvent(it); it.recycle() }
    }

    private fun press(id: String, hold: Long = 20) {
        touch(MotionEvent.ACTION_DOWN, id); pass(hold); touch(MotionEvent.ACTION_UP, id); report()
    }

    /** < borra, | es Intro y ¬, Intro mantenida. */
    private fun type(text: String) = text.forEach { c ->
        when (c) {
            ' ' -> press("space"); '<' -> press("backspace"); '|' -> press("enter"); '¬' -> press("enter", 700)
            else -> press(c.toString())
        }
    }

    private val lines = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE

    @Test fun `en una nota salta de linea tocando y manteniendo`() {
        for (mode in EnterMode.entries) {
            settings.enter = mode
            val info = open(lines)
            assertTrue("Android le pone una acción que la app no ha pedido", info.imeOptions and EditorInfo.IME_MASK_ACTION != 0)
            assertEquals(EnterAction.NEW_LINE, deck.keys.enterAction)
            type("hola|que tal¬|bien")
            assertEquals("$mode", "hola\nqué tal\n\nbien", text)
            assertTrue("el cursor no se ha ido a otro sitio", field.isFocused)
            type("<<<<<")
            assertEquals("$mode", "hola\nqué tal\n", text)
        }
    }

    @Test fun `en una nota con otra casilla detras no cambia de casilla`() {
        form.addView(EditText(activity).apply { inputType = InputType.TYPE_CLASS_TEXT })
        val info = open(lines)
        assertEquals(EditorInfo.IME_ACTION_NEXT, info.imeOptions and EditorInfo.IME_MASK_ACTION)
        type("uno|dos")
        assertEquals("uno\ndos", text)
        assertTrue(field.isFocused)
    }

    @Test fun `intro en medio de una frase o con algo seleccionado`() {
        open(lines)
        type("hola mundo")
        field.setSelection(4, 5); report()
        type("|")
        assertEquals("hola\nmundo", text)
        type("s")
        assertEquals("hola\nsmundo", text)
    }

    @Test fun `en un chat envia el mensaje entero con la ultima palabra corregida`() {
        open(lines, EditorInfo.IME_ACTION_SEND) {
            setOnEditorActionListener { _, action, _ -> (action == EditorInfo.IME_ACTION_SEND).also { if (it) send() } }
        }
        assertEquals("aunque quepan varias líneas", EnterAction.SEND, deck.keys.enterAction)
        assertEquals(EnterAction.NEW_LINE, deck.keys.enterHeld)
        type("nos vemos manana|")
        assertEquals(listOf("nos vemos mañana"), sent)
        assertEquals("", text)
        type("hola¬adios")
        assertEquals("mantenerla no envía", "hola\nadios", text.replace("adiós", "adios"))
        assertEquals(1, sent.size)
        type("|")
        assertEquals("hola\nadiós", sent.last())
    }

    @Test fun `en una casilla o un buscador se manda lo que se ve`() {
        for (action in listOf(EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_NONE)) {
            sent.clear()
            open(InputType.TYPE_CLASS_TEXT, action) { setOnEditorActionListener { _, _, event -> if (event?.action != KeyEvent.ACTION_UP) send(); true } }
            type("manana|")
            assertEquals("acción $action", listOf("manana"), sent)
        }
    }

    /** En un chat, Intro salta de línea; en un buscador, busca. */
    @Test fun `recien instalado decide el campo`() {
        settings.prefs.edit().remove("enter").commit()
        // Varias líneas y con «enviar» en su propio botón: Android añade la marca de que Intro no actúe.
        open(lines, EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_ENTER_ACTION) { setOnEditorActionListener { _, _, _ -> send(); true } }
        assertEquals(EnterAction.NEW_LINE, deck.keys.enterAction)
        type("hola|que tal")
        assertEquals("hola\nque tal", text)
        assertEquals(emptyList<String>(), sent)
        val plain = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        for ((type, options) in listOf(
            plain to (EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI),
            plain to EditorInfo.IME_ACTION_GO,
            plain to EditorInfo.IME_ACTION_DONE,
            // Se le ha olvidado decir qué hace Intro, pero en una sola línea no puede ser saltar.
            plain to EditorInfo.IME_ACTION_UNSPECIFIED,
            plain to (EditorInfo.IME_ACTION_UNSPECIFIED or EditorInfo.IME_FLAG_NO_ENTER_ACTION),
            lines to (EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_ENTER_ACTION),
        )) {
            sent.clear()
            open(type, options) { setOnEditorActionListener { _, _, event -> if (event?.action != KeyEvent.ACTION_UP) send(); true } }
            type("camara|")
            assertEquals("campo $type, opciones $options", listOf("camara"), sent)
        }
    }

    @Test fun `con el ajuste en lo que pida el campo es al reves`() {
        settings.enter = EnterMode.APP
        open(lines, EditorInfo.IME_ACTION_SEND) { setOnEditorActionListener { _, _, _ -> send(); true } }
        assertEquals(EnterAction.NEW_LINE, deck.keys.enterAction)
        assertEquals(EnterAction.SEND, deck.keys.enterHeld)
        type("hola|que tal")
        assertEquals(emptyList<String>(), sent)
        type("¬")
        assertEquals(listOf("hola\nqué tal"), sent)
    }

    @Test fun `cambiar el ajuste con el teclado abierto cambia la tecla`() {
        open(lines, EditorInfo.IME_ACTION_SEND)
        assertEquals(EnterAction.SEND, deck.keys.enterAction)
        settings.enter = EnterMode.APP; pass(50)
        assertEquals(EnterAction.NEW_LINE, deck.keys.enterAction)
        assertEquals(EnterAction.SEND, deck.keys.enterHeld)
        settings.enter = EnterMode.SEND; pass(50)
        assertEquals(EnterAction.SEND, deck.keys.enterAction)
    }

    /** Como Telegram con «enviar con Intro»: no declara nada, mira la tecla, y también si aparece un salto sin Mayús. */
    @Test fun `en un chat que mira la tecla tambien envia y mantenida salta`() {
        var shift = false
        open(lines) {
            setOnKeyListener { _, code, event ->
                shift = event.isShiftPressed
                (code == KeyEvent.KEYCODE_ENTER && !shift).also { if (it && event.action == KeyEvent.ACTION_DOWN) send() }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable) { if (!shift && s.endsWith("\n")) { sent += "por el salto"; s.clear() } }
            })
        }
        type("hola¬mundo|")
        assertEquals(listOf("hola\nmundo"), sent)
        assertEquals("", text)
        type("que")
        assertEquals("que", text)
    }

    @Test fun `apartar el dedo no envia ni salta`() {
        open(lines, EditorInfo.IME_ACTION_SEND) { setOnEditorActionListener { _, _, _ -> send(); true } }
        type("hola")
        for (hold in listOf(20L, 700L)) {
            touch(MotionEvent.ACTION_DOWN, "enter"); pass(hold)
            touch(MotionEvent.ACTION_MOVE, "enter", dx = -3f); touch(MotionEvent.ACTION_UP, "enter", dx = -3f); report()
        }
        assertEquals("hola", text)
        assertEquals(emptyList<String>(), sent)
        touch(MotionEvent.ACTION_DOWN, "enter"); pass(5000)
        assertEquals("ni se repite por dejarlo puesto", "hola", text)
        touch(MotionEvent.ACTION_UP, "enter"); report()
        assertEquals("hola\n", text)
    }

    @Test fun `si se cambia de campo con intro pulsada no se envia en el nuevo`() {
        for (hold in listOf(20L, 700L)) {
            open(lines, EditorInfo.IME_ACTION_SEND) { setOnEditorActionListener { _, _, _ -> send(); true } }
            touch(MotionEvent.ACTION_DOWN, "enter"); pass(hold)
            open(lines, EditorInfo.IME_ACTION_SEND) { setText("borrador"); setSelection(8); setOnEditorActionListener { _, _, _ -> send(); true } }
            touch(MotionEvent.ACTION_UP, "enter"); report()
            assertEquals(emptyList<String>(), sent)
            assertEquals("borrador", text)
            type("|")
            assertEquals("la siguiente ya vale", listOf("borrador"), sent)
            sent.clear()
        }
    }

    @Test fun `si se esconde el teclado con intro pulsada no se envia`() {
        open(lines, EditorInfo.IME_ACTION_SEND) { setOnEditorActionListener { _, _, _ -> send(); true } }
        type("hola")
        touch(MotionEvent.ACTION_DOWN, "enter"); pass(20)
        service.onFinishInputView(false)
        touch(MotionEvent.ACTION_UP, "enter"); pass(20)
        assertEquals(emptyList<String>(), sent)
        assertEquals("hola", text)
    }

    @Test fun `traduciendo intro primero da por buena la frase y despues envia`() {
        settings.correct = false
        open(lines, EditorInfo.IME_ACTION_SEND) { setOnEditorActionListener { _, _, _ -> send(); true } }
        service.run(Shortcut.TRANSLATE); pass(50)
        assertEquals(EnterAction.SEND, deck.keys.enterAction)
        type("hola")
        assertEquals("Hello", text)
        assertEquals(EnterAction.DONE, deck.keys.enterAction)
        assertEquals("con una frase a medias solo hay una cosa que hacer", null, deck.keys.enterHeld)
        type("|")
        assertEquals("Hello", text)
        assertEquals(emptyList<String>(), sent)
        assertEquals(EnterAction.SEND, deck.keys.enterAction)
        type("¬")
        assertEquals("Hello\n", text)
        type("|")
        assertEquals(listOf("Hello\n"), sent)
    }
}
