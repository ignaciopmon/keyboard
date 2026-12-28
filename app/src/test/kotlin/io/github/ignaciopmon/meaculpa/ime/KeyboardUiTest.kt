package io.github.ignaciopmon.meaculpa.ime

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import io.github.ignaciopmon.meaculpa.core.FakeField
import io.github.ignaciopmon.meaculpa.core.FieldTraits
import io.github.ignaciopmon.meaculpa.core.Page
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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

/** El teclado entero, con toques de verdad sobre la vista. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-w411dp-h891dp-port-420dpi")
class KeyboardUiTest : KeyboardController.Host {
    private lateinit var activity: Activity
    private lateinit var brain: Brain
    private lateinit var deck: KeyboardDeck
    private lateinit var view: KeyboardView
    private lateinit var controller: KeyboardController
    private val field = FakeField()
    private var opened = ""

    override fun openEmoji() { opened += "emoji " }
    override fun switchKeyboard() { opened += "cambiar " }
    override fun moveCursor(by: Int) {
        field.cursor = (field.cursor + by).coerceIn(0, field.text.length)
        controller.cursorMoved(field.cursor, false)
    }

    @Before fun prepare() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        brain = Brain.get(activity)
        val deadline = System.currentTimeMillis() + 20_000
        while (brain.sources.isEmpty() && System.currentTimeMillis() < deadline) { Thread.sleep(20); shadowOf(Looper.getMainLooper()).idle() }
        brain.forget()
        brain.clearPersonal()
        brain.settings.numberRow = false
        brain.settings.molded = true
        build(Theme.LIGHT)
    }

    private fun build(theme: Theme) {
        deck = KeyboardDeck(activity, Palettes.of(activity, theme, false))
        view = deck.keys
        deck.strip.shortcuts = brain.settings.shortcuts.take(Settings.STRIP_SIZE)
        controller = KeyboardController(activity, brain, field, this)
        controller.view = view
        controller.strip = deck.strip
        activity.setContentView(deck, android.view.ViewGroup.LayoutParams(-1, -2))
        start()
    }

    private fun start(page: Page = Page.LETTERS) {
        controller.start(FieldTraits(), field.cursor, false, page, EnterAction.NEW_LINE)
        pass(0)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun event(action: Int, vararg points: Pair<Int, Pair<Float, Float>>) {
        val now = SystemClock.uptimeMillis()
        val properties = points.map { (id, _) -> MotionEvent.PointerProperties().also { it.id = id; it.toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = points.map { (_, p) -> MotionEvent.PointerCoords().also { it.x = p.first; it.y = p.second; it.pressure = 1f; it.size = 1f } }
        val e = MotionEvent.obtain(now, now, action, points.size, properties.toTypedArray(), coords.toTypedArray(), 0, 0, 1f, 1f, 0, 0, 0, 0)
        view.dispatchTouchEvent(e)
        e.recycle()
    }

    private fun at(id: String, dx: Float = 0f, dy: Float = 0f): Pair<Float, Float> {
        val key = view.painter.keys.first { it.key.id == id }
        return key.cx + dx * view.painter.unitX to key.cy + dy * view.painter.unitY
    }

    private fun press(p: Pair<Float, Float>, hold: Long = 20) {
        event(MotionEvent.ACTION_DOWN, 0 to p); pass(hold); event(MotionEvent.ACTION_UP, 0 to p); pass(80)
    }

    private fun type(text: String, dx: Float = 0f, dy: Float = 0f) {
        for (c in text) press(if (c == ' ') at("space", 0f, dy) else if (c == '<') at("backspace") else at(c.toString(), dx, dy))
    }

    private fun picture(name: String, of: View = deck): Bitmap {
        val bitmap = Bitmap.createBitmap(of.width, of.height, Bitmap.Config.ARGB_8888)
        // La primera vez que se dibuja una vista recién encendida, sus esquinas salen un nivel distintas.
        of.draw(Canvas(bitmap))
        bitmap.eraseColor(0)
        of.draw(Canvas(bitmap))
        File("build/pictures").mkdirs()
        File("build/pictures/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return bitmap
    }

    @Test fun `escribir y corregir`() {
        type("manana voy a tu casa ")
        assertEquals("mañana voy a tu casa ", field.text)
        type("murcielag")
        picture("sugerencias")
        type("o ")
        assertEquals("mañana voy a tu casa murciélago ", field.text)
    }

    // --- Intro ---------------------------------------------------------------------------------------

    private fun chat(page: Page = Page.LETTERS, action: EnterAction = EnterAction.SEND, held: EnterAction? = EnterAction.NEW_LINE) {
        field.multiline = action == EnterAction.NEW_LINE
        controller.start(FieldTraits(), field.cursor, false, page, action, held)
        pass(50)
    }

    @Test fun `intro mantenida enseña lo que hara y se puede cancelar`() {
        chat()
        type("hola"); pass(250)
        val calm = picture("intro_enviar")
        event(MotionEvent.ACTION_DOWN, 0 to at("enter")); pass(20)
        val pressed = picture("intro_mantenida")
        pass(300)
        assertTrue("un toque lento sigue siendo un toque", pressed.sameAs(picture("intro_mantenida")))
        pass(200)
        val open = picture("intro_mantenida")
        assertFalse("se ve el globo", pressed.sameAs(open))
        event(MotionEvent.ACTION_MOVE, 0 to at("enter", dy = -0.8f)); pass(20)
        assertTrue("en el globo también vale", open.sameAs(picture("intro_mantenida")))
        event(MotionEvent.ACTION_MOVE, 0 to at("enter", dx = -2f)); pass(20)
        assertFalse("se nota que ya no hará nada", open.sameAs(picture("intro_apartada")))
        event(MotionEvent.ACTION_UP, 0 to at("enter", dx = -2f)); pass(250)
        assertEquals(listOf(0, 0), listOf(field.actions, field.holds))
        assertTrue("no queda nada pintado", calm.sameAs(picture("intro_enviar")))
        press(at("enter"), hold = 600)
        assertEquals(listOf(0, 1), listOf(field.actions, field.holds))
        press(at("enter"))
        assertEquals(listOf(1, 1), listOf(field.actions, field.holds))
    }

    @Test fun `sin otra cosa que hacer mantener intro es tocarla`() {
        chat(action = EnterAction.NEXT, held = null)
        event(MotionEvent.ACTION_DOWN, 0 to at("enter")); pass(20)
        val pressed = picture("intro_siguiente")
        pass(900)
        assertTrue(pressed.sameAs(picture("intro_siguiente")))
        event(MotionEvent.ACTION_UP, 0 to at("enter")); pass(50)
        assertEquals(listOf(1, 0), listOf(field.actions, field.holds))
    }

    @Test fun `entre el punto o borrar e intro gana el que no envia`() {
        val left = view.painter.keys.first { it.key.id == "enter" }.key.let { it.left + 0.08f - it.cx }
        type("hola")
        press(at("enter", dx = left))
        assertEquals("donde salta de línea es de Intro", "hola\n", field.text)
        chat()
        type("que")
        press(at("enter", dx = left))
        assertEquals("hola\nqué.", field.text)
        press(at("enter", dy = -0.45f))
        assertEquals("hola\nque", field.text)
        assertEquals(0, field.actions)
        press(at("enter", dx = left + 0.12f))
        assertEquals("un poco más adentro ya es Intro", 1, field.actions)
    }

    @Test fun `la letra que pisa a intro es del mensaje siguiente`() {
        chat()
        type("hola")
        var sent = ""
        field.onAction = { sent = field.text }
        event(MotionEvent.ACTION_DOWN, 0 to at("enter")); pass(20)
        event(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 0 to at("enter"), 1 to at("q")); pass(20)
        event(MotionEvent.ACTION_POINTER_UP, 0 to at("enter"), 1 to at("q")); pass(20)
        event(MotionEvent.ACTION_UP, 1 to at("q")); pass(50)
        assertEquals("hola", sent)
        assertEquals(1, field.actions)
        assertEquals("holaq", field.text)
    }

    @Test fun `desde los numeros tambien se envia`() {
        chat(page = Page.NUMBERS)
        type("12")
        picture("intro_numeros")
        press(at("enter"), hold = 600); press(at("enter"))
        assertEquals("12", field.text)
        assertEquals(listOf(1, 1), listOf(field.actions, field.holds))
    }

    @Test fun `una sugerencia quitada no vuelve hasta que se escribe`() {
        type("teclad")
        assertTrue("teclado" in deck.strip.suggestions.words)
        controller.hide("teclado")
        assertFalse("${deck.strip.suggestions.words}", "teclado" in deck.strip.suggestions.words)
        type("o teclado teclado teclad")
        assertTrue("${deck.strip.suggestions.words}", "teclado" in deck.strip.suggestions.words)
    }

    @Test fun `una errata corregida se confiesa y mueve la tecla`() {
        val before = view.painter.keys.first { it.key.id == "s" }.path.let { android.graphics.RectF().also { r -> it.computeBounds(r, true) } }
        type("ca"); type("s", dx = 0.6f)
        assertEquals("cad", field.text)
        type("<sa p")
        assertEquals("casa p", field.text)
        assertEquals(1, brain.portrait.stats.blames)
        pass(200)
        picture("confesion")
        pass(600)
        val after = view.painter.keys.first { it.key.id == "s" }.path.let { android.graphics.RectF().also { r -> it.computeBounds(r, true) } }
        assertTrue("la s debe ensancharse hacia donde cayó el dedo", after.right > before.right + 2f)
    }

    @Test fun `despues de mucho escribir con desvio`() {
        val text = "el pinguino hizo kilometros bajo la lluvia y extranaba a su querido cachorro que jugaba con la zeta de whisky "
        repeat(3) {
            for (c in text) {
                val right = "yuiophjklnmb".indexOf(c) >= 0
                val p = if (c == ' ') at("space", 0f, 0.15f) else at(c.toString(), if (right) -0.24f else 0.2f, if (c in "qwertyuiop") 0.22f else 0.12f)
                press(p)
            }
        }
        type("murcielago")
        pass(600)
        // Los números de las esquinas se ven enteros: la tecla de al lado no los pisa.
        fun digits(molded: Boolean): Float {
            brain.settings.molded = molded
            view.dress(brain.settings)
            val shot = picture(if (molded) "moldeado" else "sin-moldear")
            val d = activity.resources.displayMetrics.density
            val top = view.top + view.painter.keys[0].bounds.top
            return (0 until shot.width).sumOf { x -> ((top + 3 * d).toInt()..(top + 11 * d).toInt()).count { Color.luminance(shot.getPixel(x, it)) < 0.4f } }.toFloat()
        }
        val whole = digits(molded = false)
        assertEquals(whole, digits(molded = true), whole * 0.06f)
        build(Theme.DARK); type("tambien"); pass(600); picture("moldeado-oscuro")
        assertTrue(brain.portrait.stats.taps > 150)
        assertTrue(brain.portrait.history.isNotEmpty())
        val copy = Profile("copia")
        Codec.decode(org.json.JSONObject(Codec.encode(brain.portrait).toString()), copy)
        assertEquals(brain.portrait.stats.taps, copy.stats.taps)
        assertEquals(brain.portrait.model.stats["e"]!!.n, copy.model.stats["e"]!!.n, 0.01)
        assertEquals(brain.portrait.history.size, copy.history.size)
    }

    @Test fun `dos pulgares a la vez`() {
        val h = at("h"); val o = at("o")
        event(MotionEvent.ACTION_DOWN, 0 to h)
        event(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 0 to h, 1 to o)
        event(MotionEvent.ACTION_POINTER_UP, 0 to h, 1 to o)
        event(MotionEvent.ACTION_UP, 1 to o)
        pass(50)
        assertEquals("ho", field.text)
    }

    @Test fun `mantener pulsado ofrece variantes`() {
        val e = at("e")
        event(MotionEvent.ACTION_DOWN, 0 to e); pass(400)
        picture("variantes")
        event(MotionEvent.ACTION_UP, 0 to e); pass(50)
        assertEquals("3", field.text)
        val a = at("a")
        event(MotionEvent.ACTION_DOWN, 0 to a); pass(400)
        event(MotionEvent.ACTION_UP, 0 to a); pass(50)
        assertEquals("3á", field.text)
        val e2 = at("e")
        event(MotionEvent.ACTION_DOWN, 0 to e2); pass(400)
        val moved = e2.first + 45 * activity.resources.displayMetrics.density to e2.second
        event(MotionEvent.ACTION_MOVE, 0 to moved)
        event(MotionEvent.ACTION_UP, 0 to moved); pass(50)
        assertEquals("3áé", field.text)
        val p = at("p")
        event(MotionEvent.ACTION_DOWN, 0 to p); pass(400); event(MotionEvent.ACTION_UP, 0 to p)
        assertEquals("3áé0", field.text)
    }

    @Test fun `borrar manteniendo pulsado`() {
        type("uno dos tres cuatro cinco seis siete ocho nueve diez ")
        press(at("backspace"), 400 + 55 * 14 + 160 * 3)
        assertTrue(field.text, field.text.length < 32)
        press(at("backspace"), 5000)
        assertEquals("", field.text)
    }

    @Test fun `mayusculas`() {
        press(at("shift")); type("ab")
        assertEquals("Ab", field.text)
        press(at("shift")); press(at("shift")); type("cd")
        assertEquals("AbCD", field.text)
        press(at("shift")); type("e")
        assertEquals("AbCDe", field.text)
    }

    @Test fun `simbolos y vuelta a letras`() {
        type("son ")
        press(at("page")); picture("simbolos")
        press(at("5")); press(at("€"))
        press(at("space")); type("y")
        assertEquals("son 5€ y", field.text)
        press(at("page")); press(at("more")); picture("simbolos-2")
        press(at("page")); press(at("emoji")); press(at("space"), 700)
        assertEquals("emoji cambiar ", opened)
    }

    @Test fun `deslizar en la barra mueve el cursor`() {
        type("hola mundo")
        val s = at("space"); val d = activity.resources.displayMetrics.density
        event(MotionEvent.ACTION_DOWN, 0 to s)
        event(MotionEvent.ACTION_MOVE, 0 to (s.first - 20 * d to s.second))
        event(MotionEvent.ACTION_MOVE, 0 to (s.first - 20 * d - 5 * 9 * d - 2 to s.second))
        event(MotionEvent.ACTION_UP, 0 to (s.first - 66 * d to s.second))
        assertEquals("hola mundo", field.text)
        assertEquals(5, field.cursor)
    }

    @Test fun `teclado numerico`() {
        start(Page.NUMBERS)
        picture("numeros")
        for (id in listOf("+", "3", "4", "space", "6", "0", "0")) press(at(id))
        assertEquals("+34 600", field.text)
        press(at("page")); type("a")
        assertEquals("+34 600a", field.text)
    }

    @Test fun `fila de numeros`() {
        brain.settings.numberRow = true
        start()
        view.measure(View.MeasureSpec.makeMeasureSpec(view.width, View.MeasureSpec.EXACTLY), 0)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        assertNotNull(view.painter.keys.firstOrNull { it.key.id == "7" })
        type("a7")
        assertEquals("a7", field.text)
        picture("fila-numeros")
    }

    private fun down(vararg points: Pair<Int, Pair<Float, Float>>) =
        event(if (points.size == 1) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN or ((points.size - 1) shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), *points)

    /** El primer dedo de [points] se levanta; queda el segundo, que se levanta después. */
    private fun upBoth(first: Pair<Int, Pair<Float, Float>>, second: Pair<Int, Pair<Float, Float>>) {
        event(MotionEvent.ACTION_POINTER_UP, first, second)
        event(MotionEvent.ACTION_UP, second)
        pass(80)
    }

    @Test fun `al mantener pulsado sale siempre la primera variante`() {
        for (key in view.painter.keys.map { it.key }.filter { it.alternates.isNotEmpty() }) {
            field.text = ""; field.cursor = 0
            start()
            val p = at(key.id)
            event(MotionEvent.ACTION_DOWN, 0 to p); pass(400); event(MotionEvent.ACTION_UP, 0 to p); pass(50)
            assertEquals(key.id, key.alternates.first(), field.text)
        }
    }

    @Test fun `los dos pulgares tambien al cambiar de pagina`() {
        press(at("page")); press(at("5")); press(at("€"))
        val space = at("space"); val y = at("6")
        down(0 to space); down(0 to space, 1 to y); upBoth(0 to space, 1 to y)
        assertEquals("5€ y", field.text)
        val page = at("page"); val q = at("q")
        down(0 to page); down(0 to page, 1 to q); upBoth(0 to page, 1 to q)
        assertEquals("5€ y1", field.text)
    }

    @Test fun `elegir sugerencia con la ultima letra aun pulsada`() {
        type("murciel")
        val strip = deck.strip
        val word = strip.suggestions.words[0]
        val a = at("a")
        picture("sugerencias-a-medias")
        val shown = strip.suggestions.correction ?: strip.suggestions.typed
        strip.listener = object : StripView.Listener {
            override fun onStripTouched() = view.flush()
            override fun onMenu() = Unit
            override fun onMic() = Unit
            override fun onShortcut(shortcut: Shortcut) = Unit
            override fun onPick(word: String) = controller.pick(word)
            override fun onHoldWord(word: String) = Unit
            override fun onHoldShortcut(shortcut: Shortcut) = Unit
        }
        down(0 to a)
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val now = SystemClock.uptimeMillis()
            strip.dispatchTouchEvent(MotionEvent.obtain(now, now, action, strip.width / 2f, strip.height / 2f, 0))
        }
        event(MotionEvent.ACTION_UP, 0 to a); pass(80)
        assertEquals("$shown ", field.text)
        assertNotNull(word)
    }

    @Test fun `corregir sin ensenar sugerencias`() {
        brain.settings.suggest = false
        start()
        type("manana")
        assertTrue(deck.strip.suggestions.words.isEmpty())
        type(" ")
        assertEquals("mañana ", field.text)
        brain.settings.suggest = true
    }

    @Test fun `los ajustes se aplican con el teclado abierto`() {
        type("mana")
        brain.settings.correct = false
        controller.settingsChanged(field.cursor)
        type("na ")
        assertEquals("manana ", field.text)
        brain.settings.correct = true
    }

    @Test fun `olvidar devuelve las teclas a su sitio al momento`() {
        repeat(4) { type("la lluvia en sevilla es una maravilla ", dx = 0.2f) }
        pass(600)
        fun edge() = android.graphics.RectF().also { r -> view.painter.keys.first { it.key.id == "s" }.path.computeBounds(r, true) }.right
        val learned = edge()
        brain.forget()
        pass(600)
        assertTrue(edge() < learned - 2f)
        type("ya ")
        assertTrue(brain.portrait.stats.taps < 5)
    }

    @Test fun `el margen de la barra de navegacion agranda el teclado`() {
        val before = deck.height
        val row = view.painter.unitY
        deck.bottomInset = 126
        pass(50)
        assertEquals(before + 126, deck.height)
        assertEquals(row, view.painter.unitY, 0.5f)
    }

    // --- Lo que se guarda ----------------------------------------------------------------------------

    @Test fun `una palabra desconocida se guarda aparte hasta que se repite`() {
        val file = brain.personalFile
        brain.keepWord("Nekane"); brain.keepWord("iPhono"); brain.keepWord("iPhono")
        brain.saveNow()
        val deadline = System.currentTimeMillis() + 5_000
        while (!file.exists() && System.currentTimeMillis() < deadline) Thread.sleep(20)
        Thread.sleep(100)
        val saved = org.json.JSONObject(file.readText())
        assertEquals("$saved", listOf("iPhono"), saved.getJSONObject("words").keys().asSequence().toList())
        assertEquals("$saved", listOf("nekane"), saved.getJSONObject("waiting").keys().asSequence().toList())
        assertEquals(listOf("iPhono"), brain.ownWords())
    }

    @Test fun `en incognito no se apunta ni la primera vez`() {
        brain.settings.incognito = true
        start()
        type("wixkuy ")
        assertEquals(0, brain.waiting())
        assertTrue(brain.habits.words.isEmpty() && brain.habits.cases.isEmpty())
        brain.settings.incognito = false
        start()
        type("wixkuy ")
        assertEquals(field.text, 1, brain.waiting())
    }

    // --- Aspecto ------------------------------------------------------------------------------------

    @Test fun `parecido a las capturas de referencia`() {
        brain.settings.molded = false
        for (theme in listOf(Theme.LIGHT, Theme.DARK)) {
            build(theme)
            press(at("shift")); press(at("shift"))
            pass(100)
            picture("aspecto-${theme.name.lowercase()}")
        }
        brain.settings.keyShape = KeyShape.ROUND
        build(Theme.LIGHT); type("afternoon"); picture("aspecto-pildoras")
        brain.settings.keyShape = KeyShape.CLASSIC
        brain.settings.emojiKey = false
        build(Theme.DARK); picture("aspecto-coma")
        val q = at("e")
        event(MotionEvent.ACTION_DOWN, 0 to q); pass(20); picture("globo"); pass(400); picture("globo-variantes")
        event(MotionEvent.ACTION_CANCEL, 0 to q)
        brain.settings.emojiKey = true
    }
}
