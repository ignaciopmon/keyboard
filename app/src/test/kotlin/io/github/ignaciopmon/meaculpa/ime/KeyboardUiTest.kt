package io.github.ignaciopmon.meaculpa.ime

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import io.github.ignaciopmon.meaculpa.core.FakeField
import io.github.ignaciopmon.meaculpa.core.FieldTraits
import io.github.ignaciopmon.meaculpa.core.Page
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
    private lateinit var view: KeyboardView
    private lateinit var controller: KeyboardController
    private val field = FakeField()
    private var opened = ""

    override fun openSettings() { opened += "ajustes " }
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
        build(Theme.LIGHT)
    }

    private fun build(theme: Theme) {
        view = KeyboardView(activity, Palettes.of(activity, theme, false))
        controller = KeyboardController(activity, brain, field, this)
        controller.view = view
        activity.setContentView(view, android.view.ViewGroup.LayoutParams(-1, -2))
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

    private fun picture(name: String, of: View = view): Bitmap {
        val bitmap = Bitmap.createBitmap(of.width, of.height, Bitmap.Config.ARGB_8888)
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

    @Test fun `una errata corregida se confiesa y mueve la tecla`() {
        val before = view.painter.keys.first { it.key.id == "l" }.path.let { android.graphics.RectF().also { r -> it.computeBounds(r, true) } }
        type("ho"); type("l", dx = 0.6f)
        assertEquals("hoñ", field.text)
        type("<la p")
        assertEquals("hola p", field.text)
        assertEquals(1, brain.portrait.stats.blames)
        pass(200)
        picture("confesion")
        pass(600)
        val after = view.painter.keys.first { it.key.id == "l" }.path.let { android.graphics.RectF().also { r -> it.computeBounds(r, true) } }
        assertTrue("la l debe ensancharse hacia donde cayó el dedo", after.right > before.right + 2f)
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
        picture("moldeado")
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
        press(at("page")); press(at("emoji"))
        press(at("space"), 700)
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
}
