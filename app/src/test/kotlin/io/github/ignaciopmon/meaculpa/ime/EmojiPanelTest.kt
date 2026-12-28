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
import android.widget.FrameLayout
import android.widget.TextView
import io.github.ignaciopmon.meaculpa.core.FakeField
import io.github.ignaciopmon.meaculpa.core.FieldTraits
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

/** El panel de emojis y su buscador dentro del teclado entero, con toques de verdad. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-w411dp-h891dp-port-420dpi")
class EmojiPanelTest : KeyboardController.Host, Desk {
    private lateinit var activity: Activity
    private lateinit var brain: Brain
    private lateinit var deck: KeyboardDeck
    private lateinit var controller: KeyboardController
    private lateinit var panel: EmojiPanel
    private var bar: EmojiSearchBar? = null
    private val field = FakeField()
    private val d get() = activity.resources.displayMetrics.density

    // --- Un servicio de mentira
    override val settings get() = brain.settings
    override lateinit var palette: Palette
    override val editor = EditorInfo()
    override var remembers = true
    private var erased = 0
    private var letters = 0
    override fun show(place: Place) { letters++; deck.panel = null }
    override fun run(shortcut: Shortcut) = Unit
    override fun edit(action: Edit) = Unit
    override fun insert(text: String) = controller.insert(text)
    override fun backspace(repeating: Boolean) { erased++; controller.onBackspace(repeating) }
    override fun say(text: String) = deck.strip.say(text)
    override fun launch(intent: Intent) = Unit
    override fun openEmoji() = Unit
    override fun switchKeyboard() = Unit
    override fun moveCursor(by: Int) = Unit

    @Before fun prepare() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        brain = Brain.get(activity)
        val deadline = System.currentTimeMillis() + 20_000
        while (brain.sources.isEmpty() && System.currentTimeMillis() < deadline) { Thread.sleep(20); shadowOf(Looper.getMainLooper()).idle() }
        brain.clearPersonal()
        build(Theme.LIGHT)
    }

    private fun build(theme: Theme, wallpaper: Boolean = false) {
        palette = Palettes.of(activity, theme, wallpaper)
        deck = KeyboardDeck(activity, palette)
        deck.strip.shortcuts = settings.shortcuts.take(Settings.STRIP_SIZE)
        controller = KeyboardController(activity, brain, field, this)
        controller.view = deck.keys
        controller.strip = deck.strip
        activity.setContentView(deck, ViewGroup.LayoutParams(-1, -2))
        controller.start(FieldTraits(), field.cursor, false, Page.LETTERS, EnterAction.NEW_LINE)
        panel = EmojiPanel(activity, this) { search() }
        val deadline = System.currentTimeMillis() + 10_000
        while (!panel.view.isReady && System.currentTimeMillis() < deadline) { Thread.sleep(20); pass(1) }
        open()
    }

    private fun open() { deck.panel = null; deck.panel = panel; pass(50) }

    private fun search(): EmojiSearchBar {
        deck.panel = null
        val bar = EmojiSearchBar(activity, this, object : EmojiSearchBar.Listener {
            override fun onFound(emoji: String) = field.commit(emoji)
            override fun onClearSearch() = controller.redirect(bar!!.field)
            override fun onCloseSearch() { deck.bar = null; controller.redirect(null); deck.panel = panel }
        })
        this.bar = bar
        deck.bar = bar
        controller.redirect(bar.field)
        deck.keys.enterAction = EnterAction.SEARCH
        pass(50)
        return bar
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** Deja pasar el tiempo dibujando, que es cuando avanzan los desplazamientos. */
    private fun settle() {
        val canvas = Canvas(Bitmap.createBitmap(deck.width, deck.height, Bitmap.Config.ARGB_8888))
        repeat(30) { pass(16); deck.draw(canvas) }
    }

    private fun touch(action: Int, vararg points: Pair<Float, Float>) {
        val now = SystemClock.uptimeMillis()
        val properties = points.indices.map { i -> MotionEvent.PointerProperties().also { it.id = i } }.toTypedArray()
        val coords = points.map { p -> MotionEvent.PointerCoords().also { it.x = p.first; it.y = p.second } }.toTypedArray()
        val e = MotionEvent.obtain(now, now, action, points.size, properties, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
        panel.view.dispatchTouchEvent(e); e.recycle()
    }

    private fun secondDown(a: Pair<Float, Float>, b: Pair<Float, Float>) = touch(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), a, b)
    private fun secondUp(a: Pair<Float, Float>, b: Pair<Float, Float>) = touch(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), a, b)

    private fun tap(p: Pair<Float, Float>, hold: Long = 40) { touch(MotionEvent.ACTION_DOWN, p); pass(hold); touch(MotionEvent.ACTION_UP, p); pass(60) }

    /** Centro de una casilla de la lista, contando desde el primer título. */
    private fun cell(column: Int, row: Int) = (5 + 44.5f * (column + 0.5f)) * d to (48 + 25.6f + 44.8f * (row + 0.5f)) * d

    private fun all(view: View = panel.view): List<View> = listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList()
    private fun named(label: String, inside: View = panel.view) = all(inside).first { it.contentDescription == label || (it as? TextView)?.text == label }

    /** Centro de un botón dentro del panel. */
    private fun at(label: String): Pair<Float, Float> {
        val view = named(label)
        val r = android.graphics.Rect(0, 0, view.width, view.height)
        panel.view.offsetDescendantRectToMyCoords(view, r)
        return r.exactCenterX() to r.exactCenterY()
    }

    private fun type(text: String) {
        for (c in text) {
            val key = deck.keys.painter.keys.first { it.key.id == when (c) { ' ' -> "space"; '<' -> "backspace"; '\n' -> "enter"; else -> c.toString() } }
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val now = SystemClock.uptimeMillis()
                deck.keys.dispatchTouchEvent(MotionEvent.obtain(now, now, action, key.cx, key.cy, 0)); pass(30)
            }
        }
    }

    private fun picture(name: String) {
        settle()
        val bitmap = Bitmap.createBitmap(deck.width, deck.height, Bitmap.Config.ARGB_8888)
        deck.draw(Canvas(bitmap))
        File("build/pictures").mkdirs()
        File("build/pictures/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // --- Escribir ---------------------------------------------------------------------------------

    @Test fun `deprisa, con dos dedos y manteniendo`() {
        val a = cell(1, 0); val b = cell(4, 0)
        repeat(4) { tap(a, 50) }
        assertEquals("😃😃😃😃", field.text)
        // Sin variantes, mantenerlo pulsado sigue siendo escribirlo.
        tap(a, 900)
        assertEquals("😃".repeat(5), field.text)
        touch(MotionEvent.ACTION_DOWN, a); pass(40)
        secondDown(a, b); pass(40)
        assertEquals("el segundo dedo da por elegido el primero", "😃".repeat(6), field.text)
        touch(MotionEvent.ACTION_POINTER_UP, a, b); pass(20)
        secondUp(a, b); pass(20)
        touch(MotionEvent.ACTION_UP, a); pass(60)
        assertEquals("😃".repeat(6) + "😆", field.text)
        assertEquals(listOf("😆", "😃"), EmojiHabits(settings.prefs).recents)
    }

    @Test fun `abc actua al bajar el dedo y no se come el emoji pendiente`() {
        val abc = at("Letras")
        touch(MotionEvent.ACTION_DOWN, abc)
        assertEquals(1, letters)
        touch(MotionEvent.ACTION_UP, abc); pass(60)
        assertEquals(1, letters)
        assertEquals("", field.text)
        open()
        val a = cell(0, 0)
        touch(MotionEvent.ACTION_DOWN, a); pass(30)
        secondDown(a, abc)
        assertEquals(2, letters)
        assertEquals("😀", field.text)
    }

    @Test fun `borrar se repite y se detiene al levantar el dedo`() {
        field.text = "a".repeat(80); field.cursor = 80
        controller.cursorMoved(80, false)
        val delete = at("Borrar")
        tap(delete)
        assertEquals(1, erased)
        touch(MotionEvent.ACTION_DOWN, delete); pass(1000); touch(MotionEvent.ACTION_UP, delete)
        val before = erased
        assertTrue("$before", before > 6)
        pass(500)
        assertEquals(before, erased)
        assertEquals(80 - before, field.text.length)
        // Si el panel se cierra con el dedo puesto, tampoco sigue borrando solo.
        touch(MotionEvent.ACTION_DOWN, delete); pass(500)
        deck.panel = null
        val closed = erased
        pass(500)
        assertEquals(closed, erased)
    }

    @Test fun `frenar la lista no escribe nada`() {
        val x = 200f
        touch(MotionEvent.ACTION_DOWN, x to 600f)
        for (i in 1..6) { pass(10); touch(MotionEvent.ACTION_MOVE, x to 600f - 60f * i) }
        touch(MotionEvent.ACTION_UP, x to 240f)
        pass(48)
        tap(x to 400f)
        pass(100)
        assertEquals("", field.text)
        tap(x to 400f)
        assertTrue(field.text.isNotEmpty())
    }

    // --- Lo que se recuerda --------------------------------------------------------------------------

    @Test fun `recientes, sin mover la lista bajo el dedo y sin apuntar nada en privado`() {
        tap(cell(2, 0)); tap(cell(3, 0))
        assertEquals("los recientes no aparecen hasta volver a abrir", "😄😁", field.text)
        tap(cell(2, 0))
        assertEquals("😄😁😄", field.text)
        open()
        tap(cell(0, 0)); tap(cell(1, 0))
        assertEquals("😄😁😄😄😁", field.text)
        assertTrue(settings.prefs.getString(Settings.EMOJI, "")!!.isNotEmpty())
        brain.clearPersonal()
        assertEquals("", settings.prefs.getString(Settings.EMOJI, ""))
        remembers = false
        open()
        tap(cell(5, 0))
        assertEquals("😄😁😄😄😁😅", field.text)
        assertEquals("", settings.prefs.getString(Settings.EMOJI, ""))
    }

    /** Lleva la lista a [category] y devuelve su primera casilla. */
    private fun go(category: String): Pair<Float, Float> { tap(at(category)); settle(); return cell(0, 0) }

    @Test fun `mantener pulsada una persona ofrece tonos y recuerda el elegido`() {
        val bow = go("Personas")
        assertTrue(named("Personas").isSelected)
        tap(bow)
        assertEquals("🙇", field.text)
        tap(bow, 700)
        assertEquals("mantener no escribe: abre las variantes", "🙇", field.text)
        picture("emojis-tonos")
        // El globo tiene tres filas (persona, mujer, hombre); la tercera casilla es el segundo tono.
        tap(findOption(bow, 2, 1))
        assertEquals("🙇🙇🏼‍♀️", field.text)
        tap(bow)
        assertEquals("ahora sale siempre el elegido", "🙇🙇🏼‍♀️🙇🏼‍♀️", field.text)
        open(); go("Personas")
        tap(bow)
        assertEquals("🙇🙇🏼‍♀️🙇🏼‍♀️🙇🏼‍♀️", field.text)
        assertEquals(mapOf("🙇" to "🙇🏼‍♀️"), EmojiHabits(settings.prefs).chosen)
        // Volver al amarillo lo olvida.
        tap(bow, 700); tap(findOption(bow, 0, 0))
        assertEquals(emptyMap<String, String>(), EmojiHabits(settings.prefs).chosen)
    }

    /** Casilla del globo de tres filas abierto sobre [anchor], que toca el borde izquierdo. */
    private fun findOption(anchor: Pair<Float, Float>, column: Int, row: Int): Pair<Float, Float> {
        val pad = 6 * d; val cell = 44 * d
        val top = maxOf(pad, anchor.second - 22.4f * d - (3 * cell + 2 * pad) - 2 * d)
        return 2 * pad + cell * (column + 0.5f) to top + pad + cell * (row + 0.5f)
    }

    @Test fun `los tonos se eligen tambien deslizando y se cierran tocando fuera`() {
        val bow = go("Personas")
        touch(MotionEvent.ACTION_DOWN, bow); pass(700)
        val to = findOption(bow, 4, 0)
        touch(MotionEvent.ACTION_MOVE, bow.first + 20 * d to bow.second - 20 * d)
        touch(MotionEvent.ACTION_MOVE, to); pass(20)
        touch(MotionEvent.ACTION_UP, to); pass(60)
        assertEquals("🙇🏾", field.text)
        // Un temblor del dedo no elige nada; tocar fuera cierra sin escribir.
        touch(MotionEvent.ACTION_DOWN, bow); pass(700)
        touch(MotionEvent.ACTION_MOVE, bow.first + 3 * d to bow.second); pass(20)
        touch(MotionEvent.ACTION_UP, bow.first + 3 * d to bow.second); pass(60)
        assertEquals("🙇🏾", field.text)
        tap(380 * d to 200 * d)
        assertEquals("🙇🏾", field.text)
        tap(bow)
        assertEquals("🙇🏾🙇🏾", field.text)
    }

    /** Con el tamaño de pantalla cambiado en los ajustes de Android, la densidad deja de ser redonda. */
    @Test @Config(qualifiers = "es-w411dp-h891dp-port-374dpi") fun `los tonos caben tambien en un teclado estrecho`() {
        for (width in (240 * d).toInt()..(285 * d).toInt() step 3) {
            activity.setContentView(FrameLayout(activity).apply { (deck.parent as ViewGroup).removeView(deck); addView(deck, FrameLayout.LayoutParams(width, -2)) })
            open()
            named("Personas").performClick(); settle()
            tap(cell(0, 0), 700)
            assertEquals("a $width", "", field.text)
        }
    }

    @Test fun `en privado el tono elegido se escribe pero no se guarda`() {
        remembers = false
        open()
        val bow = go("Personas")
        tap(bow, 700); tap(findOption(bow, 5, 0))
        assertEquals("🙇🏿", field.text)
        assertTrue(EmojiHabits(settings.prefs).chosen.isEmpty())
        assertTrue(EmojiHabits(settings.prefs).recents.isEmpty())
    }

    // --- Categorías y emoticonos -----------------------------------------------------------------------

    @Test fun `las categorias llevan a su sitio y se resaltan al desplazarse`() {
        assertTrue(named("Caras y emociones").isSelected)
        tap(go("Animales y naturaleza"))
        assertEquals("💐", field.text)
        assertTrue(named("Animales y naturaleza").isSelected)
        assertFalse(named("Caras y emociones").isSelected)
        named("Banderas").performClick(); settle()
        assertTrue(named("Banderas").isSelected)
        tap(cell(0, 0))
        assertEquals("💐🏁", field.text)
        // De vuelta arriba arrastrando.
        named("Personas").performClick(); settle()
        touch(MotionEvent.ACTION_DOWN, 200f to 300f)
        for (i in 1..8) { pass(60); touch(MotionEvent.ACTION_MOVE, 200f to 300f + 40f * i) }
        pass(200); touch(MotionEvent.ACTION_UP, 200f to 620f); pass(300)
        assertTrue(named("Caras y emociones").isSelected)
    }

    @Test fun `emoticonos con sus propios recientes`() {
        tap(at("Emoticonos")); pass(50)
        picture("emoticonos-claro")
        val first = 411f / 8 * d to (48 + 30.2f) * d
        tap(first)
        assertEquals(":-)", field.text)
        assertEquals(listOf(":-)"), EmojiHabits(settings.prefs).recentKaomojis)
        assertTrue(EmojiHabits(settings.prefs).recents.isEmpty())
        named("Dudas").performClick(); settle()
        tap(first)
        assertEquals(":-)¯\\_(ツ)_/¯", field.text)
        assertEquals(listOf("¯\\_(ツ)_/¯", ":-)"), EmojiHabits(settings.prefs).recentKaomojis)
        brain.clearPersonal()
        assertTrue(EmojiHabits(settings.prefs).recentKaomojis.isEmpty())
        // Al volver a abrir se empieza otra vez por los emojis.
        open()
        assertEquals(View.VISIBLE, named("Buscar emojis").visibility)
    }

    // --- Buscar --------------------------------------------------------------------------------------------

    @Test fun `buscar escribiendo con las teclas`() {
        type("hola ")
        tap(at("Buscar emojis"))
        val bar = bar!!
        assertEquals("sin escribir nada, los más usados", "😂", bar.results.first())
        type("cora")
        assertEquals("cora", bar.field.text)
        assertEquals("❤️", bar.results.first())
        assertEquals("hola ", field.text.lowercase())
        picture("buscar-claro")
        named("❤️", bar).performClick()
        assertEquals("hola ❤️", field.text.lowercase())
        assertEquals("se puede seguir eligiendo", "cora", bar.field.text)
        assertEquals("❤️", EmojiHabits(settings.prefs).recents.first())
        type("<<<<perro")
        assertEquals("🐕", bar.results.first())
        type("\n")
        assertEquals("hola ❤️🐕", field.text.lowercase())
        // Vaciar el campo empieza palabra: no vuelve lo que había.
        named("Borrar búsqueda", bar).performClick()
        assertEquals("", bar.field.text)
        type("sol")
        assertEquals("sol", bar.field.text)
        type("xkcdq")
        assertTrue(bar.results.toString(), bar.results.isEmpty())
        picture("buscar-nada")
        named("Volver a los emojis", bar).performClick()
        assertTrue(deck.panel === panel)
        deck.panel = null
        type("ya")
        assertTrue(field.text, field.text.endsWith("🐕ya") || field.text.endsWith("🐕Ya"))
    }

    @Test fun `buscar en privado no apunta nada`() {
        remembers = false
        val bar = search()
        type("sol")
        named(bar.results.first(), bar).performClick()
        assertTrue(field.text.isNotEmpty())
        assertTrue(EmojiHabits(settings.prefs).recents.isEmpty())
    }

    // --- Aspecto ---------------------------------------------------------------------------------------------

    @Test fun capturas() {
        for ((name, theme, wallpaper) in listOf(Triple("claro", Theme.LIGHT, false), Triple("oscuro", Theme.DARK, false), Triple("claro-fondo", Theme.LIGHT, true), Triple("oscuro-fondo", Theme.DARK, true), Triple("negro", Theme.BLACK, false))) {
            field.text = ""; field.cursor = 0
            brain.clearPersonal()
            build(theme, wallpaper)
            listOf(0 to 0, 6 to 0, 8 to 0).forEach { (c, r) -> tap(cell(c, r)) }
            open()
            picture("emojis-$name")
            tap(at("Emoticonos"))
            picture("emoticonos-$name")
            val bar = search()
            type("gato")
            assertEquals("🐈", bar.results.first())
            picture("buscar-$name")
            deck.bar = null; controller.redirect(null)
        }
    }

    @Test @Config(qualifiers = "es-w360dp-h640dp-port-320dpi")
    fun `en un movil pequeno caben ocho por fila`() {
        picture("emojis-360")
        val step = (360 - 10) / 8f
        tap((5 + step * 7.5f) * d to (48 + 25.6f + 22.4f) * d)
        assertEquals("🤣", field.text)
    }

    @Test @Config(qualifiers = "es-w462dp-h1000dp-port-374dpi")
    fun `los tonos caben en un teclado estrecho`() {
        // Con esta densidad las medidas en píxeles no son exactas.
        for (share in 50..62) {
            deck.pose = Pose(share = share / 100f, anchor = 0f)
            open(); settle()
            tap(go("Personas"), 700)
        }
        picture("emojis-tonos-estrecho")
    }

    @Test @Config(qualifiers = "es-w891dp-h411dp-land-420dpi")
    fun `en horizontal`() {
        picture("emojis-horizontal")
        tap(cell(0, 0))
        assertEquals("😀", field.text)
        val bow = go("Personas")
        tap(bow, 700)
        picture("emojis-horizontal-tonos")
    }
}
