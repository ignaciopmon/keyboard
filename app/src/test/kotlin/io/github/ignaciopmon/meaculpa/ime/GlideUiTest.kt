package io.github.ignaciopmon.meaculpa.ime

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup
import io.github.ignaciopmon.meaculpa.core.FakeField
import io.github.ignaciopmon.meaculpa.core.FieldTraits
import io.github.ignaciopmon.meaculpa.core.Page
import org.json.JSONObject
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
import java.io.File

/** Escribir deslizando, con dedos de verdad sobre las teclas. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-w411dp-h891dp-port-420dpi")
class GlideUiTest : KeyboardController.Host {
    private lateinit var activity: Activity
    private lateinit var brain: Brain
    private lateinit var deck: KeyboardDeck
    private lateinit var controller: KeyboardController
    private val view get() = deck.keys
    private val field = FakeField().apply { sentences = true }
    private val engine = FakeGlide("casa", "cada", "caza", "que", "hola", "es", "a", "murciélago", "Madrid")
    private val fingers = Fingers { deck.keys }
    private val words get() = deck.strip.suggestions.let { listOf(it.typed) + it.words }

    override fun openEmoji() = Unit
    override fun switchKeyboard() = Unit
    override fun moveCursor(by: Int) = Unit

    @Before fun prepare() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        brain = Brain.get(activity)
        val deadline = System.currentTimeMillis() + 20_000
        while (brain.sources.isEmpty() && System.currentTimeMillis() < deadline) { Thread.sleep(20); shadowOf(Looper.getMainLooper()).idle() }
        brain.settings.prefs.edit().clear().commit()
        brain.settings.languages = setOf("es")
        brain.forget()
        brain.clearPersonal()
        GlideEngine.current = engine
        build(Theme.LIGHT)
    }

    @After fun close() {
        controller.dispose()
        GlideEngine.current = GlideEngine()
        // El cerebro es el mismo en todas las pruebas.
        brain.settings.prefs.edit().clear().commit()
        brain.forget()
    }

    private fun build(theme: Theme) {
        deck = KeyboardDeck(activity, Palettes.of(activity, theme, false))
        deck.strip.shortcuts = brain.settings.shortcuts.take(Settings.STRIP_SIZE)
        controller = KeyboardController(activity, brain, field, this)
        controller.view = deck.keys
        controller.strip = deck.strip
        activity.setContentView(deck, ViewGroup.LayoutParams(-1, -2))
        start()
    }

    private fun start(traits: FieldTraits = FieldTraits(), page: Page = Page.LETTERS) {
        controller.start(traits, field.cursor, false, page, EnterAction.NEW_LINE)
        fingers.pass(20)
    }

    private fun picture(name: String?): Bitmap {
        val bitmap = Bitmap.createBitmap(deck.width, deck.height, Bitmap.Config.ARGB_8888)
        deck.draw(Canvas(bitmap))
        if (name != null) {
            File("build/pictures").mkdirs()
            File("build/pictures/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return bitmap
    }

    /** Las teclas, sin la tira, que cambia con lo que se lee. */
    private fun keys() = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }

    private fun expect(text: String) = assertEquals(text, field.text)

    @Test fun `una frase sin levantar el dedo`() {
        fingers.slide("hola"); fingers.slide("casa")
        expect("Hola casa")
        assertEquals("casa", deck.strip.suggestions.typed)
        assertTrue("$words", "cada" in words)
        fingers.tap(",")
        fingers.slide("que")
        expect("Hola casa, que")
        fingers.tap(". ")
        fingers.slide("es")
        expect("Hola casa, que. Es")
        controller.pick("Es")
        fingers.tap("ta ")
        expect("Hola casa, que. Es ta ")
    }

    @Test fun `el trazo en claro y en oscuro`() {
        for (theme in listOf(Theme.LIGHT, Theme.DARK)) {
            field.text = ""; field.cursor = 0
            build(theme)
            fingers.slide("murcielago", lift = false)
            picture("trazo-${theme.name.lowercase()}")
            fingers.lift()
            fingers.pass(120)
            picture("trazo-${theme.name.lowercase()}-apagandose")
            expect("Murciélago")
        }
        fingers.slide("casa", lift = false)
        picture("trazo-casa")
        fingers.lift()
    }

    @Test fun `el trazo se apaga y sin el ajuste no se dibuja`() {
        val clean = keys()
        fingers.slide("casa", lift = false)
        assertFalse(clean.sameAs(keys()))
        fingers.lift()
        fingers.pass(150)
        assertFalse(clean.sameAs(keys()))
        fingers.pass(200)
        deck.keys.shift = Shift.ON
        assertTrue("a los 0,3 s no queda nada", clean.sameAs(keys()))
        brain.settings.glideTrail = false
        start()
        deck.keys.shift = Shift.ON
        fingers.slide("casa", lift = false)
        assertTrue("ni trazo, ni globo, ni tecla pulsada", clean.sameAs(keys()))
        fingers.lift()
        expect("Casa Casa")
    }

    @Test fun `un toque que resbala sigue siendo un toque`() {
        for (dx in listOf(0.2f, 0.4f, 0.55f, -0.5f)) {
            fingers.press(fingers.at("g")); fingers.pass(30)
            fingers.move(fingers.at("g", dx, dx / 2))
            fingers.lift(); fingers.pass(2000)
        }
        expect("Gggg")
        // Y manteniéndolo salen las variantes, algo más tarde si se ha movido.
        fingers.press(fingers.at("a")); fingers.move(fingers.at("a", 0.4f)); fingers.pass(500)
        fingers.lift()
        expect("Ggggá")
    }

    @Test fun `tecleando deprisa un resbalon mas largo tampoco`() {
        fingers.tap("ca")
        fingers.press(fingers.at("s")); fingers.move(fingers.at("s", 0.9f)); fingers.lift(); fingers.pass(60)
        fingers.tap("a ")
        expect("Casa ")
        // Pero un trazo de verdad sale aunque se acabe de tocar una letra.
        fingers.tap("a")
        fingers.slide("casa")
        expect("Casa a casa")
    }

    @Test fun `ni en la primera letra de la palabra siguiente`() {
        fun slip() { fingers.press(fingers.at("e")); fingers.move(fingers.at("e", -0.6f, 0.4f)); fingers.lift(); fingers.pass(60) }
        fingers.tap("casa "); slip(); fingers.tap("n, "); slip()
        expect("Casa en, e")
        // Sin prisas, eso mismo es un trazo corto.
        fingers.pass(1500); slip()
        expect("Casa en, e es")
    }

    @Test fun `el pulgar que resbala en la barra tambien pone el espacio`() {
        fingers.tap("la")
        for (dx in listOf(0.5f, -0.6f)) { fingers.press(fingers.at(" ")); fingers.move(fingers.at(" ", dx)); fingers.lift(); fingers.pass(60); fingers.tap("y") }
        expect("La y y")
    }

    @Test fun `deslizando no sale el globo ni las variantes`() {
        fingers.press(fingers.at("c"))
        fingers.move(fingers.at("a"))
        fingers.pass(900)
        picture("trazo-parado")
        fingers.move(fingers.at("s")); fingers.move(fingers.at("a"))
        fingers.lift()
        expect("Casa")
        // Quien arranca despacio tiene un poco más de tiempo.
        fingers.press(fingers.at("c")); fingers.move(fingers.at("c", -0.4f)); fingers.pass(320)
        fingers.move(fingers.at("a")); fingers.move(fingers.at("s")); fingers.move(fingers.at("a")); fingers.lift()
        expect("Casa casa")
    }

    @Test fun `quien se piensa la palabra con el dedo puesto tambien desliza`() {
        fingers.press(fingers.at("c")); fingers.pass(700)
        for (id in "asa") fingers.move(fingers.at("$id"))
        fingers.lift()
        expect("Casa")
        // Elegir una variante sigue siendo elegirla, aunque el dedo se pase un poco o baje.
        fingers.tap(" ")
        fingers.press(fingers.at("a")); fingers.pass(400); fingers.move(fingers.at("a", 1f, 0.8f)); fingers.lift()
        expect("Casa à")
        fingers.tap(" ")
        fingers.press(fingers.at("c")); fingers.pass(400); fingers.move(fingers.at("c", -1.2f)); fingers.lift()
        expect("Casa à ç")
    }

    @Test fun `lo que no se lee`() {
        // Cortísimo: era un toque.
        fingers.press(fingers.at("p")); fingers.move(fingers.at("p", -0.8f)); fingers.lift(); fingers.pass(50)
        expect("P")
        // Con una sola letra, también.
        fingers.pass(1500)
        fingers.press(fingers.at("a")); fingers.move(fingers.at("a", 0.65f)); fingers.lift(); fingers.pass(50)
        expect("Pa")
        val shown = words
        fingers.press(fingers.at("p")); fingers.move(fingers.at("z")); fingers.move(fingers.at("p")); fingers.lift(); fingers.pass(50)
        expect("Pa")
        assertEquals("la tira vuelve a lo que había", shown, words)
        fingers.tap("n ")
        expect("Pan ")
    }

    @Test fun `la tira va ensenando lo que lee sin pasarse`() {
        val start = SystemClock.uptimeMillis()
        fingers.slide("murcielago", lift = false)
        assertEquals("Murciélago", deck.strip.suggestions.typed)
        val most = (SystemClock.uptimeMillis() - start) / 70
        assertTrue("${engine.peeks.size} lecturas de $most", engine.peeks.size in most / 2..most)
        expect("")
        fingers.pass(500)
        val before = engine.peeks.size
        fingers.pass(1000)
        assertEquals("con el dedo quieto no hay nada nuevo que leer", before, engine.peeks.size)
        fingers.lift()
        expect("Murciélago")
        assertEquals("un solo lector mientras no se aprende nada", 1, engine.created)
    }

    @Test fun `otro dedo lo termina y hace lo suyo`() {
        fingers.slide("casa", lift = false)
        fingers.press(fingers.at(" "), 1)
        expect("Casa")
        fingers.lift(1)
        expect("Casa ")
        // El primero ya no pinta nada.
        fingers.move(fingers.at("p")); fingers.lift()
        expect("Casa ")
        fingers.slide("casa", lift = false)
        fingers.slide("que", finger = 1)
        fingers.lift()
        expect("Casa casa que")
        fingers.slide("hola", lift = false)
        fingers.press(fingers.at("<"), 1); fingers.lift(1); fingers.lift()
        expect("Casa casa que")
    }

    @Test fun `cancelado no escribe nada y no deja nada`() {
        fingers.tap("mana")
        fingers.slide("casa", lift = false)
        fingers.cancel()
        fingers.pass(400)
        expect("Mana")
        assertEquals("Mana", deck.strip.suggestions.typed)
        fingers.tap("na ")
        expect("Mañana ")
    }

    @Test fun `mayusculas`() {
        field.sentences = false
        start()
        fingers.tap("a "); view.shift = Shift.OFF
        fingers.press(fingers.at("shift")); fingers.lift(); fingers.pass(50)
        fingers.slide("casa"); fingers.slide("casa")
        expect("a Casa casa")
        repeat(2) { fingers.press(fingers.at("shift")); fingers.lift(); fingers.pass(50) }
        fingers.slide("casa"); fingers.slide("hola")
        expect("a Casa casa CASA HOLA")
        assertEquals(Shift.LOCK, view.shift)
        fingers.press(fingers.at("shift")); fingers.lift(); fingers.pass(500)
        // Mantenida con un dedo mientras el otro desliza: al soltarla, minúsculas.
        fingers.press(fingers.at("shift"), 1)
        fingers.slide("casa")
        fingers.lift(1); fingers.pass(50)
        assertEquals(Shift.OFF, view.shift)
        fingers.slide("casa")
        expect("a Casa casa CASA HOLA Casa casa")
    }

    @Test fun `solo empieza en una letra`() {
        brain.settings.numberRow = true
        start()
        fingers.pass(50)
        for (id in listOf(",", ".", "5")) {
            field.text = ""; field.cursor = 0
            start()
            fingers.press(fingers.at(id)); fingers.move(fingers.at("a"), speed = 40f); fingers.lift(); fingers.pass(50)
            expect(id)
        }
        field.text = ""; field.cursor = 0
        start(page = Page.SYMBOLS_MORE)
        fingers.press(fingers.at("π")); fingers.move(fingers.at("©")); fingers.lift()
        expect("Π")
        assertTrue(engine.peeks.isEmpty())
    }

    @Test fun `apagado o donde no toca se escribe como siempre`() {
        fun one(traits: FieldTraits = FieldTraits()) { field.text = ""; field.cursor = 0; start(traits); fingers.slide("casa", speed = 40f); expect("C") }
        brain.settings.glide = false
        one()
        brain.settings.glide = true
        one(FieldTraits(suggest = false))
        start(); fingers.slide("que"); expect("C que")
        // Apagar las sugerencias y las correcciones no es apagar esto.
        brain.settings.suggest = false; brain.settings.correct = false
        field.text = ""; field.cursor = 0
        start(); fingers.slide("casa"); fingers.slide("que"); expect("Casa que")
        assertEquals(listOf(""), words)
    }

    @Test fun `el entrenamiento sigue siendo a toques`() {
        val taps = ArrayList<Pair<Float, Float>>()
        view.onRawTap = { x, y -> taps += x to y }
        fingers.slide("casa")
        assertEquals(1, taps.size)
        expect("")
        view.onRawTap = null
    }

    @Test fun `borrar una vez la quita entera y mantener sigue borrando`() {
        fingers.slide("hola"); fingers.slide("casa"); fingers.tap("<")
        expect("Hola")
        fingers.slide("casa"); fingers.slide("que")
        fingers.press(fingers.at("<")); fingers.pass(400 + 55 * 2 + 10); fingers.lift()
        expect("Hola c")
        fingers.press(fingers.at("<")); fingers.pass(3000); fingers.lift()
        expect("")
    }

    @Test fun `empezar la eme en el borde de borrar no se lleva lo escrito`() {
        fun late(vararg way: String) { fingers.press(fingers.at("m", 0.6f)); for (id in way) fingers.move(fingers.at(id)); fingers.lift(); fingers.pass(40) }
        fun bat() = late("u", "r", "c", "i", "e", "l", "a", "g", "o")
        fingers.tap("uno dos,"); bat()
        expect("Uno dos, murciélago")
        bat()
        expect("Uno dos, murciélago murciélago")
        // Si no se lee nada, todo queda como estaba.
        late("i")
        expect("Uno dos, murciélago murciélago")
        // Sin salir de su fila sí es borrar.
        late("n")
        expect("Uno dos, ")
    }

    @Test fun `deslizar desde borrar`() {
        fingers.tap("uno dos tres")
        fingers.press(fingers.at("<"))
        expect("Uno dos tre")
        fingers.move(fingers.at("<", -0.3f))
        expect("Uno dos tre")
        fingers.move(fingers.at("<", -0.8f))
        expect("Uno dos tres")
        assertEquals(8 to 12, field.cursor to field.selectionEnd)
        picture("borrar-deslizando")
        fingers.move(fingers.at("<", -1.3f))
        assertEquals(4 to 12, field.cursor to field.selectionEnd)
        fingers.move(fingers.at("<", -0.8f))
        fingers.pass(800)
        expect("Uno dos tres")
        fingers.lift()
        expect("Uno dos ")
        // De vuelta a la tecla, no se borra nada.
        fingers.press(fingers.at("<")); fingers.move(fingers.at("<", -2f)); fingers.move(fingers.at("<")); fingers.lift()
        expect("Uno dos ")
        fingers.press(fingers.at("<")); fingers.move(fingers.at("<", -2f)); fingers.cancel()
        expect("Uno dos ")
        assertFalse(field.hasSelection())
        // Otro dedo hace lo mismo que soltar.
        fingers.press(fingers.at("<")); fingers.move(fingers.at("<", -0.8f)); fingers.press(fingers.at("y"), 1); fingers.lift(1); fingers.lift()
        expect("Uno y")
        brain.settings.glide = false
        start()
        fingers.press(fingers.at("<")); fingers.move(fingers.at("<", -2f)); fingers.lift()
        expect("Uno ")
    }

    @Test fun `el gesto de atras no se lleva las letras`() {
        val area = view.systemGestureExclusionRects.single()
        assertEquals(0, area.left); assertEquals(view.width, area.right)
        assertEquals(0, area.top)
        for (id in listOf("a", "q", "p", "ñ", "m")) fingers.at(id).let { (x, y) -> assertTrue(id, area.contains(x.toInt(), y.toInt())) }
        assertFalse(fingers.at(" ").let { (x, y) -> area.contains(x.toInt(), y.toInt()) })
        fingers.press(fingers.at("page")); fingers.lift(); fingers.pass(50)
        assertTrue(view.systemGestureExclusionRects.isEmpty())
        fingers.press(fingers.at("page")); fingers.lift(); fingers.pass(50)
        assertEquals(1, view.systemGestureExclusionRects.size)
        brain.settings.glide = false
        start()
        assertTrue(view.systemGestureExclusionRects.isEmpty())
    }

    @Test fun `aprende de los trazos aparte de los toques`() {
        val profile = brain.portrait
        fingers.slide("casa"); fingers.slide("cada")
        controller.pick("caza")
        assertEquals(listOf("casa", "caza"), engine.taught.map { it.lowercase() })
        assertEquals(setOf("c"), profile.strokes.stats.keys)
        assertTrue(profile.model.stats.isEmpty())
        assertEquals(0, profile.stats.taps)
        assertTrue(brain.habits.words.keys.containsAll(listOf("casa", "caza")))
        // Se guarda con lo demás, y los archivos de antes no lo traen.
        val json = JSONObject(Codec.encode(profile).toString())
        val copy = Profile("copia").also { Codec.decode(json, it) }
        assertEquals(profile.strokes.stats.getValue("c").n, copy.strokes.stats.getValue("c").n, 0.0)
        json.remove("strokes")
        assertTrue(Profile("vieja").also { Codec.decode(json, it) }.strokes.stats.isEmpty())
        // A otro tamaño de tecla, el mismo desvío en milímetros.
        profile.strokes.stats.getValue("c").x = 0.2
        profile.fitTo(profile.keyWidth * 2, profile.keyHeight)
        assertEquals(0.1, profile.strokes.stats.getValue("c").x, 1e-6)
        brain.forget()
        assertTrue(profile.strokes.stats.isEmpty())
        // En incógnito, nada.
        brain.settings.incognito = true
        start()
        engine.taught.clear()
        fingers.slide("casa"); fingers.slide("hola"); fingers.tap(" ")
        assertTrue(engine.taught.isEmpty() && profile.strokes.stats.isEmpty())
    }

    @Test fun `a medio trazo se puede acabar todo`() {
        fingers.slide("casa", lift = false)
        controller.finish()
        fingers.lift()
        expect("")
        start()
        fingers.slide("casa")
        expect("Casa")
        fingers.slide("hola", lift = false)
        start()
        fingers.move(fingers.at("p")); fingers.lift()
        expect("Casa")
        assertTrue(words.toString(), "Hola" !in words && "hola" !in words)
        fingers.tap("s ")
        expect("Casas ")
    }
}
