package io.github.ignaciopmon.meaculpa.ime

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.core.Geometry
import io.github.ignaciopmon.meaculpa.core.Layouts
import io.github.ignaciopmon.meaculpa.core.Page
import io.github.ignaciopmon.meaculpa.ime.Shortcut.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.io.File
import java.time.Duration

/** El menú de accesos dentro del teclado entero, con toques de verdad. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-w411dp-h891dp-port-420dpi")
class ShortcutsPanelTest : Desk {
    private lateinit var activity: Activity
    private lateinit var deck: KeyboardDeck
    private lateinit var panel: ShortcutsPanel
    private val d get() = activity.resources.displayMetrics.density
    private val ran = ArrayList<Shortcut>()

    override lateinit var settings: Settings
    override lateinit var palette: Palette
    override val editor: EditorInfo? = null
    override val remembers = true
    override var active = emptySet<Shortcut>()
    override fun show(place: Place) { deck.panel = if (place == Place.KEYS) null else panel }
    override fun run(shortcut: Shortcut) { ran += shortcut }
    override fun edit(action: Edit) = Unit
    override fun insert(text: String) = Unit
    override fun backspace(repeating: Boolean) = Unit
    override fun say(text: String) = Unit
    override fun launch(intent: Intent) = Unit

    private val dress = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        deck.strip.shortcuts = settings.shortcuts.take(Settings.STRIP_SIZE)
    }

    @Before fun prepare() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        settings = Settings(activity)
        settings.prefs.edit().clear().commit()
        settings.prefs.registerOnSharedPreferenceChangeListener(dress)
        build(Theme.LIGHT)
    }

    private fun build(theme: Theme, height: Int = 100, width: Int = -1) {
        palette = Palettes.of(activity, theme, false)
        deck = KeyboardDeck(activity, palette)
        deck.keys.heightPercent = (height).toFloat()
        deck.keys.setGeometry(Geometry(Layouts.of(Page.LETTERS, false, true)), false)
        deck.strip.shortcuts = settings.shortcuts.take(Settings.STRIP_SIZE)
        panel = ShortcutsPanel(activity, this)
        activity.setContentView(deck, ViewGroup.LayoutParams(width, -2))
        pass(0)
    }

    private fun open() { show(Place.SHORTCUTS); pass(20) }
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private var downAt = 0L
    private fun touch(action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downAt = now
        val e = MotionEvent.obtain(downAt, now, action, x, y, 0)
        deck.dispatchTouchEvent(e)
        e.recycle()
    }

    private fun tap(p: Pair<Float, Float>) {
        touch(MotionEvent.ACTION_DOWN, p.first, p.second); pass(30)
        touch(MotionEvent.ACTION_UP, p.first, p.second); pass(30)
    }

    private fun move(from: Pair<Float, Float>, to: Pair<Float, Float>, steps: Int = 8, each: Long = 16) {
        for (i in 1..steps) {
            touch(MotionEvent.ACTION_MOVE, from.first + (to.first - from.first) * i / steps, from.second + (to.second - from.second) * i / steps)
            pass(each)
        }
    }

    private fun swipe(from: Pair<Float, Float>, to: Pair<Float, Float>, each: Long = 16) {
        touch(MotionEvent.ACTION_DOWN, from.first, from.second)
        move(from, to, each = each)
        touch(MotionEvent.ACTION_UP, to.first, to.second)
    }

    /** Coge lo que hay en [from], lo lleva a [to] y lo suelta. */
    private fun drag(from: Pair<Float, Float>, to: Pair<Float, Float>, hold: Long = 300) {
        touch(MotionEvent.ACTION_DOWN, from.first, from.second); pass(hold)
        move(from, to)
        pass(300)
        touch(MotionEvent.ACTION_UP, to.first, to.second); pass(600)
    }

    private fun find(label: Int): View {
        val name = activity.getString(label)
        return (0 until panel.childCount).map(panel::getChildAt).first { it.contentDescription == name }
    }

    /** Centro de un botón del panel, en coordenadas del teclado. */
    private fun at(view: View) = panel.left + view.x + view.width / 2f to panel.top + view.y + view.height / 2f
    private fun at(shortcut: Shortcut) = at(find(shortcut.label))
    private fun shows(shortcut: Shortcut) = find(shortcut.label).let { it.visibility == View.VISIBLE && it.x >= 0 && it.x + it.width <= panel.width && it.y + it.height <= panel.height }

    private fun picture(name: String) {
        val bitmap = Bitmap.createBitmap(deck.width, deck.height, Bitmap.Config.ARGB_8888)
        deck.draw(Canvas(bitmap))
        File("build/pictures").mkdirs()
        File("build/pictures/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun capturas() {
        for (theme in listOf(Theme.LIGHT, Theme.DARK)) {
            val name = theme.name.lowercase()
            active = setOf(ONE_HANDED)
            build(theme); open(); picture("menu-$name")
            tap(at(find(R.string.panels_customize))); pass(600); picture("menu-personalizar-$name")
            val from = at(EDIT); val to = at(UNDO)
            touch(MotionEvent.ACTION_DOWN, from.first, from.second); pass(300)
            move(from, to.first to to.second + 14 * d); pass(400); picture("menu-arrastrando-$name")
            touch(MotionEvent.ACTION_CANCEL, to.first, to.second); pass(600)
            build(theme, height = 80); open(); picture("menu-bajo-$name")
            val y = panel.top + 60 * d
            touch(MotionEvent.ACTION_DOWN, 300 * d, y); move(300 * d to y, 150 * d to y); picture("menu-pasando-$name")
            touch(MotionEvent.ACTION_UP, 150 * d, y); pass(700); picture("menu-pagina-2-$name")
            build(theme, height = 130); open(); picture("menu-alto-$name")
        }
    }

    // --- Menú --------------------------------------------------------------------------------------

    @Test fun `tocar una pildora la pone en marcha`() {
        open()
        for (s in settings.shortcuts.drop(Settings.STRIP_SIZE)) {
            assertTrue("$s", shows(s))
            tap(at(s))
        }
        assertEquals(settings.shortcuts.drop(Settings.STRIP_SIZE), ran)
        // Los de la tira los enseña la tira, no el menú.
        for (s in settings.shortcuts.take(Settings.STRIP_SIZE)) assertEquals(View.INVISIBLE, find(s.label).visibility)
        assertEquals(View.VISIBLE, deck.strip.visibility)
    }

    @Test fun `cabe a cualquier altura sin pisarse`() {
        for (height in 80..130 step 5) {
            build(Theme.LIGHT, height); open()
            val seen = settings.shortcuts.drop(Settings.STRIP_SIZE).filter(::shows).map { find(it.label) }
            assertTrue("$height: ${seen.size}", seen.size >= 6)
            assertEquals(if (seen.size == 8) 1 else 2, panel.pages)
            val pencil = find(R.string.panels_customize)
            for (a in seen) {
                assertTrue("$height", a.y >= 0 && a.y + a.height <= pencil.y + pencil.height / 2f - 16 * d)
                assertTrue("$height: ${a.height / d}", a.height >= 40 * d)
                for (b in seen) if (a !== b) assertTrue(a.x + a.width <= b.x || b.x + b.width <= a.x || a.y + a.height <= b.y || b.y + b.height <= a.y)
            }
        }
    }

    @Test fun `las paginas se deslizan y se anclan`() {
        build(Theme.LIGHT, height = 80); open()
        val y = panel.top + 60 * d
        assertEquals(2, panel.pages)
        assertTrue(shows(EDIT)); assertFalse(shows(KEYBOARDS))
        // Un poco y despacio: vuelve a su sitio.
        touch(MotionEvent.ACTION_DOWN, 250 * d, y); move(250 * d to y, 170 * d to y, each = 60); pass(200)
        touch(MotionEvent.ACTION_MOVE, 170 * d, y); touch(MotionEvent.ACTION_UP, 170 * d, y); pass(700)
        assertTrue(shows(EDIT)); assertFalse(shows(KEYBOARDS))
        // Igual de poco pero deprisa: pasa de página.
        swipe(250 * d to y, 170 * d to y, each = 8); pass(700)
        assertFalse(shows(EDIT)); assertTrue(shows(KEYBOARDS))
        // En la última no hay más: no se va a ningún sitio.
        swipe(250 * d to y, 60 * d to y, each = 8); pass(700)
        assertTrue(shows(KEYBOARDS))
        assertEquals(emptyList<Shortcut>(), ran)
        tap(at(KEYBOARDS))
        assertEquals(listOf(KEYBOARDS), ran)
        swipe(100 * d to y, 330 * d to y); pass(700)
        assertTrue(shows(EDIT))
        // Al volver a abrirlo empieza por la primera.
        swipe(250 * d to y, 100 * d to y); pass(700)
        show(Place.KEYS); open()
        assertTrue(shows(EDIT))
    }

    @Test fun `frenar una pagina en marcha no pulsa nada`() {
        build(Theme.LIGHT, height = 80); open()
        val y = panel.top + 60 * d
        // A medio camino y sin soltar aún: el segundo toque cae sobre una píldora.
        touch(MotionEvent.ACTION_DOWN, 250 * d, y); move(250 * d to y, 150 * d to y)
        touch(MotionEvent.ACTION_UP, 150 * d, y)
        touch(MotionEvent.ACTION_DOWN, 90 * d, y); touch(MotionEvent.ACTION_UP, 90 * d, y); pass(700)
        assertEquals(emptyList<Shortcut>(), ran)
        assertTrue(shows(EDIT) != shows(KEYBOARDS))
    }

    @Test @Config(qualifiers = "es-w891dp-h411dp-land-420dpi")
    fun `en horizontal caben mas columnas`() {
        open()
        picture("menu-horizontal")
        assertEquals(1, panel.pages)
        for (s in settings.shortcuts.drop(Settings.STRIP_SIZE)) assertTrue("$s", shows(s))
        tap(at(find(R.string.panels_customize))); pass(600)
        picture("menu-horizontal-personalizar")
        drag(at(settings.shortcuts[4]), at(settings.shortcuts[0]))
        assertEquals(listOf(EDIT, TRANSLATE, UNDO, SETTINGS, CLIPBOARD), settings.shortcuts.take(5))
    }

    @Test fun `en un teclado estrecho tambien`() {
        build(Theme.LIGHT, width = (330 * d).toInt()); open()
        picture("menu-estrecho")
        pass(2600); picture("menu-estrecho-pasando")
        assertTrue(settings.shortcuts.drop(Settings.STRIP_SIZE).count(::shows) >= 6)
    }

    // --- Personalizar ------------------------------------------------------------------------------

    private fun customize() {
        open()
        tap(at(find(R.string.panels_customize))); pass(600)
        assertTrue(panel.customizing)
    }

    @Test fun `personalizar tapa la tira y acaba con el visto`() {
        customize()
        assertEquals(deck.strip.top, panel.top)
        assertEquals(deck.keys.bottom, panel.bottom)
        for (s in settings.shortcuts.take(Settings.STRIP_SIZE)) assertTrue("$s", shows(s))
        // Cada uno, justo encima del icono que dibuja la tira.
        val step = (deck.width - 2 * 22.8f * d) / 5
        settings.shortcuts.take(4).forEachIndexed { i, s ->
            assertEquals(22.8f * d + step * (i + 1), at(s).first, 1.5f)
            assertEquals(23.3f * d, at(s).second, 1.5f)
        }
        tap(at(CLIPBOARD)); tap(at(EDIT))
        assertEquals(emptyList<Shortcut>(), ran)
        tap(at(find(R.string.panels_customize_done))); pass(600)
        assertFalse(panel.customizing)
        assertEquals(deck.strip.bottom, panel.top)
        assertNull(settings.prefs.getString("shortcuts", null))
        tap(at(EDIT))
        assertEquals(listOf(EDIT), ran)
    }

    @Test fun `arrastrar dentro del menu corre a las demas`() {
        customize()
        drag(at(INCOGNITO), at(EMOJI))
        val expected = listOf(CLIPBOARD, TRANSLATE, UNDO, SETTINGS, EDIT, INCOGNITO, EMOJI, ONE_HANDED, RESIZE, FLOATING, THEME, KEYBOARDS)
        assertEquals(expected, settings.shortcuts)
        // En pantalla están en ese orden, de izquierda a derecha y de arriba abajo.
        val shown = expected.drop(4).map(::at)
        assertEquals(shown, shown.sortedWith(compareBy({ (it.second / d).toInt() }, { it.first })))
        assertEquals(expected.take(4), deck.strip.shortcuts)
    }

    @Test fun `del menu a la tira se cambian el sitio`() {
        customize()
        drag(at(THEME), at(TRANSLATE))
        assertEquals(listOf(CLIPBOARD, THEME, UNDO, SETTINGS), settings.shortcuts.take(4))
        assertEquals(settings.shortcuts.take(4), deck.strip.shortcuts)
        assertEquals("Traducir ocupa el hueco de Tema", 5 + 4, settings.shortcuts.indexOf(TRANSLATE))
        assertEquals(12, settings.shortcuts.toSet().size)
        // Y de la tira al menú, sin esperar a que se levante.
        drag(at(CLIPBOARD), at(EDIT), hold = 0)
        assertEquals(EDIT, settings.shortcuts[0])
        assertEquals(CLIPBOARD, settings.shortcuts[4])
        // Dentro de la tira.
        drag(at(EDIT), at(SETTINGS), hold = 0)
        assertEquals(listOf(THEME, UNDO, SETTINGS, EDIT), settings.shortcuts.take(4))
        tap(at(find(R.string.panels_customize_done))); pass(600)
        assertEquals(View.INVISIBLE, find(THEME.label).visibility)
        assertTrue(shows(CLIPBOARD))
    }

    @Test fun `solo cuenta donde se suelta, no por donde se pasa`() {
        customize()
        val from = at(KEYBOARDS)
        touch(MotionEvent.ACTION_DOWN, from.first, from.second); pass(300)
        for (stop in listOf(at(EDIT), at(CLIPBOARD), at(SETTINGS))) { move(from, stop); pass(400) }
        move(at(SETTINGS), from); pass(400)
        touch(MotionEvent.ACTION_UP, from.first, from.second); pass(600)
        assertEquals(Shortcut.entries, settings.shortcuts)
    }

    @Test fun `si se cancela el gesto todo queda como estaba`() {
        customize()
        val from = at(THEME); val to = at(CLIPBOARD)
        touch(MotionEvent.ACTION_DOWN, from.first, from.second); pass(300)
        move(from, to); pass(300)
        touch(MotionEvent.ACTION_CANCEL, to.first, to.second); pass(600)
        assertEquals(Shortcut.entries, settings.shortcuts)
        assertEquals(from, at(THEME))
    }

    @Test fun `mantener pulsada una pildora del menu ya la coge`() {
        open()
        val from = at(FLOATING)
        touch(MotionEvent.ACTION_DOWN, from.first, from.second); pass(700)
        assertTrue(panel.customizing)
        // Sigue bajo el dedo aunque el panel haya crecido hacia arriba.
        assertEquals(from.second, at(FLOATING).second, 4 * d)
        val to = at(CLIPBOARD)
        move(from, to); pass(300)
        touch(MotionEvent.ACTION_UP, to.first, to.second); pass(600)
        assertEquals(FLOATING, settings.shortcuts[0])
        assertEquals(CLIPBOARD, settings.shortcuts[8])
        assertEquals(emptyList<Shortcut>(), ran)
    }

    @Test fun `desde la tira se abre ya personalizando`() {
        // Lo que hace el servicio al mantener pulsado un acceso.
        show(Place.SHORTCUTS); panel.customize(); pass(600)
        assertEquals(deck.strip.top, panel.top)
        assertTrue(shows(CLIPBOARD) && shows(EDIT))
        drag(at(EMOJI), at(UNDO))
        assertEquals(EMOJI, settings.shortcuts[2])
        // Cerrar y volver a abrir deja el menú normal.
        show(Place.KEYS); open()
        assertFalse(panel.customizing)
        assertEquals(deck.strip.bottom, panel.top)
        assertTrue(shows(UNDO)); assertFalse(shows(EMOJI))
    }

    @Test fun `la lista se desplaza y avanza sola al arrastrar hasta el borde`() {
        customize()
        val bottom = panel.bottom.toFloat()
        val first = at(EDIT).second
        swipe(200 * d to bottom - 40 * d, 200 * d to bottom - 140 * d); pass(900)
        assertTrue(at(EDIT).second < first - 10 * d)
        assertTrue(find(KEYBOARDS.label).let { it.y + it.height } <= panel.height)
        assertEquals(Shortcut.entries, settings.shortcuts)
        swipe(200 * d to bottom - 140 * d, 200 * d to bottom - 10 * d); pass(900)
        assertEquals(first, at(EDIT).second, 1f)
        // Con una píldora cogida en el borde de abajo, la lista sube.
        val from = at(EDIT)
        touch(MotionEvent.ACTION_DOWN, from.first, from.second); pass(300)
        move(from, 300 * d to bottom - 4 * d); pass(1500)
        touch(MotionEvent.ACTION_UP, 300 * d, bottom - 4 * d); pass(900)
        assertEquals(EDIT, settings.shortcuts.last())
    }

    @Test fun `cerrar con una pildora en el dedo no la deja colgada`() {
        customize()
        val from = at(EDIT); val to = at(CLIPBOARD)
        touch(MotionEvent.ACTION_DOWN, from.first, from.second); pass(300)
        move(from, to); pass(300)
        show(Place.KEYS); pass(100)
        touch(MotionEvent.ACTION_UP, to.first, to.second); pass(100)
        open()
        assertEquals(12, settings.shortcuts.toSet().size)
        for (s in settings.shortcuts.drop(4)) assertTrue("$s", shows(s))
        tap(at(settings.shortcuts[5]))
        assertEquals(listOf(settings.shortcuts[5]), ran)
    }

    @Test fun `con TalkBack se mueve desde las acciones`() {
        customize()
        val tile = find(EDIT.label)
        assertTrue(tile.performAccessibilityAction(R.id.panels_before, null)); pass(600)
        assertEquals(listOf(CLIPBOARD, TRANSLATE, UNDO, EDIT, SETTINGS), settings.shortcuts.take(5))
        assertTrue(tile.performAccessibilityAction(R.id.panels_after, null)); pass(600)
        assertEquals(Shortcut.entries, settings.shortcuts)
        assertFalse(find(CLIPBOARD.label).performAccessibilityAction(R.id.panels_before, null))
        assertFalse(find(KEYBOARDS.label).performAccessibilityAction(R.id.panels_after, null))
        // Mantener pulsado sin dedo solo abre el modo.
        tap(at(find(R.string.panels_customize_done))); pass(600)
        find(TRANSLATE.label)
        find(THEME.label).performLongClick(); pass(600)
        assertTrue(panel.customizing)
        assertEquals(Shortcut.entries, settings.shortcuts)
        tap(at(find(R.string.panels_customize_done))); pass(600)
        assertFalse(panel.customizing)
    }

    @Test fun `lo que esta puesto se marca`() {
        active = setOf(FLOATING, INCOGNITO)
        open()
        assertTrue(find(FLOATING.label).isSelected && find(INCOGNITO.label).isSelected)
        assertFalse(find(ONE_HANDED.label).isSelected)
        active = emptySet()
        show(Place.KEYS); open()
        assertFalse(find(FLOATING.label).isSelected)
    }

    @Test fun reordenar() {
        val all = Shortcut.entries
        for (from in all.indices) for (to in all.indices) {
            val moved = ShortcutsPanel.rearranged(all, from, to)
            assertEquals(all[from], moved[to])
            assertEquals(all.toSet(), moved.toSet())
            assertEquals(all.size, moved.size)
            val crosses = (from < 4) != (to < 4)
            if (crosses) assertEquals(2, all.indices.count { all[it] != moved[it] })
            else assertEquals("la otra parte no se toca", if (from < 4) all.drop(4) else all.take(4), if (from < 4) moved.drop(4) else moved.take(4))
        }
    }
}
