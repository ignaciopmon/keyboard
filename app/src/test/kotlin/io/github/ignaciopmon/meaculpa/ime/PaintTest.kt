package io.github.ignaciopmon.meaculpa.ime

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import io.github.ignaciopmon.meaculpa.core.FakeField
import io.github.ignaciopmon.meaculpa.core.FieldTraits
import io.github.ignaciopmon.meaculpa.core.Geometry
import io.github.ignaciopmon.meaculpa.core.KeyFit
import io.github.ignaciopmon.meaculpa.core.Layouts
import io.github.ignaciopmon.meaculpa.core.Page
import io.github.ignaciopmon.meaculpa.core.Suggestions
import org.junit.After
import org.junit.Assert.assertEquals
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
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/**
 * Lo que cuesta cada toque en pantalla: cuántas vistas hay que volver a dibujar en cada fotograma, con
 * cuántas órdenes, cuánto se asigna y cuánta CPU se va. Con el mismo reparto que hace Android con
 * aceleración: solo se vuelve a grabar la vista que ha pedido repintarse.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-w411dp-h891dp-port-420dpi")
class PaintTest : KeyboardController.Host {
    private lateinit var activity: Activity
    private lateinit var brain: Brain
    private lateinit var deck: KeyboardDeck
    private lateinit var controller: KeyboardController
    private val field = FakeField()
    private val fingers = Fingers { deck.keys }

    override fun openEmoji() = Unit
    override fun switchKeyboard() = Unit
    override fun moveCursor(by: Int) = Unit

    @Before fun prepare() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(8))
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        brain = Brain.get(activity)
        val deadline = System.currentTimeMillis() + 20_000
        while (brain.sources.isEmpty() && System.currentTimeMillis() < deadline) { Thread.sleep(20); shadowOf(Looper.getMainLooper()).idle() }
        reset()
        GlideEngine.current = FakeGlide("casa", "murciélago")
        build()
    }

    @After fun close() {
        controller.dispose()
        GlideEngine.current = GlideEngine()
        reset()
    }

    private fun reset() {
        brain.settings.prefs.edit().clear().commit()
        brain.settings.languages = setOf("es")
        brain.forget()
        brain.clearPersonal()
    }

    private fun build() {
        deck = KeyboardDeck(activity, Palettes.of(activity, Theme.LIGHT, false))
        deck.strip.shortcuts = brain.settings.shortcuts.take(Settings.STRIP_SIZE)
        controller = KeyboardController(activity, brain, field, this)
        controller.view = deck.keys
        controller.strip = deck.strip
        activity.setContentView(deck, ViewGroup.LayoutParams(-1, -2))
        controller.start(FieldTraits(), field.cursor, false, Page.LETTERS, EnterAction.NEW_LINE)
        fingers.pass(600)
        frame()
        fingers.pass(600)
        frame()
    }

    // --- Medir ---------------------------------------------------------------------------------------

    /** Cuenta lo que se manda dibujar, sin pintarlo. */
    private class Counter(width: Int, height: Int) : Canvas(Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)) {
        var shapes = 0
        var paths = 0
        var texts = 0
        var layers = 0
        /** Los textos de la última vista, y lo más transparente que se ha pintado algo. */
        val said = StringBuilder()
        var faintest = 255

        override fun drawPath(path: Path, paint: Paint) { paths++ }
        override fun drawRoundRect(rect: RectF, rx: Float, ry: Float, paint: Paint) { shapes++ }
        override fun drawRoundRect(l: Float, t: Float, r: Float, b: Float, rx: Float, ry: Float, paint: Paint) { shapes++ }
        override fun drawCircle(cx: Float, cy: Float, radius: Float, paint: Paint) { shapes++ }
        override fun drawLine(x0: Float, y0: Float, x1: Float, y1: Float, paint: Paint) { shapes++ }
        override fun drawVertices(
            mode: VertexMode, count: Int, verts: FloatArray, vertOffset: Int, texs: FloatArray?, texOffset: Int, colors: IntArray?, colorOffset: Int,
            indices: ShortArray?, indexOffset: Int, indexCount: Int, paint: Paint,
        ) { shapes++ }
        override fun drawText(text: String, x: Float, y: Float, paint: Paint) { texts++; said.append(text) }
        override fun saveLayer(l: Float, t: Float, r: Float, b: Float, paint: Paint?): Int { layers++; return save() }
        override fun saveLayerAlpha(l: Float, t: Float, r: Float, b: Float, alpha: Int): Int { layers++; faintest = minOf(faintest, alpha); return save() }
    }

    private fun views(root: View): Sequence<View> =
        sequenceOf(root) + if (root is ViewGroup) (0 until root.childCount).asSequence().flatMap { views(root.getChildAt(it)) } else emptySequence()

    private val flags by lazy { View::class.java.getDeclaredField("mPrivateFlags").apply { isAccessible = true } }
    private val draw by lazy { View::class.java.getDeclaredMethod("onDraw", Canvas::class.java).apply { isAccessible = true } }
    private val record by lazy { View::class.java.getDeclaredMethod("updateDisplayListIfDirty").apply { isAccessible = true } }
    private infix fun View.has(flag: Int) = flags.getInt(this) and flag != 0

    // Los contadores de la máquina virtual, por reflexión: android.jar no los trae.
    private val threads = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
    private val cpu = Class.forName("java.lang.management.ThreadMXBean").getMethod("getCurrentThreadCpuTime")
    private val heap = Class.forName("com.sun.management.ThreadMXBean").getMethod("getThreadAllocatedBytes", Long::class.java)
    private fun nanos() = cpu.invoke(threads) as Long
    private fun bytes() = heap.invoke(threads, Thread.currentThread().id) as Long

    /** Un fotograma: graba otra vez las vistas que lo han pedido, a cuenta de [bill]. */
    private fun frame(bill: Bill? = null) {
        val root = deck.parent as View
        if (root has CACHE_VALID) return
        var paints = false
        if (bill != null) {
            val again = views(deck).filter { it has INVALIDATED && it.visibility == View.VISIBLE && it.width > 0 }.toList()
            val counter = Counter(deck.width, deck.height)
            for (view in again) {
                counter.said.clear()
                draw.invoke(view, counter)
                bill.said[view] = counter.said.toString()
            }
            bill.add(counter, again)
            paints = again.isNotEmpty()
        }
        bill?.meter(paints) { record.invoke(root) } ?: record.invoke(root)
    }

    private inner class Bill(private val name: String) {
        var frames = 0
        /** Veces que se ha repintado cada vista. */
        val again = LinkedHashMap<String, Int>()
        /** Lo que pone en cada una la última vez que se pintó, que es lo que se ve. */
        val said = HashMap<View, String>()
        var faintest = 255
        var paths = 0
        private var shapes = 0
        private var texts = 0
        private var layers = 0
        /** Órdenes del fotograma que más tiene. */
        var worst = 0
        private var bytes = 0L
        private var nanos = 0L
        /** De [nanos], lo que se va en grabar vistas; el resto son animaciones y el propio banco de pruebas. */
        private var painting = 0L

        fun add(counter: Counter, views: List<View>) {
            frames++
            for (view in views) again.merge(view.javaClass.name.substringAfterLast('.'), 1, Int::plus)
            paths += counter.paths; shapes += counter.shapes; texts += counter.texts; layers += counter.layers
            faintest = minOf(faintest, counter.faintest)
            worst = maxOf(worst, counter.paths + counter.shapes + counter.texts + counter.layers)
        }

        inline fun meter(paints: Boolean = false, work: () -> Unit) {
            val used = bytes()
            val since = nanos()
            work()
            val spent = nanos() - since
            nanos += spent
            if (paints) painting += spent
            bytes += bytes() - used
        }

        fun print(times: Int) {
            fun per(n: Number) = "%.1f".format(n.toDouble() / times)
            println(
                "$name | fotogramas ${per(frames)} | vistas ${again.entries.joinToString { "${it.key} ${per(it.value)}" }} | contornos ${per(paths)} | " +
                    "formas ${per(shapes)} | textos ${per(texts)} | capas ${per(layers)} | peor fotograma $worst | KB ${per(bytes / 1024)} | " +
                    "µs ${per(nanos / 1000)}, pintando ${per(painting / 1000)}",
            )
        }
    }

    /** Repite [times] veces [act], con un fotograma cada 8 ms, y hace la cuenta por vez. */
    private fun bill(name: String, times: Int, act: (frame: () -> Unit) -> Unit): Bill {
        val bill = Bill(name)
        repeat(times) {
            act {
                // Con lo que hagan las animaciones antes de pintar.
                bill.meter { fingers.pass(8) }
                frame(bill)
            }
        }
        bill.print(times)
        return bill
    }

    private fun settle(frames: Int = 80) = repeat(frames) { fingers.pass(8); frame() }

    /** Un toque de 60 ms y lo que tarda en apagarse, siempre en medio de una palabra. */
    private fun taps(name: String, times: Int) = bill(name, times) { frame ->
        fingers.press(fingers.at("aseo"[field.text.length % 4].toString()))
        repeat(8) { frame() }
        fingers.lift()
        repeat(60) { frame() }
    }

    // --- Lo que tiene que costar ---------------------------------------------------------------------

    @Test fun `un toque repinta su tecla, su globo y las palabras`() {
        fingers.tap("ca")
        settle()
        taps("calentar", 8)
        val bill = taps("tocar una tecla", 40)
        assertEquals(setOf("KeyboardView\$Glow", "KeyboardView\$Bubble", "StripView"), bill.again.keys)
        assertEquals("una vez cada una", listOf(40, 40), listOf("KeyboardView\$Glow", "KeyboardView\$Bubble").map { bill.again[it] })
        assertTrue("órdenes en el peor fotograma: ${bill.worst}", bill.worst < 20)
        assertEquals("contornos", 0, bill.paths)
    }

    @Test fun `escribir y aprender no repinta el teclado`() {
        val phrase = "la casa de al lado es de color verde y tiene un perro que ladra "
        for (c in phrase) { fingers.tap(c.toString(), hold = 60, gap = 40); frame() }
        settle()
        var at = 0
        // Los pulgares nunca caen justo en el centro: con cada palabra el teclado aprende y las teclas se mueven.
        val bill = bill("escribir una frase, por letra", 2 * phrase.length) { frame ->
            val c = phrase[at++ % phrase.length].toString()
            fingers.press(fingers.at(c, if (at % 2 == 0) 0.2f else -0.12f, 0.15f)); repeat(8) { frame() }
            fingers.lift(); repeat(6) { frame() }
        }
        assertEquals(phrase.repeat(3), field.text)
        assertNull("veces que se repinta entero", bill.again["KeyboardView"])
        assertTrue("órdenes en el peor fotograma: ${bill.worst}", bill.worst < 20)
    }

    @Test fun `mover el dedo sin cambiar nada no pinta nada`() {
        fingers.press(fingers.at("g"))
        settle()
        fingers.move(fingers.at("g", 0.05f)); settle(1)
        val bill = bill("mover el dedo sin cambiar nada", 40) { frame ->
            fingers.move(fingers.at("g", 0.1f)); frame()
            fingers.move(fingers.at("g", 0.05f)); frame()
        }
        assertEquals(0, bill.frames)
        fingers.cancel()
        settle()
        assertEquals(0, bill("quieto, un segundo", 1) { frame -> repeat(125) { frame() } }.frames)
    }

    @Test fun `deslizando solo se pinta el trazo`() {
        val path = "murcielago".map { fingers.at(it.toString()) }
        var bill: Bill? = null
        for (name in listOf("calentar", "deslizar, por fotograma")) {
            fingers.press(path[0])
            repeat(4) { for (p in path) fingers.move(p, speed = 40f) }
            settle(1)
            var at = 0
            bill = bill(name, 80) { frame ->
                fingers.move(path[at++ % path.size], speed = 125f)
                frame()
            }
            fingers.cancel()
            settle()
        }
        assertEquals(setOf("KeyboardView\$Marks"), bill!!.again.keys)
        assertTrue("órdenes en el peor fotograma: ${bill.worst}", bill.worst < 10)
    }

    // --- Lo que se tiene que ver ---------------------------------------------------------------------

    private fun lit() = (0 until deck.keys.childCount).map(deck.keys::getChildAt).filterIsInstance<Flash>().filter { it.lit }

    @Test fun `un toque muy corto se llega a ver`() {
        fingers.press(fingers.at("g"))
        fingers.pass(4)
        fingers.lift()
        fingers.pass(40)
        assertEquals("tecla y globo", 2, lit().count { it.alpha == 1f })
        settle(40)
        assertEquals(emptyList<Flash>(), lit())
    }

    @Test fun `tecleando deprisa no se quedan globos por el camino`() {
        for (c in "murcielago") {
            fingers.press(fingers.at(c.toString())); fingers.pass(30)
            fingers.lift(); fingers.pass(30)
            assertTrue("encendidas con «$c»: ${lit().size}", lit().size <= 6)
        }
        settle(40)
        assertEquals(emptyList<Flash>(), lit())
    }

    @Test fun `la tecla encendida pone lo que pone ahora, no lo de la ultima vez`() {
        bill("a, mayúsculas y otra vez a", 1) { frame ->
            fingers.tap("a"); repeat(60) { frame() }
            deck.keys.shift = Shift.LOCK
            repeat(2) { frame() }
            fingers.press(fingers.at("a")); frame()
        }.run {
            val glow = lit().single { it.javaClass.simpleName == "Glow" }
            assertEquals("A", said[glow]?.take(1))
        }
    }

    @Test fun `moldeada y con filas bajas, la tecla encendida cabe entera`() {
        deck.keys.painter.molded = true
        // Como con el móvil apaisado.
        deck.keys.heightPercent = 45f
        settle()
        val layout = Layouts.of(Page.LETTERS, false, true)
        // Con toques así las fronteras se van y se inclinan todo lo que pueden.
        val fits = Array(layout.keys.size) { KeyFit(0.4f, if (it % 2 == 0) 0.2f else -0.2f, KeyFit.SIGMA_X, KeyFit.SIGMA_Y) }
        deck.keys.setGeometry(Geometry(layout, fits), false)
        val shape = RectF()
        for (painted in deck.keys.painter.keys) {
            fingers.press(painted.cx to painted.cy)
            val glow = lit().first { it.on }
            painted.path.computeBounds(shape, true)
            val room = RectF(0f, 0f, glow.width.toFloat(), glow.height.toFloat()).apply { offset(glow.translationX, glow.translationY) }
            assertTrue("«${painted.key.id}» ocupa $shape y se enciende en $room", room.contains(shape))
            fingers.cancel()
            settle(40)
        }
    }

    @Test fun `lo que entra se ve desde el primer fotograma`() {
        val words = bill("de los accesos a las palabras", 1) { frame -> deck.strip.suggestions = Suggestions("ca", listOf("casa"), null); repeat(20) { frame() } }
        assertTrue("la tira empieza a ${words.faintest}", words.faintest in 50..200)
        val sheet = object : Panel { override val view = View(activity); override val coversStrip = true }
        for (to in listOf(sheet, null)) {
            deck.panel = to
            frame()
            assertTrue("${(to?.view ?: deck.keys).alpha}", (to?.view ?: deck.keys).alpha > 0.2f)
            settle(40)
            assertEquals(1f, (to?.view ?: deck.keys).alpha)
        }
        assertEquals(1f, deck.strip.alpha)
    }

    /** Lo que hay en la tira, de izquierda a derecha. */
    private fun words() = StripView::class.java.getDeclaredField("slots").apply { isAccessible = true }.get(deck.strip) as List<*>

    @Test fun `una palabra que sigue en la tira no cambia de lado`() {
        deck.strip.suggestions = Suggestions("murci", listOf("murciélago", "murciélagos"), null)
        assertEquals(listOf("murciélago", "murci", "murciélagos"), words())
        deck.strip.suggestions = Suggestions("murciel", listOf("murciélagos", "murciélago"), null)
        assertEquals(listOf("murciélago", "murciel", "murciélagos"), words())
        deck.strip.suggestions = Suggestions("murciela", listOf("murciélagos", "murcielagos"), null)
        assertEquals(listOf("murcielagos", "murciela", "murciélagos"), words())
        // Lo corregido manda: a la izquierda, siempre lo tecleado.
        deck.strip.suggestions = Suggestions("murcielago", listOf("murciélago", "murciélagos"), "murciélago")
        assertEquals(listOf("murcielago", "murciélago", "murciélagos"), words())
    }

    private companion object {
        const val INVALIDATED = 0x80000000.toInt()
        const val CACHE_VALID = 0x8000
    }
}
