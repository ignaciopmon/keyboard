package io.github.ignaciopmon.meaculpa.ime

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Insets
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.TextView
import io.github.ignaciopmon.meaculpa.R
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
import org.robolectric.shadows.ShadowChoreographer
import java.io.File
import java.time.Duration

/** Una mano, cambiar tamaño y flotante, con el teclado entero dentro de una ventana de mentira. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-w411dp-h891dp-port-420dpi")
class DeckUiTest : KeyboardController.Host {
    private lateinit var activity: Activity
    private lateinit var brain: Brain
    private lateinit var settings: Settings
    private lateinit var window: FrameLayout
    private lateinit var stage: DeckStage
    private lateinit var controller: KeyboardController
    private val deck get() = stage.deck
    private val field = FakeField()
    private var sizes = ArrayList<Pair<Float, Float>>()
    private var opened = 0
    private val d get() = activity.resources.displayMetrics.density

    override fun openEmoji() { opened++ }
    override fun switchKeyboard() = Unit
    override fun moveCursor(by: Int) = Unit

    @Before fun prepare() {
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        brain = Brain.get(activity)
        val deadline = System.currentTimeMillis() + 20_000
        while (brain.sources.isEmpty() && System.currentTimeMillis() < deadline) { Thread.sleep(20); shadowOf(Looper.getMainLooper()).idle() }
        brain.forget()
        brain.clearPersonal()
        settings = brain.settings
        settings.prefs.edit().clear().commit()
        settings.wallpaper = false
        build()
    }

    /** Una app con texto detrás y el teclado delante, con la ventana como la pone el servicio. */
    private fun build(theme: Theme = Theme.LIGHT, bottom: Int = 24) {
        val palette = Palettes.of(activity, theme, false)
        val deck = KeyboardDeck(activity, palette)
        stage = DeckStage(activity, deck, palette, settings)
        deck.strip.shortcuts = settings.shortcuts.take(Settings.STRIP_SIZE)
        controller = KeyboardController(activity, brain, field, this)
        controller.view = deck.keys
        controller.strip = deck.strip
        sizes = ArrayList()
        deck.keys.onKeySize = { w, h -> sizes += w to h }
        window = FrameLayout(activity)
        window.addView(TextView(activity).apply {
            text = "Mensaje de prueba. ".repeat(140)
            textSize = 16f
            setTextColor(if (palette.dark) 0xFFDDDDDD.toInt() else 0xFF333333.toInt())
            setBackgroundColor(if (palette.dark) 0xFF101010.toInt() else Color.WHITE)
        }, FrameLayout.LayoutParams(-1, -1))
        window.addView(stage, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        stage.onTall = { stage.layoutParams = stage.layoutParams.apply { height = if (stage.tall) -1 else -2 } }
        stage.onTall()
        activity.actionBar?.hide()
        activity.setContentView(window)
        pass(0)
        margins(bottom = bottom)
        controller.start(FieldTraits(), field.cursor, stage.width > stage.resources.displayMetrics.heightPixels, Page.LETTERS, EnterAction.NEW_LINE)
        pass(0)
    }

    private fun margins(left: Int = 0, top: Int = 0, right: Int = 0, bottom: Int = 0) {
        val insets = WindowInsets.Builder().setInsets(WindowInsets.Type.navigationBars(), Insets.of((left * d).toInt(), (top * d).toInt(), (right * d).toInt(), (bottom * d).toInt())).build()
        stage.onApplyWindowInsets(insets)
        pass(0)
    }

    private fun arrange(animate: Boolean = false, change: Settings.() -> Unit) {
        settings.change()
        stage.arrange(animate)
        pass(if (animate) 400 else 0)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun picture(name: String) {
        pass(30)
        val root = window
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val at = IntArray(2).also(root::getLocationInWindow)
        PixelCopy.request(activity.window, Rect(at[0], at[1], at[0] + root.width, at[1] + root.height), bitmap, {}, Handler(Looper.getMainLooper()))
        pass(30)
        File("build/pictures").mkdirs()
        File("build/pictures/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Un dedo sobre la ventana entera, en sus coordenadas, como llegan de verdad. */
    private fun touch(action: Int, x: Float, y: Float): Boolean {
        val now = SystemClock.uptimeMillis()
        val e = MotionEvent.obtain(now, now, action, x, y, 0)
        return window.dispatchTouchEvent(e).also { e.recycle() }
    }

    private fun tap(x: Float, y: Float) { touch(MotionEvent.ACTION_DOWN, x, y); pass(20); touch(MotionEvent.ACTION_UP, x, y); pass(80) }

    private fun drag(from: Pair<Float, Float>, dx: Float, dy: Float, steps: Int = 6, release: Boolean = true, each: (Int) -> Unit = {}) {
        touch(MotionEvent.ACTION_DOWN, from.first, from.second); pass(16)
        for (i in 1..steps) { touch(MotionEvent.ACTION_MOVE, from.first + dx * d * i / steps, from.second + dy * d * i / steps); pass(16); each(i) }
        finger = from.first + dx * d to from.second + dy * d
        if (release) letGo()
    }

    private var finger = 0f to 0f
    private fun letGo() { touch(MotionEvent.ACTION_UP, finger.first, finger.second); pass(400) }

    private fun View.box() = Rect().also { r -> val at = IntArray(2); getLocationInWindow(at); val o = IntArray(2); window.getLocationInWindow(o); r.set(at[0] - o[0], at[1] - o[1], at[0] - o[0] + width, at[1] - o[1] + height) }
    private fun View.center() = box().let { it.exactCenterX() to it.exactCenterY() }

    private fun find(label: Int, root: View = stage): View {
        val text = activity.getString(label)
        fun look(v: View): View? = if (v.contentDescription == text && v.width > 0) v else (v as? android.view.ViewGroup)?.let { g -> (g.childCount - 1 downTo 0).firstNotNullOfOrNull { look(g.getChildAt(it)) } }
        return look(root) ?: error("No está «$text»")
    }
    private fun has(label: Int) = runCatching { find(label) }.isSuccess
    private fun press(label: Int) { find(label).center().let { tap(it.first, it.second) }; pass(400) }

    private fun type(text: String) = text.forEach { c ->
        val key = deck.keys.painter.keys.first { it.key.id == if (c == ' ') "space" else c.toString() }
        val box = deck.keys.box()
        tap(box.left + key.cx, box.top + key.cy)
    }

    private fun dp(px: Number) = px.toFloat() / d

    private class Slab(activity: Activity, color: Int, override val coversStrip: Boolean) : Panel {
        override val view = View(activity).apply { setBackgroundColor(color) }
    }

    /** Una barra como la de traducir. */
    private fun slabBar(high: Int = 56) = object : View(activity) {
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (high * d).toInt())
    }.apply { setBackgroundColor(0xFF88AA88.toInt()) }

    private fun near(expected: Number, actual: Number, slack: Float = 1.5f, what: String = "") = assertEquals(what, expected.toFloat(), actual.toFloat(), slack)

    // --- Una mano ------------------------------------------------------------------------------

    private fun checkOneHand() {
        for (percent in listOf(80, 100, 130)) {
            arrange { height = percent; hand = Hand.BOTH }
            val row = deck.keys.painter.unitY
            val high = deck.height
            for (side in listOf(Hand.LEFT, Hand.RIGHT)) for (width in listOf(60, 82, 92)) {
                arrange { hand = side; handWidth = width }
                val body = deck.keys.box()
                val what = "$percent % $side $width"
                near(row, deck.keys.painter.unitY, 0.01f, what)
                assertEquals(what, high, deck.height)
                assertEquals(what, window.width, deck.width)
                near(window.width * width / 100f, body.width(), 1f, what)
                if (side == Hand.LEFT) assertEquals(what, 0, body.left) else near(window.width, body.right, 1f, what)
                assertEquals(what, body.left to body.right, deck.strip.box().let { it.left to it.right })
                // Los tres botones, dentro del hueco y sin pisarse.
                val swap = if (side == Hand.LEFT) R.string.deck_to_right else R.string.deck_to_left
                val buttons = listOf(R.string.deck_full, swap, R.string.deck_resize).map { find(it).box() }
                for (b in buttons) assertTrue("$what $b $body", if (side == Hand.LEFT) b.left >= body.right else b.right <= body.left)
                for ((a, b) in buttons.zipWithNext()) assertTrue("$what $a $b", b.top >= a.bottom - 1)
            }
        }
    }

    @Test fun `a una mano las teclas se estrechan pero las filas miden lo mismo`() {
        checkOneHand()
        // A los lados, los botones van a la altura de la primera fila y de la última.
        arrange { height = 100; hand = Hand.RIGHT; handWidth = 82 }
        val keys = deck.keys.box()
        near(keys.top + deck.keys.painter.unitY / 2, find(R.string.deck_full).center().second)
        near(keys.exactCenterY(), find(R.string.deck_to_left).center().second)
        near(keys.bottom - deck.keys.painter.unitY / 2, find(R.string.deck_resize).center().second)
    }

    @Test @Config(qualifiers = LAND) fun `a una mano tambien en apaisado`() = checkOneHand()

    @Test fun `la barra de traducir y los paneles se encogen con las teclas`() {
        val before = deck.height
        deck.bar = slabBar()
        arrange { hand = Hand.RIGHT }
        assertEquals(before + (56 * d).toInt(), deck.height)
        val body = deck.keys.box()
        assertEquals(Rect(body.left, deck.box().top, body.right, deck.strip.box().top), deck.bar!!.box())
        for (covers in listOf(true, false)) {
            val slab = Slab(activity, Color.RED, covers)
            deck.panel = slab
            pass(20)
            assertEquals(before + (56 * d).toInt(), deck.height)
            assertEquals(Rect(body.left, if (covers) deck.strip.box().top else body.top, body.right, body.bottom), slab.view.box())
        }
        arrange { floating = true }
        val card = deck.box()
        assertEquals(card.left to card.right, deck.panel!!.view.box().let { it.left to it.right })
        assertEquals(card.width(), deck.bar!!.width)
        deck.panel = null
        pass(20)
        assertEquals(View.VISIBLE, deck.keys.visibility)
    }

    @Test fun `los botones del hueco`() {
        arrange { hand = Hand.LEFT }
        press(R.string.deck_to_right)
        assertEquals(Hand.RIGHT, settings.hand)
        near(window.width, deck.keys.box().right)
        press(R.string.deck_to_left)
        assertEquals(Hand.LEFT, settings.hand)
        assertEquals(0, deck.keys.box().left)
        press(R.string.deck_full)
        assertEquals(Hand.BOTH, settings.hand)
        assertEquals(window.width, deck.keys.width)
        assertFalse(has(R.string.deck_full))
        // Desde la tira se vuelve a la última mano.
        assertEquals(Hand.LEFT, settings.lastHand)
    }

    @Test fun `la transicion es corta y no pasa de largo`() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        settings.hand = Hand.RIGHT
        stage.arrange(true)
        // Los ajustes avisan de cada cambio: repetirlo no debe empezar otra vez.
        val widths = ArrayList<Int>()
        repeat(20) { pass(16); stage.arrange(true); widths += deck.keys.width }
        assertEquals(widths.sortedDescending(), widths)
        assertTrue("$widths", widths.toSet().size > 5)
        near(window.width * 0.82f, widths.last(), 1f)
        assertTrue("pegado al borde todo el rato", deck.keys.box().right == window.width)
    }

    // --- Escribir ------------------------------------------------------------------------------

    private fun checkTyping(what: String) {
        field.text = ""; field.cursor = 0
        controller.start(FieldTraits(suggest = false, correct = false, learn = false), 0, false, Page.LETTERS, EnterAction.NEW_LINE)
        pass(0)
        type("qpaz mñ")
        assertEquals(what, "qpaz mñ", field.text)
    }

    private fun everywhere(check: (String) -> Unit) {
        for (percent in listOf(80, 130)) {
            settings.height = percent
            for (side in Hand.entries) { arrange { floating = false; hand = side }; check("$percent $side") }
            for (width in listOf(60, 96)) { arrange { floating = true; floatWidth = width }; check("$percent flotante $width") }
            for ((x, y) in listOf(0f to 0f, 1f to 1f)) { arrange { setFloatAt(false, x, y); setFloatAt(true, x, y) }; check("$percent flotante en $x $y") }
        }
    }

    @Test fun `cada toque cae en su tecla en todos los modos`() = everywhere(::checkTyping)

    @Test @Config(qualifiers = LAND) fun `cada toque cae en su tecla en apaisado`() = everywhere(::checkTyping)

    @Test fun `tocar el hueco no escribe`() {
        arrange { hand = Hand.RIGHT }
        val keys = deck.keys.box()
        tap(4f, keys.top + 0.25f * keys.height())
        tap(keys.left - 6f, keys.top + 0.3f * keys.height())
        assertEquals("", field.text)
    }

    // --- Cambiar tamaño ------------------------------------------------------------------------

    @Test fun `el borde de arriba sigue al dedo y al soltar se guarda`() {
        stage.resizing = true
        pass(20)
        val top = deck.box().top
        val keys = deck.keys.height
        val app = stage.contentTop
        assertEquals(top, app)
        drag(find(R.string.deck_edge_top).center(), 0f, -40f, release = false) { i ->
            near(top - 40f * d * i / 6, deck.box().top, 2f, "paso $i")
            assertEquals("la app no se rehace mientras se arrastra", app, stage.contentTop)
            assertEquals(100, settings.height)
        }
        letGo()
        near((keys + 40 * d) / keys * 100, settings.height, 1f)
        near(top - 40f * d, stage.contentTop, 6f)
        assertEquals(deck.box().top, stage.contentTop)
        // Los topes.
        drag(find(R.string.deck_edge_top).center(), 0f, -300f)
        assertEquals(130, settings.height)
        near(keys * 1.3f, deck.keys.height, 2f)
        drag(find(R.string.deck_edge_top).center(), 0f, 300f)
        assertEquals(80, settings.height)
        near(keys * 0.8f, deck.keys.height, 2f)
    }

    @Test fun `subirlo del borde`() {
        stage.resizing = true
        pass(20)
        val bottom = deck.keys.box().bottom
        val high = deck.height
        drag(find(R.string.deck_edge_bottom).center(), 0f, -30f)
        near(30, settings.lift, 1f)
        near(bottom - 30 * d, deck.keys.box().bottom, 2f)
        near(high + 30 * d, deck.height, 2f)
        drag(find(R.string.deck_move).center(), 0f, -200f)
        assertEquals(Settings.MAX_LIFT, settings.lift)
        drag(find(R.string.deck_move).center(), 0f, 500f)
        assertEquals(0, settings.lift)
        assertEquals(high, deck.height)
        assertEquals(100, settings.height)
        assertEquals(Hand.BOTH, settings.hand)
    }

    @Test fun `tirar de un lado lo pasa a una mano`() {
        stage.resizing = true
        pass(20)
        // El borde derecho hacia dentro: se queda pegado a la izquierda.
        val right = window.width
        drag(find(R.string.deck_edge_right).center(), -100f, 0f, release = false) { i -> near(right - 100 * d * i / 6, deck.keys.box().right, 2f) }
        assertEquals(Hand.BOTH, settings.hand)
        letGo()
        assertEquals(Hand.LEFT, settings.hand)
        near(311 / 411f * 100, settings.handWidth, 1f)
        assertEquals(0, deck.keys.box().left)
        // Del lado pegado al borde ya no se tira.
        assertFalse(has(R.string.deck_edge_left))
        // Y el botón del centro lo cambia de lado.
        drag(find(R.string.deck_move).center(), 90f, 0f)
        assertEquals(Hand.RIGHT, settings.hand)
        near(window.width, deck.keys.box().right)
        // Casi hasta el borde es el ancho completo; mucho menos del mínimo, el mínimo.
        drag(find(R.string.deck_edge_left).center(), 300f, 0f)
        assertEquals(60, settings.handWidth)
        drag(find(R.string.deck_edge_left).center(), -162f, 0f)
        assertEquals(Hand.BOTH, settings.hand)
        assertEquals(window.width, deck.keys.width)
    }

    @Test fun `restablecer y listo`() {
        arrange { height = 120; lift = 40; hand = Hand.RIGHT; handWidth = 70 }
        press(R.string.deck_resize)
        assertTrue(stage.resizing)
        assertTrue(stage.tall)
        press(R.string.deck_reset)
        assertEquals(listOf(100, 0, 82), listOf(settings.height, settings.lift, settings.handWidth))
        assertEquals("sigue a una mano, como estaba", Hand.RIGHT, settings.hand)
        near(window.width * 0.82f, deck.keys.width)
        press(R.string.deck_done)
        assertFalse(stage.resizing)
        assertFalse(stage.tall)
        assertEquals(deck.height, stage.height)
        // Si se hizo de una mano arrastrando, restablecer lo deja a todo lo ancho.
        arrange { hand = Hand.BOTH }
        stage.resizing = true
        pass(20)
        drag(find(R.string.deck_edge_left).center(), 90f, 0f)
        assertEquals(Hand.RIGHT, settings.hand)
        press(R.string.deck_reset)
        assertEquals(Hand.BOTH, settings.hand)
    }

    @Test fun `con el marco puesto no se escribe`() {
        stage.resizing = true
        pass(20)
        val keys = deck.keys.box()
        for (key in deck.keys.painter.keys) {
            val x = keys.left + key.cx; val y = keys.top + key.cy
            if (listOf(R.string.deck_reset, R.string.deck_done).none { find(it).box().contains(x.toInt(), y.toInt()) }) tap(x, y)
        }
        assertEquals("", field.text)
        assertTrue(stage.resizing)
    }

    @Test fun `cerrar a medio arrastrar guarda lo que se ve`() {
        stage.resizing = true
        pass(20)
        drag(find(R.string.deck_edge_top).center(), 0f, -30f, release = false)
        val high = deck.keys.height
        stage.resizing = false
        pass(400)
        assertTrue(settings.height > 105)
        near(high, deck.keys.height, 5f)
        assertFalse(deck.keys.moving)
    }

    @Test fun `con dos dedos en el tirador manda el primero`() {
        stage.resizing = true
        pass(20)
        val (x, y) = find(R.string.deck_edge_top).center()
        fun event(action: Int, vararg points: Pair<Int, Pair<Float, Float>>) {
            val now = SystemClock.uptimeMillis()
            val e = MotionEvent.obtain(
                now, now, action, points.size,
                points.map { (id, _) -> MotionEvent.PointerProperties().also { it.id = id } }.toTypedArray(),
                points.map { (_, p) -> MotionEvent.PointerCoords().also { it.x = p.first; it.y = p.second } }.toTypedArray(), 0, 0, 1f, 1f, 0, 0, 0, 0,
            )
            window.dispatchTouchEvent(e); e.recycle(); pass(16)
        }
        event(MotionEvent.ACTION_DOWN, 0 to (x to y))
        event(MotionEvent.ACTION_MOVE, 0 to (x to y - 20 * d))
        val up = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        event(MotionEvent.ACTION_POINTER_DOWN or up, 0 to (x to y - 20 * d), 1 to (x + 20 * d to y - 20 * d))
        val high = deck.keys.height
        event(MotionEvent.ACTION_POINTER_UP, 0 to (x to y - 20 * d), 1 to (x + 20 * d to y - 20 * d))
        event(MotionEvent.ACTION_MOVE, 1 to (x + 20 * d to y - 80 * d))
        event(MotionEvent.ACTION_UP, 1 to (x + 20 * d to y - 80 * d))
        pass(400)
        near(high, deck.keys.height, 5f)
    }

    // --- Flotante ------------------------------------------------------------------------------

    @Test fun `flotando es mas pequeno y la app no se entera`() {
        val row = deck.keys.painter.unitY
        arrange(true) { floating = true }
        val card = deck.box()
        near(window.width * 0.78f, card.width(), 2f)
        near(row * 0.78f, deck.keys.painter.unitY, 1.5f)
        assertEquals(window.height, stage.height)
        assertEquals("la app ocupa todo", stage.height, stage.contentTop)
        assertEquals("solo se toca el teclado", card, stage.keyboard)
        assertEquals(1f, deck.alpha, 0f)
        // Fuera del teclado no lo recoge nadie: ni la vista del teclado ni el velo.
        assertFalse(stage.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, card.exactCenterX(), card.top - 8f, 0)))
        assertFalse(stage.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, card.left - 8f, card.exactCenterY(), 0)))
        assertEquals("ya no manda la mano", 0, deck.keys.box().left - card.left)
    }

    @Test fun `el flotante se arrastra se queda dentro y recuerda su sitio`() {
        arrange { floating = true }
        margins(left = 10, top = 30, right = 20, bottom = 48)
        val card = deck.box()
        drag(find(R.string.deck_move).center(), -20f, -100f, release = false) { i ->
            near(card.left - 20 * d * i / 6, deck.box().left); near(card.top - 100 * d * i / 6, deck.box().top)
        }
        letGo()
        val moved = deck.box()
        near(card.left - 20 * d, moved.left); near(card.top - 100 * d, moved.top)
        assertEquals(moved, stage.keyboard)
        build()
        margins(left = 10, top = 30, right = 20, bottom = 48)
        near(moved.left, deck.box().left); near(moved.top, deck.box().top)
        // En las esquinas, dentro de los márgenes del sistema.
        drag(find(R.string.deck_move).center(), -900f, -900f)
        near(10 * d, deck.box().left); near(30 * d, deck.box().top)
        drag(find(R.string.deck_move).center(), 900f, 100f)
        near(window.width - 20 * d, deck.box().right)
        assertTrue(settings.floating)
        // Al abrirse la barra de traducir crece sin salirse.
        settings.setFloatAt(false, 1f, 1f)
        deck.bar = slabBar(90)
        pass(20)
        near(window.height - 48 * d, deck.box().bottom)
        // Y cada postura tiene su sitio.
        assertEquals(0.5f, settings.floatAt(true).x, 0f)
    }

    @Test fun `empujarlo contra el borde de abajo lo ancla`() {
        arrange { floating = true }
        val room = dp(window.height - 24 * d - deck.box().bottom)
        // Hasta el borde, no: se puede dejar pegado abajo sin anclarlo.
        drag(find(R.string.deck_move).center(), 0f, room + 3)
        assertTrue(settings.floating)
        near(window.height - 24 * d, deck.box().bottom)
        // Si se vuelve atrás antes de soltar, tampoco.
        drag(find(R.string.deck_move).center(), 0f, 30f, release = false)
        assertTrue(deck.grip.docking)
        picture("deck-flotante-anclar")
        touch(MotionEvent.ACTION_MOVE, window.width / 2f, window.height - 300 * d)
        assertFalse(deck.grip.docking)
        touch(MotionEvent.ACTION_UP, window.width / 2f, window.height - 300 * d); pass(400)
        assertTrue(settings.floating)
        drag(find(R.string.deck_move).center(), 0f, 400f)
        assertFalse(settings.floating)
        assertFalse(stage.tall)
        assertEquals(window.width, deck.keys.width)
        assertEquals(window.height, deck.box().bottom)
        checkTyping("anclado")
    }

    @Test fun `anclar con el boton vuelve a como estaba`() {
        arrange { hand = Hand.LEFT; lift = 20 }
        val before = deck.keys.box()
        arrange(true) { floating = true }
        press(R.string.deck_dock)
        assertFalse(settings.floating)
        assertEquals(before, deck.keys.box())
        assertFalse(has(R.string.deck_dock))
        assertEquals(1f, deck.scaleX, 0f)
    }

    @Test fun `la esquina estira el flotante`() {
        arrange { floating = true; setFloatAt(false, 0.2f, 0.3f) }
        val card = deck.box()
        // Por donde ella puede ir, la esquina va bajo el dedo.
        val dy = 40f * deck.keys.height / card.width()
        drag(find(R.string.deck_stretch).center(), 40f, dy, release = false) { i ->
            assertEquals(card.left to card.top, deck.box().let { it.left to it.top })
            near(card.right + 40 * d * i / 6, deck.box().right, 2f)
            near(card.bottom + dy * d * i / 6, deck.box().bottom, 4f)
        }
        letGo()
        near(card.width() + 40 * d, deck.width, 3 * d)
        near(78 + 40 / 4.11f, settings.floatWidth, 1f)
        near(card.left, deck.box().left, 2 * d)
        drag(find(R.string.deck_stretch).center(), 300f, 300f)
        assertEquals(96, settings.floatWidth)
        assertTrue(deck.box().right <= window.width)
        drag(find(R.string.deck_stretch).center(), -400f, -400f)
        assertEquals(60, settings.floatWidth)
        checkTyping("al mínimo")
    }

    @Test fun `el marco tambien sirve flotando`() {
        arrange { floating = true; setFloatAt(false, 0.5f, 0.5f) }
        stage.resizing = true
        pass(20)
        val card = deck.box()
        drag(find(R.string.deck_edge_top).center(), 0f, -30f)
        assertTrue(settings.height > 110)
        near(card.bottom, deck.box().bottom, 6f)
        near(card.top - 30 * d, deck.box().top, 6f)
        val wide = deck.box()
        drag(find(R.string.deck_edge_left).center(), -20f, 0f)
        near(wide.right, deck.box().right, 8f)
        near(wide.left - 20 * d, deck.box().left, 8f)
        drag(find(R.string.deck_move).center(), 0f, 900f)
        assertTrue("desde el marco no se ancla", settings.floating)
        near(window.height - 24 * d, deck.box().bottom)
        press(R.string.deck_reset)
        assertEquals(100 to 78, settings.height to settings.floatWidth)
        press(R.string.deck_done)
        assertTrue(stage.tall)
    }

    /** Lo que se dibuja al pulsar no se sale del rectángulo que se puede tocar. */
    @Test fun `los globos caben en la region que se toca`() {
        arrange { floating = true; height = 80; setFloatAt(false, 0.5f, 0.5f) }
        fun shot(): Bitmap {
            val bitmap = Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888)
            window.draw(android.graphics.Canvas(bitmap))
            return bitmap
        }
        val calm = shot()
        // Lo que sí se sale es la sombra del globo, y solo aquí: en el móvil la recorta la esquina.
        val card = deck.box().apply { inset((-5 * d).toInt(), (-5 * d).toInt()) }
        for (id in listOf("q", "e", "p")) {
            val key = deck.keys.painter.keys.first { it.key.id == id }
            val box = deck.keys.box()
            touch(MotionEvent.ACTION_DOWN, box.left + key.cx, box.top + key.cy)
            for (wait in listOf(20L, 400L)) {
                pass(wait)
                val now = shot()
                var changed = 0
                for (y in 0 until window.height step 3) for (x in 0 until window.width step 3) if (now.getPixel(x, y) != calm.getPixel(x, y)) {
                    assertTrue("$id se sale por $x, $y de $card", card.contains(x, y))
                    changed++
                }
                assertTrue(changed > 100)
            }
            touch(MotionEvent.ACTION_CANCEL, 0f, 0f); pass(20)
        }
    }

    // --- Apaisado y casos extremos -------------------------------------------------------------

    @Test @Config(qualifiers = LAND) fun `en apaisado con todo al maximo aun se ve la app`() {
        arrange { numberRow = true; height = 130; lift = 80 }
        deck.bar = slabBar(90)
        controller.settingsChanged(0)
        pass(20)
        assertTrue("${deck.height} de ${window.height}", deck.height <= window.height * 0.87f)
        assertTrue(dp(deck.keys.painter.unitY) > 24)
        assertEquals("primero se pierde el aire de abajo", deck.keys.box().bottom + (26 * d).toInt(), deck.box().bottom)
        checkTyping("al máximo")
        // Sin sitio para crecer, tirar hacia arriba no apunta un alto que no se ve.
        stage.resizing = true
        pass(20)
        val high = deck.keys.height
        drag(find(R.string.deck_edge_top).center(), 0f, -60f)
        near(high, deck.keys.height, 4f)
        assertTrue("${settings.height}", settings.height < 130)
        stage.resizing = false
        // Flotando también cabe entero.
        arrange { floating = true }
        assertTrue(deck.box().top >= 0 && deck.box().bottom <= window.height)
        checkTyping("flotando al máximo")
    }

    @Test @Config(qualifiers = LAND) fun `la camara y la barra lateral no tapan teclas`() {
        margins(left = 40, right = 48)
        near(40 * d, deck.keys.box().left); near(window.width - 48 * d, deck.keys.box().right)
        assertEquals("el fondo sí llega al borde", window.width, deck.width)
        val row = deck.keys.painter.unitY
        arrange { hand = Hand.RIGHT }
        near(window.width - 48 * d, deck.keys.box().right)
        near(row, deck.keys.painter.unitY, 0.01f)
        near(100, dp(find(R.string.deck_full).center().first), 1f)
        arrange { floating = true; setFloatAt(true, 0f, 1f) }
        near(40 * d, deck.box().left)
        near(411 * 0.78f, dp(deck.width), 1.5f)
    }

    // --- Aviso del tamaño de las teclas --------------------------------------------------------

    @Test fun `el tamano de las teclas solo se dice cuando esta quieto`() {
        assertEquals(1, sizes.size)
        near(40.7f, sizes[0].first, 0.1f); near(62.9f, sizes[0].second, 0.2f)
        arrange(true) { hand = Hand.RIGHT }
        assertEquals("$sizes", 2, sizes.size)
        near(sizes[0].first * 0.82f, sizes[1].first, 0.2f); near(sizes[0].second, sizes[1].second, 0.05f)
        // De un lado a otro no cambia; el teclado numérico no aprende.
        arrange(true) { hand = Hand.LEFT }
        controller.start(FieldTraits(), 0, false, Page.NUMBERS, EnterAction.NEW_LINE); pass(20)
        controller.showLetters(); pass(20)
        assertEquals("$sizes", 2, sizes.size)
        stage.resizing = true
        pass(20)
        drag(find(R.string.deck_edge_top).center(), 0f, -40f, release = false) { assertEquals("$sizes", 2, sizes.size) }
        letGo()
        assertEquals("$sizes", 3, sizes.size)
        near(62.86f * settings.height / 100, sizes[2].second, 0.3f)
        stage.resizing = false
        arrange(true) { floating = true }
        assertEquals("$sizes", 4, sizes.size)
        near(deck.keys.painter.unitX / d, sizes[3].first, 0.01f)
        near(deck.keys.painter.unitY / d, sizes[3].second, 0.01f)
        // La fila de números achata las demás.
        settings.numberRow = true
        controller.settingsChanged(0); pass(20)
        assertEquals("$sizes", 5, sizes.size)
        near(sizes[3].second * 0.86f, sizes[4].second, 0.2f)
    }

    // --- Capturas ------------------------------------------------------------------------------

    private fun pictures(theme: Theme, end: String) {
        build(theme)
        arrange { hand = Hand.RIGHT }; picture("deck-mano-derecha$end")
        arrange { hand = Hand.LEFT; height = 80 }; deck.bar = slabBar(); picture("deck-mano-izquierda-traducir$end")
        deck.panel = Slab(activity, 0xFF9999CC.toInt(), true); picture("deck-mano-panel$end")
        deck.panel = null; deck.bar = null
        arrange { height = 100; hand = Hand.BOTH }
        stage.resizing = true; picture("deck-tamano$end")
        arrange { hand = Hand.RIGHT; lift = 30 }; picture("deck-tamano-mano$end")
        stage.resizing = false
        arrange { floating = true }; picture("deck-flotante$end")
        stage.resizing = true; picture("deck-flotante-tamano$end")
        stage.resizing = false
    }

    @Test fun capturas() { pictures(Theme.LIGHT, ""); arrange { settings.prefs.edit().clear().commit() }; settings.wallpaper = false; pictures(Theme.DARK, "-oscuro") }

    @Test @Config(qualifiers = LAND) fun `capturas en apaisado`() = pictures(Theme.DARK, "-apaisado")

    private companion object { const val LAND = "es-w891dp-h411dp-land-420dpi" }
}
