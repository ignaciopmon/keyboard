package io.github.ignaciopmon.meaculpa.ime

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import android.widget.LinearLayout
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.core.Geometry
import io.github.ignaciopmon.meaculpa.core.Layouts
import io.github.ignaciopmon.meaculpa.core.Page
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
import java.io.File
import java.time.Duration

/** La edición sobre un campo de Android de verdad, y el panel con toques de verdad. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-w411dp-h891dp-port-420dpi")
class EditPanelTest : Desk {
    private lateinit var activity: Activity
    private lateinit var field: EditText
    private lateinit var other: EditText
    private lateinit var connection: InputConnection
    private lateinit var deck: KeyboardDeck
    private lateinit var panel: EditPanel
    private lateinit var clipboard: ClipboardManager
    private val d get() = activity.resources.displayMetrics.density

    override lateinit var settings: Settings
    override lateinit var palette: Palette
    override val editor: EditorInfo? = null
    override val remembers = true
    override lateinit var editing: Editing
    private var erased = 0
    override fun show(place: Place) { deck.panel = if (place == Place.KEYS) null else panel }
    override fun run(shortcut: Shortcut) = Unit
    override fun edit(action: Edit) = editing.perform(action)
    override fun insert(text: String) = Unit
    override fun backspace(repeating: Boolean) { erased++ }
    override fun say(text: String) = Unit
    override fun launch(intent: Intent) = Unit

    @Before fun prepare() {
        // Sin el foco de la ventana, Android descarta las teclas.
        activity = Robolectric.buildActivity(Activity::class.java).setup().windowFocusChanged(true).get()
        settings = Settings(activity)
        clipboard = activity.getSystemService(ClipboardManager::class.java)
        clipboard.clearPrimaryClip()
        write("hola mundo\nadiós mundo")
    }

    private fun write(text: String, type: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE) {
        other = EditText(activity)
        // Robolectric escribe la letra aunque vaya con Ctrl; en Android esa tecla no tiene letra.
        field = object : EditText(activity) {
            override fun onKeyDown(code: Int, event: KeyEvent) =
                if (event.isCtrlPressed && code in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) false else super.onKeyDown(code, event)
        }.apply { inputType = type; setText(text) }
        val below = EditText(activity)
        activity.setContentView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            for (it in listOf(other, field, below)) addView(it, ViewGroup.LayoutParams(-1, -2))
        })
        pass(50)
        field.requestFocus()
        field.setSelection(text.length)
        connection = field.onCreateInputConnection(EditorInfo())
        editing = Editing({ connection })
    }

    private fun build(theme: Theme) {
        palette = Palettes.of(activity, theme, false)
        deck = KeyboardDeck(activity, palette)
        deck.keys.setGeometry(Geometry(Layouts.of(Page.LETTERS, false, true)), false)
        deck.strip.shortcuts = settings.shortcuts.take(Settings.STRIP_SIZE)
        panel = EditPanel(activity, this)
        activity.addContentView(deck, android.widget.FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM))
        show(Place.EDITING)
        pass(20)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun perform(vararg actions: Edit) = actions.forEach { editing.perform(it); pass(20) }
    private val selection get() = field.selectionStart to field.selectionEnd
    private val clip get() = clipboard.primaryClip?.getItemAt(0)?.text?.toString()

    private fun picture(name: String) {
        val bitmap = Bitmap.createBitmap(deck.width, deck.height, Bitmap.Config.ARGB_8888)
        deck.draw(Canvas(bitmap))
        File("build/pictures").mkdirs()
        File("build/pictures/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // --- Órdenes sobre un EditText -----------------------------------------------------------------

    @Test fun `las flechas mueven el cursor`() {
        perform(Edit.LEFT, Edit.LEFT)
        assertEquals(20 to 20, selection)
        perform(Edit.RIGHT)
        assertEquals(21 to 21, selection)
        perform(Edit.UP)
        assertTrue("$selection", field.selectionEnd <= 10)
        perform(Edit.DOWN)
        assertTrue("$selection", field.selectionEnd > 10)
        perform(Edit.START); assertEquals(0 to 0, selection)
        perform(Edit.END); assertEquals(22 to 22, selection)
        assertEquals("hola mundo\nadiós mundo", field.text.toString())
    }

    @Test fun `en los bordes no se salta a otro campo`() {
        perform(Edit.START, Edit.UP, Edit.LEFT, Edit.UP)
        assertTrue(field.isFocused)
        assertEquals(0 to 0, selection)
        perform(Edit.END, Edit.DOWN, Edit.RIGHT, Edit.DOWN)
        assertTrue(field.isFocused)
        assertEquals(22 to 22, selection)
        write("", InputType.TYPE_CLASS_TEXT)
        perform(Edit.UP, Edit.DOWN, Edit.LEFT, Edit.RIGHT, Edit.START, Edit.END)
        assertTrue(field.isFocused)
    }

    @Test fun `con Seleccionar las flechas amplian`() {
        perform(Edit.SELECT, Edit.LEFT, Edit.LEFT, Edit.LEFT)
        assertTrue(editing.selecting)
        assertEquals(22 to 19, selection)
        perform(Edit.RIGHT)
        assertEquals(22 to 20, selection)
        perform(Edit.START); assertEquals(22 to 0, selection)
        // Vuelve a encoger desde el mismo extremo.
        perform(Edit.RIGHT); assertEquals(22 to 1, selection)
        perform(Edit.END); assertEquals(22 to 22, selection)
        perform(Edit.UP)
        assertTrue("$selection", field.selectionStart == 22 && field.selectionEnd < 11)
        perform(Edit.SELECT)
        assertFalse(editing.selecting)
        // Sin él, la flecha deshace la selección en vez de ampliarla.
        perform(Edit.RIGHT)
        assertEquals(field.selectionStart, field.selectionEnd)
        perform(Edit.LEFT)
        assertEquals(field.selectionStart, field.selectionEnd)
    }

    @Test fun `seleccionar en el borde no deja Mayus puesta`() {
        perform(Edit.START, Edit.SELECT, Edit.LEFT, Edit.UP, Edit.SELECT, Edit.RIGHT)
        assertEquals(1 to 1, selection)
        assertTrue(field.isFocused)
    }

    @Test fun `seleccionar todo, copiar, cortar y pegar`() {
        perform(Edit.SELECT_ALL)
        assertEquals(0 to 22, selection)
        editing.selecting = true
        perform(Edit.COPY)
        assertEquals("hola mundo\nadiós mundo", clip)
        assertFalse(editing.selecting)
        perform(Edit.END, Edit.PASTE)
        assertEquals("hola mundo\nadiós mundohola mundo\nadiós mundo", field.text.toString())
        perform(Edit.START, Edit.SELECT, Edit.RIGHT, Edit.RIGHT, Edit.RIGHT, Edit.RIGHT, Edit.CUT)
        assertFalse(editing.selecting)
        assertEquals("hola", clip)
        assertEquals(" mundo\nadiós mundohola mundo\nadiós mundo", field.text.toString())
        perform(Edit.PASTE)
        assertTrue(field.text.startsWith("hola mundo"))
    }

    @Test fun `copiar o cortar sin seleccion no vacia el portapapeles`() {
        clipboard.setPrimaryClip(ClipData.newPlainText(null, "guardado"))
        perform(Edit.COPY, Edit.CUT)
        assertEquals("guardado", clip)
        assertEquals("hola mundo\nadiós mundo", field.text.toString())
    }

    @Test fun `deshacer y rehacer`() {
        connection.commitText(" cruel", 1); pass(20)
        assertEquals("hola mundo\nadiós mundo cruel", field.text.toString())
        perform(Edit.UNDO)
        assertEquals("hola mundo\nadiós mundo", field.text.toString())
        perform(Edit.REDO)
        assertEquals("hola mundo\nadiós mundo cruel", field.text.toString())
        perform(Edit.SELECT_ALL, Edit.CUT)
        assertEquals("", field.text.toString())
        perform(Edit.UNDO)
        assertEquals("hola mundo\nadiós mundo cruel", field.text.toString())
    }

    @Test fun capturas() {
        for (theme in listOf(Theme.LIGHT, Theme.DARK)) {
            build(theme); picture("editar-${theme.name.lowercase()}")
            clipboard.setPrimaryClip(ClipData.newPlainText(null, "algo"))
            perform(Edit.SELECT, Edit.LEFT)
            panel.refresh()
            picture("editar-seleccionando-${theme.name.lowercase()}")
            editing.selecting = false
            clipboard.clearPrimaryClip()
        }
    }

    // --- El panel -----------------------------------------------------------------------------------

    private fun find(label: Int): View {
        val name = activity.getString(label)
        return (0 until panel.childCount).map(panel::getChildAt).first { it.contentDescription == name }
    }

    private fun touch(action: Int, view: View) {
        val now = SystemClock.uptimeMillis()
        val e = MotionEvent.obtain(now, now, action, view.x + view.width / 2f, panel.top + view.y + view.height / 2f, 0)
        deck.dispatchTouchEvent(e)
        e.recycle()
        panel.refresh() // Lo hace el servicio cuando la app avisa de que ha cambiado la selección.
    }

    private fun press(label: Int, hold: Long = 30) {
        val view = find(label)
        touch(MotionEvent.ACTION_DOWN, view); pass(hold); touch(MotionEvent.ACTION_UP, view); pass(30)
        panel.refresh()
    }

    @Test fun `los botones hacen lo que dicen`() {
        build(Theme.LIGHT)
        press(R.string.panels_start); assertEquals(0 to 0, selection)
        press(R.string.panels_right); assertEquals(1 to 1, selection)
        press(R.string.panels_left); assertEquals(0 to 0, selection)
        press(R.string.panels_select)
        assertTrue(find(R.string.panels_select).isSelected)
        repeat(4) { press(R.string.panels_right) }
        assertEquals(0 to 4, selection)
        press(R.string.panels_copy)
        assertEquals("hola", clip)
        assertFalse(find(R.string.panels_select).isSelected)
        press(R.string.panels_end); press(R.string.panels_paste)
        assertEquals("hola mundo\nadiós mundohola", field.text.toString())
        press(R.string.panels_select_all); assertEquals(0 to 26, selection)
        press(R.string.panels_cut)
        assertEquals("", field.text.toString())
        press(R.string.panels_back)
        assertEquals(null, deck.panel)
    }

    @Test fun `cortar, copiar y pegar solo si se puede`() {
        build(Theme.LIGHT)
        fun has(label: Int) = (0 until panel.childCount).any { panel.getChildAt(it).contentDescription == activity.getString(label) }
        assertTrue(has(R.string.panels_select_all) && !has(R.string.panels_cut))
        assertFalse(find(R.string.panels_copy).isEnabled)
        assertFalse(find(R.string.panels_paste).isEnabled)
        press(R.string.panels_copy); press(R.string.panels_paste)
        assertEquals("hola mundo\nadiós mundo", field.text.toString())
        clipboard.setPrimaryClip(ClipData.newPlainText(null, "!")); pass(20)
        assertTrue("al copiar algo fuera se puede pegar", find(R.string.panels_paste).isEnabled)
        press(R.string.panels_select_all)
        assertTrue(has(R.string.panels_cut) && !has(R.string.panels_select_all))
        assertTrue(find(R.string.panels_copy).isEnabled)
    }

    @Test fun `mantener pulsado repite hasta soltar`() {
        build(Theme.LIGHT)
        press(R.string.panels_left, hold = 400 + 55 * 5 + 10)
        assertEquals(22 - 1 - 6, field.selectionEnd)
        pass(500)
        assertEquals(22 - 1 - 6, field.selectionEnd)
        press(R.string.panels_erase, hold = 400 + 55 * 3 + 10)
        assertEquals(5, erased)
        // Seleccionar no repite: se apagaría solo.
        press(R.string.panels_select, hold = 1500)
        assertTrue(editing.selecting)
        // Borrar lo seleccionado acaba con el modo.
        press(R.string.panels_erase)
        assertFalse(editing.selecting)
    }

    @Test fun `al cerrar no queda nada en marcha`() {
        build(Theme.LIGHT)
        press(R.string.panels_select)
        touch(MotionEvent.ACTION_DOWN, find(R.string.panels_left)); pass(500)
        show(Place.KEYS)
        val end = field.selectionEnd
        assertTrue(end < 22)
        pass(1000)
        assertEquals(end, field.selectionEnd)
        assertFalse(editing.selecting)
        show(Place.EDITING); pass(20)
        assertFalse(find(R.string.panels_select).isSelected)
    }

    @Test fun `soltar fuera de un boton no lo pulsa`() {
        build(Theme.LIGHT)
        val all = find(R.string.panels_select_all)
        touch(MotionEvent.ACTION_DOWN, all); pass(30)
        touch(MotionEvent.ACTION_UP, find(R.string.panels_left)); pass(30)
        assertEquals(22 to 22, selection)
    }

    @Test @Config(qualifiers = "es-w891dp-h411dp-land-420dpi")
    fun `en horizontal los botones siguen siendo pulsables`() {
        build(Theme.LIGHT); picture("editar-horizontal")
        for (i in 0 until panel.childCount) panel.getChildAt(i).let { assertTrue("${it.contentDescription}", it.height >= 32 * d && it.bottom <= panel.height) }
    }
}
