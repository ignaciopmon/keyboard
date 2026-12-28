package io.github.ignaciopmon.meaculpa.ime

import android.app.Activity
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.TextView
import io.github.ignaciopmon.meaculpa.core.GlideBench
import io.github.ignaciopmon.meaculpa.core.RealStroke
import java.io.File
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** Deslizar con el servicio de verdad: en qué campos se puede y qué pasa si algo cambia a medio trazo. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-rES-w411dp-h891dp-port-420dpi")
class GlideServiceTest {
    private lateinit var service: MeaCulpaService
    private lateinit var activity: Activity
    private val text: Editable = Editable.Factory.getInstance().newEditable("")
    private lateinit var root: View
    private lateinit var app: AppField
    private lateinit var info: EditorInfo
    private val deck get() = (root as ViewGroup).getChildAt(0) as KeyboardDeck
    private val engine = FakeGlide("hola", "mundo", "casa", "fuego", "que", "bonjour")
    private val fingers = Fingers { deck.keys }

    @Before fun prepare() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        Translator.replace(FakeTranslator())
        GlideEngine.current = engine
        val brain = Brain.get(activity)
        val deadline = System.currentTimeMillis() + 20_000
        while (brain.sources.isEmpty() && System.currentTimeMillis() < deadline) { Thread.sleep(20); pass(1) }
        brain.settings.prefs.edit().clear().commit()
        brain.clearPersonal()
        brain.forget()
        service = Robolectric.buildService(MeaCulpaService::class.java).create().get()
        app = AppField()
        focus(PLAIN)
        var emojis: Emojis? = null
        Emojis.load(activity) { emojis = it }
        while (emojis == null && System.currentTimeMillis() < deadline) { Thread.sleep(20); pass(1) }
    }

    @After fun close() {
        Translator.replace(null)
        GlideEngine.current = GlideEngine()
        // El cerebro es el mismo en todas las pruebas.
        service.settings.prefs.edit().clear().commit()
    }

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

    /** Lo que hace Android al presentar un campo al teclado, sin enseñarlo todavía. */
    private fun connect(restarting: Boolean) {
        ReflectionHelpers.callInstanceMethod<Void>(
            InputMethodService::class.java, service, "doStartInput",
            ClassParameter.from(InputConnection::class.java, app), ClassParameter.from(EditorInfo::class.java, info),
            ClassParameter.from(Boolean::class.javaPrimitiveType, restarting),
        )
    }

    private fun focus(type: Int, clear: Boolean = false) {
        if (clear) { text.clear(); Selection.setSelection(text, 0); pass(50) }
        if (Selection.getSelectionStart(text) < 0) Selection.setSelection(text, 0)
        val at = Selection.getSelectionStart(text)
        info = EditorInfo().apply { inputType = type; initialSelStart = at; initialSelEnd = at }
        connect(restarting = false)
        ReflectionHelpers.setField(InputMethodService::class.java, service, "mDecorViewVisible", true)
        show()
        service.onStartInputView(info, false)
        pass(50)
    }

    private fun show() {
        root = service.onCreateInputView()
        activity.setContentView(root, ViewGroup.LayoutParams(-1, -2))
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun expect(expected: String) { pass(50); assertEquals(expected, text.toString()) }

    private fun all(view: View): List<View> = listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList()
    private fun press(label: String) { all(deck).first { it.isShown && (it.contentDescription == label || (it as? TextView)?.text == label) }.performClick(); pass(50) }

    @Test fun `una frase en una app que avisa tarde`() {
        fingers.slide("hola"); fingers.slide("mundo"); expect("Hola mundo")
        fingers.tap(","); fingers.slide("que"); expect("Hola mundo, que")
        fingers.tap("<"); expect("Hola mundo,")
        fingers.slide("casa"); fingers.tap("mia "); expect("Hola mundo, casa mía ")
        // Desde borrar: dos palabras y vuelta a una.
        fingers.press(fingers.at("<"))
        for (dx in listOf(-0.8f, -1.3f, -0.8f)) fingers.move(fingers.at("<", dx))
        fingers.lift()
        expect("Hola mundo, casa ")
        fingers.slide("que"); expect("Hola mundo, casa que")
    }

    @Test fun `donde no se sugiere no se desliza`() {
        for (variation in listOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
        )) {
            focus(InputType.TYPE_CLASS_TEXT or variation, clear = true)
            assertFalse("$variation", deck.keys.glides)
            fingers.slide("hola")
            assertTrue("«$text» en $variation", text.length <= 1)
        }
        assertTrue("ni se intenta leer", engine.created == 0)
        focus(PLAIN, clear = true)
        fingers.slide("hola"); expect("Hola")
    }

    @Test fun `en la barra del traductor y en el buscador de emojis`() {
        service.run(Shortcut.TRANSLATE); pass(50)
        val bar = deck.bar as TranslateBar
        fingers.slide("hola"); fingers.slide("mundo")
        pass(500)
        expect("Hello world")
        fingers.tap("<"); pass(500)
        expect("Hello")
        // Un campo que no enseña selecciones también se borra deslizando.
        fingers.slide("casa"); fingers.tap(" ")
        fingers.press(fingers.at("<")); fingers.move(fingers.at("<", -1.3f)); fingers.lift(); pass(500)
        expect("")
        assertTrue(deck.bar === bar)
        service.run(Shortcut.TRANSLATE); pass(50)
        service.run(Shortcut.EMOJI)
        press("Buscar emojis")
        fingers.slide("fuego"); pass(50)
        assertEquals("fuego", (deck.bar as EmojiSearchBar).field.text)
        assertEquals("🔥", (deck.bar as EmojiSearchBar).results.first())
        expect("")
    }

    @Test fun `traduciendo de un idioma que el teclado no sabe no`() {
        service.settings.translateFrom = "ca"
        service.run(Shortcut.TRANSLATE); pass(50)
        assertFalse(deck.keys.glides)
        fingers.slide("hola"); pass(500)
        assertTrue("$text", text.length <= 3)
        service.run(Shortcut.TRANSLATE); pass(50)
        assertTrue("de vuelta en la app, sí", deck.keys.glides)
    }

    @Test fun `los ajustes se notan al momento`() {
        fingers.slide("hola")
        service.settings.glide = false; pass(50)
        expect("Hola")
        assertFalse(deck.keys.glides)
        service.settings.glide = true; pass(50)
        assertTrue(deck.keys.glides)
        fingers.slide("casa"); expect("Hola casa")
    }

    @Test fun `cualquier cambio a medio trazo lo tira sin dejar nada`() {
        val changes = listOf<Pair<String, () -> Unit>>(
            "otro campo" to { focus(PLAIN) },
            "contraseña" to { focus(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD); focus(PLAIN) },
            "esconder" to { service.onFinishInputView(false); focus(PLAIN) },
            "tema" to { service.settings.theme = if (service.settings.theme == Theme.DARK) Theme.LIGHT else Theme.DARK; pass(20); show(); service.onStartInputView(info, true) },
            "giro" to { service.onConfigurationChanged(Configuration(service.resources.configuration)); show(); service.onStartInputView(info, true) },
            "traductor" to { service.run(Shortcut.TRANSLATE); pass(20); service.run(Shortcut.TRANSLATE) },
            "panel" to { service.onMenu(); pass(20); service.show(Place.KEYS) },
        )
        for ((name, change) in changes) {
            text.clear(); focus(PLAIN)
            fingers.slide("hola")
            val old = deck.keys
            fingers.slide("casa", lift = false)
            change(); pass(50)
            // El dedo sigue en la pantalla: si las teclas son otras, sus avisos ya no llegan a ningún sitio.
            if (deck.keys === old) fingers.lift() else fingers.gone()
            pass(700)
            assertTrue("$name: «$text»", text.toString() == "Hola" || text.toString() == "Hola casa")
            val before = text.toString()
            assertFalse("$name: se queda en la tira", "casa" in deck.strip.suggestions.let { it.words + it.typed } && before == "Hola")
            fingers.slide("mundo"); pass(50)
            assertEquals(name, "$before mundo", text.toString())
        }
    }

    @Test fun `cualquier cambio con palabras cogidas desde borrar las suelta`() {
        for ((name, change) in listOf<Pair<String, () -> Unit>>(
            "la app reinicia el campo" to { connect(restarting = true); service.onStartInputView(info, true) },
            "esconder y volver" to { service.onFinishInputView(false); pass(20); service.onStartInputView(info, false) },
            "un ajuste" to { service.settings.popups = !service.settings.popups },
            "traductor" to { service.run(Shortcut.TRANSLATE); pass(20); service.run(Shortcut.TRANSLATE) },
        )) {
            focus(PLAIN, clear = true)
            fingers.slide("hola"); fingers.slide("mundo"); pass(50)
            fingers.press(fingers.at("<")); fingers.move(fingers.at("<", -0.8f)); pass(50)
            change(); pass(50)
            fingers.lift(); pass(50)
            assertEquals("$name: se queda seleccionado", Selection.getSelectionEnd(text), Selection.getSelectionStart(text))
            fingers.tap(" y"); pass(50)
            assertEquals(name, "Hola mundo y", text.toString())
        }
    }

    @Test fun `con el dedo puesto al pasar a una contrasena tampoco se desliza`() {
        fingers.press(fingers.at("h"))
        info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; initialSelStart = 0; initialSelEnd = 0 }
        connect(restarting = false)
        service.onStartInputView(info, false)
        for (id in listOf("o", "l", "a")) fingers.move(fingers.at(id))
        fingers.lift(); pass(50)
        assertTrue("$text", text.length <= 1)
        assertEquals(0, engine.created)
    }

    @Test fun `con el lector de verdad`() {
        GlideEngine.current = GlideEngine()
        fun slide(phrase: String) = phrase.split(' ').forEach { fingers.slide(it) }
        slide("mañana vamos al cine con los niños"); expect("Mañana vamos al cine con los niños")
        fingers.tap("."); slide("también hay que comprar pan"); expect("Mañana vamos al cine con los niños. También hay que comprar pan")
        assertTrue("aprende por dónde pasa el dedo", Brain.get(activity).profile(false).strokes.stats.size > 10)
        // De la tira se coge otra que se traza casi igual.
        focus(PLAIN, clear = true)
        slide("esta"); pass(20)
        val other = deck.strip.suggestions.words.first { it != text.toString() }
        deck.strip.listener!!.onPick(other); expect("$other ")
        fingers.slide("casa"); expect("$other casa")
        // Con la fila de números las letras están una fila más abajo.
        service.settings.numberRow = true; pass(50)
        focus(PLAIN, clear = true)
        slide("gracias por todo"); expect("Gracias por todo")
    }

    /**
     * Frases enteras de personas de verdad (las de GlideBench, que no van en el repositorio), con los toques
     * de las palabras de una letra. Se lanza a mano con -Dtrazos=carpeta [-Dfrases=N].
     */
    @Test fun `frases de personas de verdad`() {
        assumeTrue(System.getProperty("trazos") != null)
        GlideEngine.current = GlideEngine()
        val known = Brain.get(activity).sources
        val phrases = ArrayList<ArrayList<RealStroke>>()
        for (s in File(System.getProperty("trazos"), "es-ajuste.tsv").readLines().map(GlideBench::parse)) {
            if (s.before.isEmpty()) phrases += arrayListOf(s)
            else phrases.lastOrNull()?.takeIf { p -> p[0].person == s.person && p.joinToString(" ") { it.word } == s.before }?.add(s)
        }
        var words = 0
        var good = 0
        val wrong = ArrayList<String>()
        for (phrase in phrases.filter { it.size >= 5 }.take(Integer.getInteger("frases", 30))) {
            focus(PLAIN, clear = true)
            for (s in phrase) { fingers.follow(s.trail); pass(300) }
            pass(50)
            val meant = phrase.map { it.word }
            val got = text.split(' ')
            assertTrue("«$text»", Regex("[\\p{Lu}\\d][\\p{L}\\d']*( [\\p{L}\\d']+)*").matches(text))
            if (got.size != meant.size) { wrong += "${meant.joinToString(" ")} → $text"; continue }
            for ((i, word) in meant.withIndex()) {
                if (known.none { it.frequency(word.lowercase()) >= 0 }) continue
                words++
                if (got[i].equals(word, true)) good++ else wrong += "${meant.take(i).takeLast(3).joinToString(" ")} [$word] → ${got[i]}"
            }
        }
        println("$good de $words palabras; ${wrong.size} fallos:\n${wrong.joinToString("\n")}")
        assertTrue("$good de $words", good > 0.9 * words)
    }

    private companion object { const val PLAIN = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
}
