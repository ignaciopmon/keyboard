package io.github.ignaciopmon.meaculpa.ime

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.inputmethodservice.InputMethodService
import android.os.Looper
import android.text.InputType
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText
import android.widget.FrameLayout
import io.github.ignaciopmon.meaculpa.core.Key
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
import java.time.Duration

/** Las órdenes de edición con el servicio entero, que es quien cierra antes la palabra a medias. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-w411dp-h891dp-port-420dpi")
class EditServiceTest {
    private lateinit var activity: Activity
    private lateinit var service: MeaCulpaService
    private lateinit var field: EditText
    private lateinit var deck: KeyboardDeck
    private lateinit var clipboard: ClipboardManager
    private var known = listOf(0, 0)
    private var deaf = false

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Before fun prepare() {
        // El cerebro, con sus ajustes, es el mismo en todas las pruebas.
        Brain.get(org.robolectric.RuntimeEnvironment.getApplication()).settings.prefs.edit().clear().commit()
        activity = Robolectric.buildActivity(Activity::class.java).setup().windowFocusChanged(true).get()
        field = object : EditText(activity) {
            override fun onKeyDown(code: Int, event: KeyEvent) =
                if (event.isCtrlPressed && code in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) false else super.onKeyDown(code, event)
        }
        field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        activity.setContentView(FrameLayout(activity).apply { addView(field, ViewGroup.LayoutParams(-1, -2)) })
        field.requestFocus()
        clipboard = activity.getSystemService(ClipboardManager::class.java)
        clipboard.clearPrimaryClip()

        service = Robolectric.buildService(MeaCulpaService::class.java).create().get()
        val brain = Brain.get(service)
        val deadline = System.currentTimeMillis() + 20_000
        while (brain.sources.isEmpty() && System.currentTimeMillis() < deadline) { Thread.sleep(20); pass(1) }
        brain.forget()
        val info = EditorInfo()
        val connection = object : InputConnectionWrapper(field.onCreateInputConnection(info), false) {
            override fun getSelectedText(flags: Int) = if (deaf) null else super.getSelectedText(flags)
        }
        ReflectionHelpers.callInstanceMethod<Void>(
            InputMethodService::class.java, service, "doStartInput",
            ClassParameter.from(InputConnection::class.java, connection), ClassParameter.from(EditorInfo::class.java, info),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        val view = service.onCreateInputView()
        activity.addContentView(view, FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM))
        deck = ReflectionHelpers.getField(service, "deck")
        ReflectionHelpers.setField(InputMethodService::class.java, service, "mDecorViewVisible", true)
        service.onStartInputView(info, false)
        pass(50)
        assertTrue(service.isInputViewShown)
    }

    @After fun leave() = service.onDestroy()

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

    private fun type(text: String) = text.forEach { c ->
        val key: Key = deck.keys.painter.keys.first { it.key.id == if (c == ' ') "space" else c.toString() }.key
        deck.keys.listener!!.onChar(key, c.toString(), key.cx, key.cy, false)
        report()
    }

    private fun edit(vararg actions: Edit) = actions.forEach { service.edit(it); report() }
    private val text get() = field.text.toString()
    private val composing get() = BaseInputConnection.getComposingSpanStart(field.text) to BaseInputConnection.getComposingSpanEnd(field.text)

    @Test fun `lo pegado no se mezcla con la palabra a medias`() {
        clipboard.setPrimaryClip(ClipData.newPlainText(null, "mundo"))
        type("hola ")
        type("cru")
        assertEquals("hola cru".lowercase(), text.lowercase())
        assertEquals("«cru» está en curso", 5 to 8, composing)
        edit(Edit.PASTE)
        assertEquals("hola crumundo", text.lowercase())
        type("s")
        assertEquals("hola crumundos", text.lowercase())
        type(" x")
        assertEquals("hola crumundos x", text.lowercase())
    }

    @Test fun `la siguiente letra puede llegar antes que el aviso de la app`() {
        clipboard.setPrimaryClip(ClipData.newPlainText(null, "mundo"))
        type("cru")
        service.edit(Edit.PASTE); pass(20)
        type("s")
        assertEquals("crumundos", text.lowercase())
        service.edit(Edit.START); pass(20)
        type("a")
        assertEquals("acrumundos", text.lowercase())
    }

    @Test fun `mover con las flechas y seguir escribiendo`() {
        type("casa")
        edit(Edit.LEFT, Edit.LEFT)
        type("n")
        assertEquals("cansa", text.lowercase())
        edit(Edit.END); type("n")
        assertEquals("cansan", text.lowercase())
        edit(Edit.START); type("a")
        assertEquals("acansan", text.lowercase())
    }

    @Test fun `seleccionar, cortar y escribir encima`() {
        type("uno dos")
        edit(Edit.SELECT, Edit.LEFT, Edit.LEFT, Edit.LEFT)
        assertTrue(service.editing.selected)
        assertEquals("nada queda en curso", -1 to -1, composing)
        edit(Edit.CUT)
        assertFalse(service.editing.selecting)
        assertFalse(service.editing.selected)
        assertEquals("uno ", text.lowercase())
        assertEquals("dos", clipboard.primaryClip!!.getItemAt(0).text.toString())
        edit(Edit.SELECT_ALL)
        assertTrue(service.editing.selected)
        type("y")
        assertEquals("y", text.lowercase())
        type("a ")
        assertEquals("ya ", text.lowercase())
    }

    @Test fun `deshacer lo escrito y seguir`() {
        type("hola ")
        val before = text
        type("que")
        edit(Edit.UNDO)
        val undone = text
        assertTrue("«$undone»", undone.length < before.length + 3)
        edit(Edit.REDO)
        assertEquals(before + "que", text)
        type(" tal")
        assertEquals(before + "que tal", text)
    }

    @Test fun `el panel se entera de lo que se selecciona en la app`() {
        type("hola")
        service.show(Place.EDITING); pass(20)
        val panel = deck.panel as EditPanel
        fun label(i: Int) = panel.getChildAt(i).contentDescription.toString()
        val cut = (0 until panel.childCount).first { label(it) == "Seleccionar todo" }
        field.selectAll(); report()
        assertEquals("Cortar", label(cut))
        // Al borrar lo seleccionado, el aviso lo provoca el propio teclado y también cuenta.
        service.backspace(false); report()
        assertEquals("", text)
        assertEquals("Seleccionar todo", label(cut))
    }

    @Test fun `copiar algo tan grande que no cabe en un mensaje`() {
        // La app contesta, pero la respuesta no llega y Android da null.
        deaf = true
        type("uno dos")
        clipboard.setPrimaryClip(ClipData.newPlainText(null, "antes"))
        edit(Edit.COPY)
        assertEquals("sin nada seleccionado no se toca", "antes", clipboard.primaryClip!!.getItemAt(0).text.toString())
        edit(Edit.SELECT_ALL)
        edit(Edit.COPY)
        assertEquals("uno dos", clipboard.primaryClip!!.getItemAt(0).text.toString().lowercase())
        edit(Edit.SELECT_ALL)
        edit(Edit.CUT)
        assertEquals("", text)
    }

    @Test fun `con el traductor abierto, borrar en el panel borra en la app`() {
        Translator.replace(FakeTranslator())
        type("uno dos ")
        service.run(Shortcut.TRANSLATE); pass(20)
        type("hola")
        assertEquals("uno dos hello", text.lowercase())
        service.show(Place.EDITING); pass(20)
        val panel = deck.panel as EditPanel
        val erase = (0 until panel.childCount).map(panel::getChildAt).first { it.contentDescription == "Borrar" }
        erase.performClick(); report()
        assertEquals("uno dos hell", text.lowercase())
        edit(Edit.SELECT_ALL)
        erase.performClick(); report()
        assertEquals("", text)
        service.run(Shortcut.TRANSLATE); pass(20)
        Translator.replace(null)
    }

    @Test fun `el menu guarda el orden y la tira se entera`() {
        service.onHoldShortcut(Shortcut.UNDO); pass(600)
        val panel = deck.panel as ShortcutsPanel
        assertTrue(panel.customizing)
        assertEquals(deck.strip.top, panel.top)
        val tile = (0 until panel.childCount).map(panel::getChildAt).first { it.contentDescription == "Edición de texto" }
        tile.performAccessibilityAction(io.github.ignaciopmon.meaculpa.R.id.panels_before, null); pass(50)
        assertEquals(listOf(Shortcut.CLIPBOARD, Shortcut.TRANSLATE, Shortcut.UNDO, Shortcut.EDIT), deck.strip.shortcuts)
        assertTrue("sigue abierto", deck.panel === panel && panel.customizing)
        service.settings.prefs.edit().clear().commit()
    }

    @Test fun `lo puesto se marca tambien en el menu`() {
        assertEquals(emptySet<Shortcut>(), service.active)
        service.run(Shortcut.ONE_HANDED)
        assertEquals(setOf(Shortcut.ONE_HANDED), service.active)
        assertEquals(service.active, deck.strip.active)
        service.run(Shortcut.ONE_HANDED)
        assertEquals(emptySet<Shortcut>(), service.active)
    }
}
