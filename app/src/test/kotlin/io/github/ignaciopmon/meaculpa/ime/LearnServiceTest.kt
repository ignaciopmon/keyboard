package io.github.ignaciopmon.meaculpa.ime

import android.app.Activity
import android.app.Application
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
import java.io.File
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/** Que lo que se escribe con los dedos se aprenda, se note en la tira y siga ahí al volver; y que donde no se debe, no. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-rES-w411dp-h891dp-port-420dpi")
class LearnServiceTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private lateinit var service: MeaCulpaService
    private lateinit var activity: Activity
    private lateinit var brain: Brain
    private val text: Editable = Editable.Factory.getInstance().newEditable("")
    private var app = AppField()
    private val deck get() = (root as ViewGroup).getChildAt(0) as KeyboardDeck
    private lateinit var root: View
    private val fingers = Fingers { deck.keys }

    @Before fun prepare() { activity = Robolectric.buildActivity(Activity::class.java).setup().get(); boot() }
    @After fun close() { brain.settings.prefs.edit().clear().commit(); reborn() }

    private fun reborn() = Brain::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)

    /** Arranca el teclado en un proceso nuevo, con lo que haya guardado. */
    private fun boot() {
        reborn()
        brain = Brain.get(context)
        val deadline = System.currentTimeMillis() + 30_000
        while (brain.sources.isEmpty() && System.currentTimeMillis() < deadline) { Thread.sleep(20); pass(1) }
        service = Robolectric.buildService(MeaCulpaService::class.java).create().get()
        focus()
    }

    /** Android mata el proceso: sin despedirse, pasado lo que tarda en guardarse solo. */
    private fun kill() { pass(5000); Thread.sleep(500); boot() }

    private inner class AppField : BaseInputConnection(View(context), true) {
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

        fun tell() {
            if (depth > 0) return
            val old = last
            last = listOf(Selection.getSelectionStart(text), Selection.getSelectionEnd(text), getComposingSpanStart(text), getComposingSpanEnd(text))
            val new = last
            if (new != old) later.postDelayed({ service.onUpdateSelection(old[0], old[1], new[0], new[1], new[2], new[3]) }, 15)
        }
    }

    private fun focus(type: Int = MESSAGE, options: Int = 0) {
        text.clear(); Selection.setSelection(text, 0); app = AppField()
        val info = EditorInfo().apply { inputType = type; imeOptions = options; initialSelStart = 0; initialSelEnd = 0 }
        ReflectionHelpers.callInstanceMethod<Void>(
            InputMethodService::class.java, service, "doStartInput",
            ClassParameter.from(InputConnection::class.java, app), ClassParameter.from(EditorInfo::class.java, info), ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        ReflectionHelpers.setField(InputMethodService::class.java, service, "mDecorViewVisible", true)
        root = service.onCreateInputView()
        activity.setContentView(root, ViewGroup.LayoutParams(-1, -2))
        service.onStartInputView(info, false)
        pass(50)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun strip() = deck.strip.suggestions.words

    /** Teclea [what]; una mayúscula se pone con su tecla si no estaba ya puesta. */
    private fun type(what: String) {
        for (c in what) {
            if (c.isUpperCase() && deck.keys.shift == Shift.OFF) fingers.run { press(at("shift")); lift(); pass(80) }
            fingers.tap(c.lowercase())
        }
        pass(50)
    }

    /** El botón de enviar es de la app: vacía el campo y avisa del cursor, sin más. */
    private fun send() { app.finishComposingText(); text.clear(); Selection.setSelection(text, 0); app.tell(); pass(100) }

    @Test fun `una palabra suya se propone, se respeta, se desliza y lleva su mayuscula, tambien tras morir el proceso`() {
        repeat(3) { type("Vamos a gatzaga con Zurine"); send() }
        assertEquals("${brain.habits.words}", 3f, brain.habits.words["gatzaga"]); assertEquals(3f, brain.habits.words["zurine"])
        repeat(2) { round ->
            val where = if (round == 0) "recién aprendida" else "en otro proceso"
            type("Mañana voy a gat"); assertTrue("$where: ${strip()}", "gatzaga" in strip()); send()
            type("Mañana voy a gatzaga "); assertEquals(where, "Mañana voy a gatzaga ", text.toString()); send()
            type("Hemos quedado con zuri"); assertTrue("$where: ${strip()}", "Zurine" in strip()); send()
            type("Vamos a "); assertTrue("$where: ${strip()}", "gatzaga" in strip())
            fingers.slide("gatzaga"); pass(100); fingers.slide("con"); pass(100); fingers.slide("zurine"); pass(100)
            assertEquals(where, "Vamos a gatzaga con Zurine", text.toString()); send()
            if (round == 0) kill()
        }
        assertTrue("${brain.ownWords()}", brain.ownWords().containsAll(listOf("gatzaga", "Zurine")))
    }

    @Test fun `un trozo de palabra que deja un espacio sin querer no pasa a ser suyo`() {
        repeat(4) { type("Vuelvo en diciem <bre"); assertEquals("Vuelvo en diciembre", text.toString()); send() }
        repeat(3) { type("Voy con zuri <ne"); assertEquals("Voy con zurine", text.toString()); send() }
        assertEquals(listOf("zurine"), brain.ownWords()); assertEquals(0, brain.waiting())
        type("Vuelvo en dicie"); assertFalse("${strip()}", "diciem" in strip())
    }

    @Test fun `en contrasenas, campos privados e incognito no queda ni rastro`() {
        type("Vamos a casa "); send()
        pass(5000); Thread.sleep(500)
        fun files() = listOf(context.dataDir, context.createDeviceProtectedStorageContext().dataDir)
            .flatMap { it.walk().filter(File::isFile).toList() }.associate { it.path to it.readBytes().toString(Charsets.ISO_8859_1) }
        val before = files()
        assertTrue("${before.keys}", before.any { it.key.endsWith("habits.json") && "casa" in it.value })
        val taps = brain.portrait.stats.taps
        val spots = listOf<Pair<String, () -> Unit>>(
            "contraseña" to { focus(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD) },
            "contraseña a la vista" to { focus(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD) },
            "campo privado" to { focus(options = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) },
            "incógnito" to { brain.settings.incognito = true; focus() },
        )
        for ((name, open) in spots) {
            open()
            repeat(3) { type("la gatzaga de Zurine "); if (deck.keys.glides) { fingers.slide("hola"); fingers.slide("gatzaga") }; type("ñu"); send() }
            type("gatzaga")
            service.onFinishInputView(true); service.onFinishInput(); pass(5000)
            assertEquals(name, 0, brain.waiting() + brain.ownWords().size)
            assertEquals(name, setOf("vamos", "a", "casa"), brain.habits.words.keys.toSet())
            assertTrue(name, brain.habits.cases.isEmpty() && brain.habits.recent().size == 3)
            assertEquals(name, taps, brain.portrait.stats.taps)
        }
        Thread.sleep(500)
        brain.settings.incognito = false
        val after = files()
        for ((path, content) in after) if (!path.contains("shared_prefs")) assertEquals(path, before[path], content)
        assertFalse(after.any { "gatzaga" in it.value.lowercase() || "zurine" in it.value.lowercase() })
    }

    @Test fun `borrar lo aprendido no deja nada, ni a medias`() {
        repeat(2) { type("Vamos a gatzaga con Zurine"); send() }
        type("Dile a gatz")
        brain.clearPersonal(); brain.forget()
        pass(5000); Thread.sleep(500)
        assertEquals(0, brain.vocabulary() + brain.waiting() + brain.habits.pairs.size + brain.habits.cases.size + brain.portrait.stats.taps)
        assertFalse(context.filesDir.walk().filter(File::isFile).any { "gatzaga" in it.readText().lowercase() })
        // Y se sigue aprendiendo desde cero.
        send()
        repeat(2) { type("Voy a gatzaga"); send() }
        assertEquals(listOf("gatzaga"), brain.ownWords())
    }

    private companion object {
        const val MESSAGE = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
    }
}
