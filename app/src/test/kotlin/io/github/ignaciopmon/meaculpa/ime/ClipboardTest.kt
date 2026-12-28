package io.github.ignaciopmon.meaculpa.ime

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.os.UserManager
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import io.github.ignaciopmon.meaculpa.core.FakeField
import io.github.ignaciopmon.meaculpa.core.FieldTraits
import io.github.ignaciopmon.meaculpa.core.Page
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
import java.io.File
import java.time.Duration

/** El historial del portapapeles, su panel y la ficha de la tira. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-w411dp-h891dp-port-420dpi")
class ClipboardTest : KeyboardController.Host {
    /** El servicio de mentira: escribe en [field] como el de verdad. */
    private inner class Table(override val settings: Settings) : Desk {
        override var palette = Palettes.of(activity, Theme.LIGHT, false)
        override var editor: EditorInfo? = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }
        override val remembers get() = !settings.incognito && editor?.let { !EditorTarget.isPassword(it) } == true
        var place = Place.KEYS
        val orders = ArrayList<Edit>()
        override fun show(place: Place) { this.place = place; deck.panel = if (place == Place.CLIPBOARD) panel else null }
        override fun run(shortcut: Shortcut) = Unit
        override fun edit(action: Edit) { orders += action }
        override fun insert(text: String) = controller.insert(text)
        override fun backspace(repeating: Boolean) = Unit
        override fun say(text: String) = Unit
        override fun launch(intent: Intent) = Unit
    }

    private lateinit var activity: Activity
    private lateinit var system: ClipboardManager
    private lateinit var desk: Table
    private lateinit var clips: ClipStore
    private lateinit var chip: ClipChip
    private lateinit var deck: KeyboardDeck
    private lateinit var panel: ClipboardPanel
    private lateinit var controller: KeyboardController
    private val field = FakeField()
    // El portapapeles de Robolectric pone la hora con este reloj.
    private var delay = 0L
    private val clock = { SystemClock.uptimeMillis() - delay }

    override fun openEmoji() = Unit
    override fun switchKeyboard() = Unit
    override fun moveCursor(by: Int) = Unit

    @Before fun prepare() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        system = activity.getSystemService(ClipboardManager::class.java)
        val settings = Brain.get(activity).settings
        settings.prefs.edit().clear().commit()
        desk = Table(settings)
        File(activity.filesDir, "clips.json").delete()
        clips = open()
        build(Theme.LIGHT)
        pass(1000)
    }

    /** Como si el servicio arrancara de nuevo. */
    private fun open() = ClipStore(activity, desk, clock).also { it.start(); settle() }

    private fun build(theme: Theme) {
        desk.palette = Palettes.of(activity, theme, false)
        deck = KeyboardDeck(activity, desk.palette)
        deck.strip.shortcuts = desk.settings.shortcuts.take(Settings.STRIP_SIZE)
        controller = KeyboardController(activity, Brain.get(activity), field, this)
        controller.view = deck.keys
        controller.strip = deck.strip
        activity.setContentView(deck, ViewGroup.LayoutParams(-1, -2))
        controller.start(FieldTraits(), field.cursor, false, Page.LETTERS, EnterAction.NEW_LINE)
        panel = ClipboardPanel(activity, desk, clips)
        chip = ClipChip(clips, desk, clock) { deck.strip }
        clips.observe(chip::offer)
        pass(50)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    /** Espera a que se haya guardado o leído todo. */
    private fun settle() { ClipStore.worker.submit {}.get(); pass(0) }

    private fun copy(text: String, sensitive: Boolean = false) {
        pass(10)
        val data = ClipData.newPlainText("", text)
        if (sensitive) data.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        system.setPrimaryClip(data)
    }

    private fun texts(list: List<Clip> = clips.clips) = list.map { it.text }
    private fun saved() = File(activity.filesDir, "clips.json").takeIf { it.exists() }?.readText().orEmpty()

    private fun picture(name: String, of: View = deck) {
        val bitmap = Bitmap.createBitmap(of.width, of.height, Bitmap.Config.ARGB_8888)
        of.draw(Canvas(bitmap))
        File("build/pictures").mkdirs()
        File("build/pictures/clip-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // --- Historial ----------------------------------------------------------------------------------

    @Test fun `lo ultimo copiado va primero y no se repite`() {
        copy("uno"); copy("dos"); copy("tres"); copy("uno")
        assertEquals(listOf("uno", "tres", "dos"), texts())
        clips.look()
        assertEquals(3, clips.clips.size)
    }

    @Test fun `lo no fijado caduca a la hora`() {
        copy("fijo"); clips.pin(setOf("fijo"), true)
        copy("viejo")
        pass(30 * 60_000)
        copy("nuevo")
        pass(30 * 60_000 - 100)
        assertEquals(listOf("nuevo", "viejo", "fijo"), texts())
        pass(200)
        assertEquals(listOf("nuevo", "fijo"), texts())
        settle()
        assertFalse("tampoco queda en el archivo", "viejo" in saved())
        pass(ClipStore.LIFE)
        assertEquals(listOf("fijo"), texts())
    }

    @Test fun `caduca tambien con el servicio parado`() {
        copy("viejo"); settle(); clips.stop()
        assertTrue("viejo" in saved())
        pass(ClipStore.LIFE + 1)
        clips = open(); settle()
        assertEquals(emptyList<String>(), texts())
        assertFalse("viejo" in saved())
    }

    @Test fun `copiar otra vez alarga la hora`() {
        copy("dato")
        pass(50 * 60_000)
        copy("dato")
        pass(50 * 60_000)
        assertEquals(listOf("dato"), texts())
    }

    @Test fun `si se atrasa el reloj no dura para siempre`() {
        pass(3 * ClipStore.LIFE)
        copy("dato")
        delay = 2 * ClipStore.LIFE
        clips.look()
        pass(ClipStore.LIFE + 1)
        clips.look()
        assertEquals(emptyList<String>(), texts())
    }

    @Test fun `al desfijar vuelve a tener una hora`() {
        copy("dato"); clips.pin(setOf("dato"), true)
        pass(5 * ClipStore.LIFE)
        clips.pin(setOf("dato"), false)
        assertEquals(listOf("dato"), texts(clips.recent))
        pass(ClipStore.LIFE - 100)
        assertEquals(listOf("dato"), texts(clips.recent))
        pass(200)
        assertTrue(clips.clips.isEmpty())
    }

    @Test fun `copiar algo fijado no lo suelta`() {
        copy("fijo"); clips.pin(setOf("fijo"), true); copy("otro"); copy("fijo")
        assertEquals(listOf("fijo"), texts(clips.pinned))
        assertEquals(listOf("otro"), texts(clips.recent))
    }

    @Test fun `caben cincuenta de cada`() {
        for (i in 1..50) copy("fijo $i")
        assertTrue(clips.pin(texts().toSet(), true))
        for (i in 1..60) copy("suelto $i")
        assertEquals(50, clips.recent.size)
        assertEquals("suelto 60", clips.recent.first().text)
        assertEquals("suelto 11", clips.recent.last().text)
        assertFalse("no cabe otro fijado", clips.pin(setOf("suelto 60"), true))
        assertEquals(50, clips.pinned.size)
        assertEquals(50, clips.recent.size)
    }

    @Test fun `lo sensible no se guarda ni se lee`() {
        copy("hunter2", sensitive = true)
        settle()
        assertTrue(clips.clips.isEmpty())
        assertNull(clips.copied!!.text)
        assertFalse("hunter2" in saved())
        pass(10)
        clips.look()
        assertTrue(clips.clips.isEmpty())
    }

    @Test fun `ni en incognito ni en contrasenas ni apagado, tampoco despues`() {
        desk.settings.incognito = true
        copy("secreto uno")
        desk.settings.incognito = false
        clips.look()
        assertTrue(clips.clips.isEmpty())

        val text = desk.editor
        desk.editor = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        copy("secreto dos")
        desk.editor = text
        clips.look()
        assertTrue(clips.clips.isEmpty())

        desk.settings.clipboard = false
        copy("secreto tres")
        desk.settings.clipboard = true
        clips.look()
        assertTrue(clips.clips.isEmpty())
        settle()
        assertFalse(saved(), "secreto" in saved())
        // Ni al volver a arrancar.
        clips.stop(); clips = open()
        assertTrue(clips.clips.isEmpty())
        copy("normal")
        assertEquals(listOf("normal"), texts())
    }

    @Test fun `sin campo espera a que lo haya`() {
        val editor = desk.editor
        desk.editor = null
        copy("dato")
        assertTrue(clips.clips.isEmpty())
        desk.editor = editor
        clips.look()
        assertEquals(listOf("dato"), texts())
    }

    @Test fun `con el movil sin desbloquear no se lee ni se guarda nada`() {
        clips.stop()
        val users = shadowOf(activity.getSystemService(UserManager::class.java))
        users.setUserUnlocked(false)
        clips = open()
        copy("dato"); settle()
        assertTrue(clips.clips.isEmpty())
        assertEquals("", saved())
        users.setUserUnlocked(true)
        clips.look(); settle()
        assertEquals(listOf("dato"), texts())
    }

    @Test fun `ni lo larguisimo ni lo vacio ni las imagenes`() {
        copy("a".repeat(ClipStore.MAX_LENGTH)); copy("b".repeat(ClipStore.MAX_LENGTH + 1)); copy(" \n ")
        pass(10)
        system.setPrimaryClip(ClipData("", arrayOf("image/png"), ClipData.Item(Uri.parse("content://fotos/1"))))
        assertEquals(listOf(ClipStore.MAX_LENGTH), clips.clips.map { it.text.length })
        assertNull(clips.copied)
    }

    @Test fun `los enlaces copiados como direccion si`() {
        pass(10)
        system.setPrimaryClip(ClipData.newRawUri("", Uri.parse("https://example.org/a?b=1")))
        assertEquals(listOf("https://example.org/a?b=1"), texts())
    }

    @Test fun `se guarda entre arranques y lo borrado no vuelve`() {
        val odd = "con \"comillas\",\nsaltos y 👩‍👩‍👧"
        copy("fijo"); clips.pin(setOf("fijo"), true); copy(odd); copy("borrado")
        clips.delete(setOf("borrado"))
        settle(); clips.stop()
        clips = open()
        assertEquals(listOf(odd, "fijo"), texts())
        assertTrue(clips.clips[1].pinned)
        // «borrado» sigue en el portapapeles de Android, pero ya se había visto.
        clips.look(); settle()
        assertEquals(listOf(odd, "fijo"), texts())
    }

    @Test fun `un archivo estropeado no lo deja sin funcionar`() {
        clips.stop()
        File(activity.filesDir, "clips.json").writeText("{\"clips\":[{\"text\":\"a")
        clips = open()
        assertTrue(clips.clips.isEmpty())
        copy("dato"); settle(); clips.stop()
        clips = open()
        assertEquals(listOf("dato"), texts())
    }

    // --- Panel --------------------------------------------------------------------------------------

    private fun views(of: View = panel): List<View> =
        listOf(of) + ((of as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())

    private fun named(name: String) = views().last { (it as? TextView)?.text?.toString() == name || it.contentDescription == name }
    private fun shows(name: String) = views().any { it.isShown && ((it as? TextView)?.text?.toString() == name || it.contentDescription == name) }

    private fun touch(view: View, hold: Long = 40, dy: Float = 0f) {
        val at = IntArray(2); view.getLocationInWindow(at)
        val base = IntArray(2); deck.getLocationInWindow(base)
        val x = at[0] - base[0] + view.width / 2f
        val y = at[1] - base[1] + min(view.height, 60) / 2f
        val start = SystemClock.uptimeMillis()
        fun send(action: Int, y: Float) = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, y, 0).let { deck.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, y); pass(hold)
        if (dy != 0f) for (i in 1..8) { send(MotionEvent.ACTION_MOVE, y + dy * i / 8); pass(12) }
        send(MotionEvent.ACTION_UP, y + dy); pass(200)
    }

    private fun min(a: Int, b: Int) = kotlin.math.min(a, b)
    private fun openPanel() { desk.show(Place.CLIPBOARD); pass(300) }

    @Test fun `tocar pega y se queda en el panel`() {
        copy("hola "); copy("mundo")
        openPanel()
        touch(named("hola ".trim())); touch(named("mundo"))
        assertEquals("hola mundo", field.text)
        assertEquals(Place.CLIPBOARD, desk.place)
        touch(named("Volver a las teclas"))
        assertEquals(Place.KEYS, desk.place)
    }

    @Test fun `mantener pulsado fija, suelta, pega y elimina`() {
        copy("dato"); copy("otro")
        openPanel()
        touch(named("dato"), 700)
        assertEquals("", field.text)
        touch(named("Fijar"))
        assertEquals(listOf("dato"), texts(clips.pinned))
        assertTrue(shows("Fijado"))
        assertFalse("el menú se cierra", shows("Eliminar"))
        touch(named("dato"), 700)
        assertTrue(shows("Desfijar"))
        touch(named("Pegar"))
        assertEquals("dato", field.text)
        touch(named("dato"), 700); touch(named("Desfijar"))
        assertTrue(clips.pinned.isEmpty())
        assertFalse(shows("Fijado"))
        touch(named("dato"), 700); touch(named("Eliminar"))
        assertEquals(listOf("otro"), texts())
        assertFalse(shows("dato"))
    }

    @Test fun `tocar fuera cierra el menu sin pegar`() {
        copy("dato"); openPanel()
        touch(named("dato"), 700)
        val at = panel.width / 2f to panel.height - 10f
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val now = SystemClock.uptimeMillis()
            panel.dispatchTouchEvent(MotionEvent.obtain(now, now, action, at.first, at.second, 0)); pass(30)
        }
        assertFalse(shows("Eliminar"))
        assertEquals("", field.text)
        assertEquals(listOf("dato"), texts())
    }

    @Test fun `con el lapiz se eligen varios`() {
        for (t in listOf("uno", "dos", "tres", "cuatro")) copy(t)
        openPanel()
        touch(named("Elegir varios"))
        assertFalse(named("Eliminar").isEnabled)
        touch(named("uno")); touch(named("dos")); touch(named("cuatro")); touch(named("cuatro"))
        assertEquals("elegir no pega", "", field.text)
        assertTrue(shows("2 elegidos"))
        touch(named("Fijar"))
        assertEquals(setOf("uno", "dos"), texts(clips.pinned).toSet())
        assertTrue("se vuelve a la lista", shows("Portapapeles"))
        touch(named("Elegir varios")); touch(named("uno")); touch(named("tres"))
        touch(named("Eliminar"))
        assertEquals(listOf("cuatro", "dos"), texts().sorted())
        touch(named("Elegir varios")); touch(named("Elegir todos")); touch(named("Eliminar"))
        assertTrue(clips.clips.isEmpty())
        assertTrue(shows("Consejos"))
        assertFalse(named("Elegir varios").isEnabled)
    }

    @Test fun `apagado explica como encenderlo`() {
        copy("dato"); openPanel()
        touch(named("Apagar portapapeles"))
        assertFalse(desk.settings.clipboard)
        assertFalse(shows("dato"))
        touch(views().first { it is TextView && it.text.toString() == "Activar portapapeles" })
        assertTrue(desk.settings.clipboard)
        assertTrue(shows("dato"))
    }

    @Test fun `lo copiado o caducado con el panel abierto se ve al momento`() {
        copy("viejo"); openPanel()
        pass(1000)
        copy("nuevo"); pass(50)
        assertTrue(shows("nuevo"))
        pass(ClipStore.LIFE - 1000)
        assertFalse(shows("viejo"))
        pass(1000)
        assertTrue(shows("Consejos"))
    }

    @Test fun `deslizar mueve la lista y no pega`() {
        for (i in 1..40) copy("recorte número $i con texto de sobra para ocupar dos o tres líneas de la tarjeta")
        openPanel()
        val scroll = views().first { it is android.widget.ScrollView }
        val card = views().filter { it.tag is Clip }[2]
        touch(card, dy = -250f)
        val left = scroll.scrollY
        assertTrue("$left", left > 150)
        assertEquals("", field.text)
        // Con inercia sigue un poco más y se para.
        pass(3000)
        val end = scroll.scrollY
        assertTrue("$end", end >= left)
        openPanel()
    }

    @Test fun `pasar de cincuenta fijados avisa`() {
        for (i in 1..50) copy("fijo $i")
        clips.pin(texts().toSet(), true)
        copy("uno más")
        openPanel()
        touch(named("uno más"), 700); touch(named("Fijar"))
        assertTrue(shows("Máximo: 50 fijados"))
        pass(3000)
        assertTrue(shows("Portapapeles"))
        assertEquals(listOf("uno más"), texts(clips.recent))
    }

    // --- Ficha --------------------------------------------------------------------------------------

    private fun chips() = deck.strip.chips.map { it.text }
    /** Lo que hace el servicio cada vez que se enseña el teclado. */
    private fun appear() { clips.look(); chip.offer() }

    @Test fun `la ficha ofrece lo recien copiado y lo pega`() {
        copy("https://example.org/una/dirección/muy/larga"); pass(20)
        assertEquals(listOf("https://example.org/una/…"), chips())
        picture("ficha")
        val strip = deck.strip
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val now = SystemClock.uptimeMillis()
            strip.dispatchTouchEvent(MotionEvent.obtain(now, now, action, strip.width / 2f, strip.height / 2f, 0)); pass(30)
        }
        assertEquals("https://example.org/una/dirección/muy/larga", field.text)
        assertTrue(chips().isEmpty())
        appear()
        assertTrue("ya se ha usado", chips().isEmpty())
    }

    @Test fun `la ficha se va al minuto`() {
        copy("dato"); pass(20)
        pass(50_000)
        appear()
        assertEquals(listOf("dato"), chips())
        pass(10_000)
        assertTrue(chips().isEmpty())
        appear()
        assertTrue(chips().isEmpty())
    }

    @Test fun `la ficha se va al escribir y no vuelve`() {
        copy("dato"); pass(20)
        val a = deck.keys.painter.keys.first { it.key.id == "a" }
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val now = SystemClock.uptimeMillis()
            deck.keys.dispatchTouchEvent(MotionEvent.obtain(now, now, action, a.cx, a.cy, 0)); pass(30)
        }
        assertEquals("a", field.text)
        assertTrue(chips().isEmpty())
        appear()
        assertTrue(chips().isEmpty())
        copy("dato"); pass(20)
        assertEquals("pero otra copia sí", listOf("dato"), chips())
    }

    @Test fun `la ficha de lo sensible no lo ensena pero lo pega`() {
        copy("hunter2", sensitive = true); pass(20)
        assertEquals(listOf("••••••"), chips())
        deck.strip.chips[0].run()
        assertEquals("hunter2", field.text)
        assertTrue(clips.clips.isEmpty())
    }

    @Test fun `en una contrasena la ficha tapa el texto`() {
        copy("dato"); pass(20)
        desk.editor = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        appear()
        assertEquals(listOf("••••••"), chips())
        deck.strip.chips[0].run()
        assertEquals("dato", field.text)
    }

    @Test fun `sin ficha si no se quiere, y al borrar el recorte se va`() {
        desk.settings.clipboardChip = false
        copy("dato"); pass(20)
        assertTrue(chips().isEmpty())
        assertEquals(listOf("dato"), texts())
        desk.settings.clipboardChip = true
        copy("otro"); pass(20)
        assertEquals(listOf("otro"), chips())
        clips.delete(setOf("otro"))
        assertTrue(chips().isEmpty())
    }

    @Test fun `la ficha no estorba a otras`() {
        copy("dato"); pass(20)
        val undo = Chip(0, "Deshacer") {}
        deck.strip.chips = listOf(undo)
        pass(60_000)
        assertEquals(listOf(undo), deck.strip.chips)
    }

    @Test fun `algo enorme lo pega la app`() {
        copy("x".repeat(ClipStore.MAX_LENGTH + 1)); pass(20)
        deck.strip.chips[0].run()
        assertEquals(listOf(Edit.PASTE), desk.orders)
        assertEquals("", field.text)
    }

    // --- En el servicio -----------------------------------------------------------------------------

    @Test fun `el servicio ofrece lo copiado, lo pega y abre el panel`() {
        clips.stop()
        val edit = android.widget.EditText(activity)
        activity.setContentView(edit); edit.requestFocus(); pass(50)
        val service = Robolectric.buildService(MeaCulpaService::class.java).create().get()
        settle()
        val info = EditorInfo()
        val connection = edit.onCreateInputConnection(info)
        val root = service.onCreateInputView() as ViewGroup
        val real = root.getChildAt(0) as KeyboardDeck
        val input = service.onCreateInputMethodInterface()
        fun appear() { input.startInput(connection, info); service.onStartInputView(info, false); pass(20) }

        // El reloj de Robolectric empieza en cero: para el servicio, lo copiado así es de hace años.
        copy("viejísimo"); appear()
        assertTrue(real.strip.chips.isEmpty())

        SystemClock.setCurrentTimeMillis(System.currentTimeMillis())
        system.setPrimaryClip(ClipData.newPlainText("", "recién copiado")); appear()
        assertEquals(listOf("recién copiado"), real.strip.chips.map { it.text })
        real.strip.chips[0].run()
        assertEquals("recién copiado", edit.text.toString())
        service.run(Shortcut.CLIPBOARD)
        val open = real.panel as ClipboardPanel
        assertTrue(views(open).any { (it as? TextView)?.text?.toString() == "recién copiado" })
        service.onDestroy()
    }

    // --- Aspecto ------------------------------------------------------------------------------------

    @Test fun `capturas`() {
        fun fill() {
            copy("Bizum a Marta: 612 34 56 78")
            copy("La reunión pasa al jueves a las 17:30, en la sala de abajo. Avisad a los de diseño, que no estaban en el correo, y traed impresas las dos propuestas.")
            copy("https://www.renfe.com/es/es/viajar/prepara-tu-viaje/horarios")
            copy("Calle de la Libertad 14, 3.º B\n28004 Madrid")
            copy("ES91 2100 0418 4502 0005 1332")
            clips.pin(setOf("ES91 2100 0418 4502 0005 1332", "Calle de la Libertad 14, 3.º B\n28004 Madrid"), true)
            copy("Localizador: X7KQ2P")
        }
        for (theme in listOf(Theme.LIGHT, Theme.DARK)) {
            val name = theme.name.lowercase()
            clips.delete(texts().toSet())
            desk.settings.clipboard = true
            build(theme)
            openPanel(); picture("vacio-$name")
            touch(named("Apagar portapapeles")); picture("apagado-$name")
            touch(named("Activar portapapeles"))
            fill(); pass(100); picture("panel-$name")
            touch(named("Bizum a Marta: 612 34 56 78"), 700); picture("menu-$name")
            touch(named("Fijar"))
            touch(named("Elegir varios")); touch(views().filter { it.tag is Clip }[0]); touch(views().filter { it.tag is Clip }[2])
            picture("lapiz-$name")
            desk.show(Place.KEYS)
            copy("Localizador: X7KQ2P"); pass(50); picture("ficha-$name")
        }
        assertNotNull(panel)
    }

    @Test @Config(qualifiers = "es-w891dp-h411dp-land-420dpi") fun `en horizontal cabe todo`() {
        build(Theme.LIGHT)
        copy("La reunión pasa al jueves a las 17:30, en la sala de abajo. Avisad a los de diseño, que no estaban en el correo, y traed impresas las dos propuestas."); copy("dato")
        openPanel(); picture("horizontal")
        touch(views().filter { it.tag is Clip }[1], 700); picture("horizontal-menu")
        for (name in listOf("Pegar", "Eliminar")) named(name).let {
            val at = IntArray(2); it.getLocationInWindow(at)
            assertTrue("$name ${at[1]}", at[1] >= 0 && at[1] + it.height <= deck.height)
        }
        touch(named("Pegar"))
        assertTrue(field.text.startsWith("La reunión"))
        touch(named("Apagar portapapeles")); picture("horizontal-apagado")
        val button = views().first { (it as? TextView)?.text?.toString() == "Activar portapapeles" }
        touch(button)
        assertTrue(desk.settings.clipboard)
    }

    @Test @Config(qualifiers = "es-w600dp-h1200dp-port-hdpi") fun `como en la captura de referencia`() {
        build(Theme.DARK); openPanel()
        touch(named("Apagar portapapeles")); picture("referencia-apagado")
        touch(named("Activar portapapeles")); copy("this is the text we are pinning"); pass(50); picture("referencia")
        touch(views().first { it.tag is Clip }, 700); picture("referencia-menu")
    }
}
