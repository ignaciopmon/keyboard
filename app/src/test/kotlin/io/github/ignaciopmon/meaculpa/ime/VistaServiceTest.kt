package io.github.ignaciopmon.meaculpa.ime

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Rect
import android.inputmethodservice.InputMethodService
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.core.Key
import io.github.ignaciopmon.meaculpa.core.KeyKind
import io.github.ignaciopmon.meaculpa.core.Trail
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.time.Duration
import java.util.Random

/** Lo que se ve y dónde se toca, con el servicio de verdad: que cada tecla responda donde está y que no quede nada encendido ni viejo. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-rES-w411dp-h891dp-port-420dpi")
class VistaServiceTest {
    private inner class Field(type: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, ime: Int = 0, start: String = "") {
        val text: Editable = Editable.Factory.getInstance().newEditable(start).also { Selection.setSelection(it, start.length) }
        private val later = Handler(Looper.getMainLooper())
        private var depth = 0
        private var last = state()
        val info = EditorInfo().apply { inputType = type; imeOptions = ime; initialSelStart = start.length; initialSelEnd = start.length; setInitialSurroundingText(start) }
        private fun state() = listOf(Selection.getSelectionStart(text), Selection.getSelectionEnd(text), BaseInputConnection.getComposingSpanStart(text), BaseInputConnection.getComposingSpanEnd(text))
        val connection = object : BaseInputConnection(View(RuntimeEnvironment.getApplication()), true) {
            override fun getEditable() = text
            private fun run(change: () -> Boolean) = change().also { tell() }
            override fun beginBatchEdit(): Boolean { depth++; return true }
            override fun endBatchEdit(): Boolean { depth--; tell(); return depth > 0 }
            override fun commitText(t: CharSequence?, n: Int) = run { super.commitText(t, n) }
            override fun setComposingText(t: CharSequence?, n: Int) = run { super.setComposingText(t, n) }
            override fun setComposingRegion(a: Int, b: Int) = run { super.setComposingRegion(a, b) }
            override fun finishComposingText() = run { super.finishComposingText() }
            override fun deleteSurroundingText(a: Int, b: Int) = run { super.deleteSurroundingText(a, b) }
            override fun setSelection(a: Int, b: Int) = run { super.setSelection(a, b) }
        }
        private fun tell() {
            if (depth > 0) return
            val old = last
            val new = state()
            last = new
            if (new != old) later.postDelayed({ if (field === this) service.onUpdateSelection(old[0], old[1], new[0], new[1], new[2], new[3]) }, 25)
        }
    }

    private lateinit var service: MeaCulpaService
    private lateinit var method: InputMethodService.InputMethodImpl
    private lateinit var field: Field
    private lateinit var settings: Settings
    private lateinit var brain: Brain

    @Before fun open() {
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
        brain = Brain.get(RuntimeEnvironment.getApplication())
        val deadline = System.currentTimeMillis() + 20_000
        while (brain.sources.isEmpty() && System.currentTimeMillis() < deadline) { Thread.sleep(20); pass(1) }
        settings = brain.settings
        settings.prefs.edit().clear().commit()
        settings.vibrate = false
        brain.forget(); brain.clearPersonal()
        service = Robolectric.buildService(MeaCulpaService::class.java).create().get()
        method = service.onCreateInputMethodInterface() as InputMethodService.InputMethodImpl
        ReflectionHelpers.callInstanceMethod<Unit>(service.window, "setToken", ClassParameter.from(IBinder::class.java, Binder()))
        focus(Field())
    }

    @After fun close() { service.onDestroy(); GlideEngine.current = GlideEngine() }

    private fun focus(to: Field) {
        field = to
        method.startInput(to.connection, to.info)
        ReflectionHelpers.setField(InputMethodService.InputMethodImpl::class.java, method, "mSystemCallingShowSoftInput", true)
        method.showSoftInput(0, null)
        pass(50)
        assertTrue(service.isInputViewShown)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun views(root: View): Sequence<View> =
        sequenceOf(root) + if (root is ViewGroup) (0 until root.childCount).asSequence().flatMap { views(root.getChildAt(it)) } else emptySequence()
    private val decor get() = service.window.window!!.decorView
    private val stage get() = views(decor).filterIsInstance<DeckStage>().first()
    private val deck get() = stage.deck
    private val d get() = service.resources.displayMetrics.density
    private fun View.box() = IntArray(2).also(::getLocationInWindow).let { Rect(it[0], it[1], it[0] + width, it[1] + height) }
    private fun paint(id: String) = deck.keys.painter.keys.first { it.key.id == when (id) { " " -> "space"; "<" -> "backspace"; "|" -> "enter"; else -> id } }
    private fun at(id: String): Pair<Float, Float> = deck.keys.box().let { box -> paint(id).let { box.left + it.cx to box.top + it.cy } }

    // --- Dedos, por la ventana -----------------------------------------------------------------------
    private val down = LinkedHashMap<Int, Pair<Float, Float>>()
    private fun send(action: Int) {
        val ids = down.keys.toList()
        val p = Array(ids.size) { i -> MotionEvent.PointerProperties().also { it.id = ids[i]; it.toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val c = Array(ids.size) { i -> MotionEvent.PointerCoords().also { it.x = down.getValue(ids[i]).first; it.y = down.getValue(ids[i]).second; it.pressure = 1f; it.size = 1f } }
        val now = SystemClock.uptimeMillis()
        MotionEvent.obtain(now, now, action, ids.size, p, c, 0, 0, 1f, 1f, 0, 0, 0, 0).let { decor.dispatchTouchEvent(it); it.recycle() }
    }
    private fun code(action: Int, finger: Int) = action or (down.keys.indexOf(finger) shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
    private fun press(at: Pair<Float, Float>, finger: Int = 0) { val first = down.isEmpty(); down[finger] = at; send(if (first) MotionEvent.ACTION_DOWN else code(MotionEvent.ACTION_POINTER_DOWN, finger)) }
    private fun move(at: Pair<Float, Float>, finger: Int = 0) { down[finger] = at; send(MotionEvent.ACTION_MOVE) }
    private fun lift(finger: Int = 0) { send(if (down.size == 1) MotionEvent.ACTION_UP else code(MotionEvent.ACTION_POINTER_UP, finger)); down.remove(finger) }
    private fun cancel() { if (down.isNotEmpty()) send(MotionEvent.ACTION_CANCEL); down.clear() }
    private fun tap(at: Pair<Float, Float>) { press(at); pass(20); lift(); pass(40) }
    private fun type(text: String) { for (c in text) tap(at(c.toString())) }

    // --- Dónde se toca -----------------------------------------------------------------------------------

    private class Ear : KeyboardView.Listener {
        val heard = ArrayList<String>()
        override fun onChar(key: Key, text: String, x: Float, y: Float, direct: Boolean) { heard += key.id }
        override fun onBackspace(repeating: Boolean) { heard += "backspace" }
        override fun onDeleteWord() = Unit
        override fun onShift(shift: Shift) { heard += "shift" }
        override fun onKey(key: Key) { heard += key.id }
        override fun onEnterHeld() = Unit
        override fun onMoveCursor(by: Int) = Unit
        override fun onSwitchKeyboard() = Unit
        override fun onEmoji() = Unit
        override fun onGlideStart() = Unit
        override fun onGliding(trail: Trail) = Unit
        override fun onGlide(trail: Trail, short: Boolean) = false
        override fun onGlideCancel() = Unit
        override fun onSweep(words: Int) = Unit
        override fun onSweepDone() = Unit
    }

    /** Toca cada tecla de cada página por el centro, los lados y las esquinas, y debajo de la última fila. */
    private fun reach(name: String) {
        for (page in listOf("", "page", "more", "pad")) {
            if (page != "") tap(at(page))
            pass(300)
            val own = deck.keys.listener
            val ear = Ear()
            deck.keys.listener = ear
            val box = deck.keys.box()
            val last = deck.keys.painter.keys.maxOf { it.key.row }
            for (painted in deck.keys.painter.keys) {
                val b = painted.bounds
                val r = painted.round * 0.35f
                val spots = arrayListOf(
                    b.centerX() to b.centerY(), b.left + 1 to b.centerY(), b.right - 1 to b.centerY(), b.centerX() to b.top + 1, b.centerX() to b.bottom - 1,
                    b.left + r to b.top + r, b.right - r to b.bottom - r, b.left + r to b.bottom - r, b.right - r to b.top + r,
                )
                if (painted.key.row == last && !deck.floating) for (dp in listOf(0f, 5f, 14f)) spots += b.centerX() to box.height() + dp * d
                for ((x, y) in spots) {
                    ear.heard.clear()
                    tap(box.left + x to box.top + y)
                    pass(400)
                    assertEquals("$name, página «$page», «${painted.key.id}» en ${x - b.left}, ${y - b.top} de ${b.width()} × ${b.height()}", listOf(painted.key.id), ear.heard)
                }
            }
            deck.keys.listener = own
        }
    }

    @Test fun `cada tecla responde donde se ve y en el aire de debajo`() {
        reach("normal")
        focus(Field()); settings.hand = Hand.RIGHT; pass(600); reach("a una mano")
        settings.hand = Hand.BOTH; settings.floating = true; pass(600); focus(Field()); reach("flotando")
    }

    private fun below(id: String, dp: Float) = at(id).first to deck.keys.box().bottom + dp * d

    @Test fun `en el aire de debajo cada dedo va por su lado`() {
        press(at("h")); pass(20); press(below("space", 9f), 1); pass(20); lift(); pass(20)
        press(at("a")); pass(20); lift(1); pass(20); lift(); pass(60)
        assertEquals("h a", field.text.toString())
        // Y si el otro cae en la tira, es de la tira, que sabe qué hay en cada sitio cuando se ha pintado.
        shot()
        press(below("space", 9f)); pass(20)
        press(deck.strip.box().let { it.left + 20 * d to it.exactCenterY() }, 1); pass(20)
        lift(1); lift(); pass(400)
        assertEquals("h a ", field.text.toString())
        assertTrue(deck.panel is ShortcutsPanel)
        service.show(Place.KEYS); pass(400)
        // Con un panel abierto ahí no hay teclas.
        service.show(Place.EMOJI); pass(400)
        tap(below("space", 9f)); pass(100)
        assertEquals("h a ", field.text.toString())
        assertTrue(deck.panel is EmojiPanel)
    }

    @Test fun `Intro se puede mantener tambien desde debajo`() {
        for (dp in listOf(-10f, 7f, 14f)) {
            focus(Field(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEND, "hola"))
            press(below("|", dp)); pass(520)
            move(below("|", dp + 0.4f)); pass(20)
            lift(); pass(100)
            assertEquals("a $dp dp del borde", "hola\n", field.text.toString())
        }
    }

    // --- Lo encendido -------------------------------------------------------------------------------------

    private fun <T> Any.peek(name: String): T = ReflectionHelpers.getField(this, name)
    private fun lit() = (0 until deck.keys.childCount).map(deck.keys::getChildAt).filterIsInstance<Flash>().filter { it.lit }

    /** Lo que está mal ahora mismo: algo encendido sin dedo, o lejos de su tecla. */
    private fun astray(): String? {
        val keys = deck.keys
        val fingers = keys.peek<Map<Int, Any>>("presses").values
        for (flash in lit().filter { it.on }) {
            val name = flash.javaClass.simpleName
            val press = flash.peek<Any?>("press")
            if (press !in fingers || press!!.peek("done")) return "$name encendido sin dedo"
            val key = press.peek<Key>("key")
            val painted = keys.painter.keys.firstOrNull { it.key.id == key.id } ?: return "$name de «${key.id}», que no está"
            val x = painted.cx - flash.translationX
            if (x < 0 || x > flash.width) return "$name de «${key.id}» a un lado"
            val y = (if (name == "Glow") painted.cy else keys.painter.toPxY(key.row.toFloat()) - 20 * d) - flash.translationY
            if (y < 0 || y > flash.height) return "$name de «${key.id}» a otra altura"
            if (name == "Bubble" && (press.peek<Any?>("popup") != null || press.peek("gliding"))) return "globo de «${key.id}» que estorba"
        }
        return null
    }

    @Test fun `pase lo que pase con los dedos puestos no queda nada encendido`() {
        GlideEngine.current = FakeGlide("casa", "murciélago")
        for (seed in 1..30) {
            val r = Random(seed.toLong())
            val log = ArrayList<String>()
            fun spot() = deck.keys.box().let { it.left + r.nextFloat() * it.width() to it.top + r.nextFloat() * (it.height() + 14 * d) }
            repeat(60) {
                val finger = r.nextInt(3)
                val held = finger in down
                when (val what = r.nextInt(30)) {
                    in 0..8 -> if (!held) { log += "baja $finger"; press(spot(), finger) }
                    in 9..12 -> if (held) { log += "roza $finger"; move(down.getValue(finger).let { it.first + r.nextInt(60) - 30 to it.second + r.nextInt(60) - 30 }, finger) }
                    in 13..15 -> if (held) { log += "mueve $finger"; move(spot(), finger) }
                    in 16..20 -> if (held) { log += "sube $finger"; lift(finger) }
                    21 -> { log += "cancela"; cancel() }
                    22 -> { settings.hand = Hand.entries[r.nextInt(3)]; log += "mano ${settings.hand}" }
                    23 -> { settings.height = 80 + r.nextInt(50); log += "alto ${settings.height}" }
                    24 -> { settings.numberRow = !settings.numberRow; log += "fila" }
                    25 -> { settings.floating = !settings.floating; log += "flota" }
                    26 -> { log += "campo"; focus(Field(if (r.nextInt(4) == 0) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT, if (r.nextBoolean()) EditorInfo.IME_ACTION_SEND else 0, if (r.nextBoolean()) "hola" else "")) }
                    27 -> { log += "tema"; settings.theme = Theme.entries[r.nextInt(4)] }
                    28 -> { log += "moldeado"; settings.molded = !settings.molded }
                    else -> { log += "panel $what"; service.show(if (deck.panel == null) Place.entries[r.nextInt(Place.entries.size)] else Place.KEYS) }
                }
                pass(longArrayOf(0, 5, 20, 60, 120, 350, 500)[r.nextInt(7)])
                assertNull("semilla $seed: ${log.takeLast(12)}", astray())
            }
            for (finger in down.keys.toList()) lift(finger)
            service.show(Place.KEYS)
            pass(900)
            assertEquals("semilla $seed: ${log.takeLast(12)}", emptyList<Flash>(), lit())
            assertSettled("semilla $seed")
        }
    }

    @Test fun `las variantes no salen si las teclas ya son otras`() {
        press(at("e")); pass(100)
        focus(Field(InputType.TYPE_CLASS_NUMBER)); pass(500)
        assertEquals(emptyList<Flash>(), lit())
        lift(); pass(100)
        assertEquals(emptyList<Flash>(), lit())
        // Ni los emojis, si la coma era de un campo de números y las de ahora los llevan.
        press(at(",")); pass(100)
        focus(Field()); pass(500)
        assertNull(deck.panel)
        lift(); pass(100)
        assertEquals(",", field.text.toString())
    }

    @Test fun `la letra a medio pulsar se escribe tal cual aunque las teclas se vayan de debajo`() {
        GlideEngine.current = FakeGlide("casa", "es", "as", "al")
        fun away(name: String, steps: Int = 12, act: () -> Unit) {
            press(at("a")); pass(40)
            act()
            repeat(steps) { pass(24); move(down.getValue(0).let { p -> p.first + it % 2 to p.second }) }
            lift(0); pass(700)
            assertEquals(name, "a", field.text.toString())
            focus(Field())
        }
        fun button(label: Int) = views(stage).first { it is RoundButton && it.isShown && it.contentDescription == service.getString(label) }.box().let { it.exactCenterX() to it.exactCenterY() }
        fun touch(label: Int) { press(button(label), 1); pass(60); lift(1) }
        settings.hand = Hand.RIGHT; pass(600); focus(Field())
        away("a la otra mano", steps = 5) { touch(R.string.deck_to_left) }
        assertEquals(Hand.LEFT, settings.hand)
        away("a todo el ancho") { touch(R.string.deck_full) }
        assertEquals(Hand.BOTH, settings.hand)
        settings.floating = true; pass(600); focus(Field())
        // Aquí el segundo dedo va directo a su vista: Robolectric, al repartir los dedos, pierde dónde está el flotante.
        away("arrastrando el flotante") {
            val left = deck.left
            for (i in 0..7) {
                val action = if (i == 0) MotionEvent.ACTION_DOWN else if (i == 7) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE
                val now = SystemClock.uptimeMillis()
                MotionEvent.obtain(now, now, action, 500f - i * 8 * d, 1900f - i * 20 * d, 0).let { deck.grip.handle.dispatchTouchEvent(it); it.recycle() }
                pass(16)
            }
            assertTrue(deck.left < left)
        }
        away("al anclarlo") { views(deck.grip).first { it is RoundButton }.performClick() }
        assertEquals(false, settings.floating)
    }

    // --- Lo pintado --------------------------------------------------------------------------------------------

    private fun assertSettled(name: String) {
        for (view in listOfNotNull(deck, deck.strip, deck.keys, deck.panel?.view)) {
            assertEquals("$name: ${view.javaClass.simpleName}", 1f, view.alpha, 0f)
            assertEquals("$name: ${view.javaClass.simpleName}", 0f, view.translationY, 0f)
        }
    }

    @Test fun `abrir y cerrar deprisa, con animaciones o sin ellas, no deja nada a medias`() {
        fun scale(to: Float) = ReflectionHelpers.callStaticMethod<Unit>(ValueAnimator::class.java, "setDurationScale", ClassParameter.from(Float::class.javaPrimitiveType, to))
        try {
            for (speed in listOf(1f, 0f)) {
                scale(speed)
                for (seed in 1..15) {
                    val r = Random(seed.toLong())
                    repeat(12) {
                        when (r.nextInt(3)) { 0 -> service.show(Place.KEYS); 1 -> service.show(Place.entries[r.nextInt(Place.entries.size)]); 2 -> focus(Field()) }
                        pass(longArrayOf(0, 8, 40, 200)[r.nextInt(4)])
                    }
                    pass(400)
                    assertSettled("a $speed, semilla $seed")
                    service.show(Place.KEYS); pass(400)
                    assertSettled("a $speed, semilla $seed, cerrado")
                    assertTrue(deck.keys.isShown && deck.strip.isShown)
                }
                press(at("q")); pass(10)
                assertEquals(listOf("Glow", "Bubble"), lit().map { it.javaClass.simpleName })
                assertTrue(lit().all { it.alpha == 1f })
                lift(); pass(300)
                assertTrue(lit().isEmpty())
            }
        } finally { scale(1f) }
    }

    private fun shot(): IntArray {
        val window = service.window.window!!
        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        PixelCopy.request(window, bitmap, {}, Handler(Looper.getMainLooper()))
        pass(1)
        return IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
    }

    /** Puntos que cambian al repintarlo todo a la fuerza: lo que alguien cambió sin avisar. */
    private fun stale(): Int {
        val old = shot()
        views(decor).forEach { it.invalidate() }
        val new = shot()
        return old.indices.count { old[it] != new[it] }
    }

    @Test fun `lo que se ve esta siempre al dia`() {
        shot()
        ReflectionHelpers.setField(deck.keys, "shift", Shift.LOCK)
        assertTrue("un cambio sin avisar se tiene que notar", stale() > 1000)
        ReflectionHelpers.setField(deck.keys, "shift", Shift.OFF); stale()
        val actions = listOf(0, EditorInfo.IME_ACTION_SEND, EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_NEXT)
        for (seed in 1..15) {
            val r = Random(1000L + seed)
            val log = ArrayList<String>()
            repeat(14) {
                when (r.nextInt(14)) {
                    0 -> { settings.hand = Hand.entries[r.nextInt(3)]; log += "mano" }
                    1 -> { settings.height = 80 + r.nextInt(50); log += "alto" }
                    2 -> { settings.numberRow = !settings.numberRow; log += "fila" }
                    3 -> { settings.floating = !settings.floating; log += "flota" }
                    4, 5 -> { log += "campo"; focus(Field(if (r.nextInt(4) == 0) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, actions[r.nextInt(4)], if (r.nextBoolean()) "hola" else "")) }
                    6 -> { settings.molded = !settings.molded; log += "moldeado" }
                    7 -> { settings.emojiKey = !settings.emojiKey; log += "emojis" }
                    8 -> { settings.keyShape = KeyShape.entries[r.nextInt(2)]; log += "forma" }
                    9 -> { settings.borders = !settings.borders; log += "bordes" }
                    10 -> { settings.enter = EnterMode.entries[r.nextInt(2)]; log += "intro" }
                    else -> {
                        val painted = deck.keys.painter.keys.let { it[r.nextInt(it.size)] }
                        val box = deck.keys.box()
                        log += painted.key.id
                        press(box.left + painted.cx to box.top + painted.cy); pass(longArrayOf(10, 40, 480)[r.nextInt(3)]); lift()
                        if (deck.panel != null) service.show(Place.KEYS)
                    }
                }
                pass(longArrayOf(0, 30, 900)[r.nextInt(3)])
            }
            pass(1500)
            assertEquals("semilla $seed: $log", 0, stale())
        }
    }

    // --- Lo que se repinta ---------------------------------------------------------------------------------------

    private val flags by lazy { View::class.java.getDeclaredField("mPrivateFlags").apply { isAccessible = true } }
    private val record by lazy { View::class.java.getDeclaredMethod("updateDisplayListIfDirty").apply { isAccessible = true } }
    private val drawn = HashMap<String, Int>()

    private fun frames(ms: Int) = repeat(ms / 8) {
        pass(8)
        for (v in views(deck)) if (flags.getInt(v) < 0 && v.isShown && v.width > 0) drawn.merge(v.javaClass.simpleName, 1, Int::plus)
        record.invoke(decor)
    }

    private fun write(text: String): Map<String, Int> {
        drawn.clear()
        for (c in text) { press(at(c.toString())); frames(40); lift(); frames(56) }
        return HashMap(drawn)
    }

    /** `PaintTest` mira la vista sola; aquí está todo: la app que contesta tarde, la mayúscula, Intro y lo que se aprende. */
    @Test fun `escribir en una app de verdad no repinta las teclas`() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(8))
        try {
            for (action in listOf(EditorInfo.IME_ACTION_SEND, 0)) {
                focus(Field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, action))
                frames(1000)
                write("ho")
                for (text in listOf("la que tal ", "como estas ", "murcielago ", "el sabado voy ")) {
                    val n = write(text)
                    assertNull("$text$n", n["KeyboardView"])
                    assertEquals("$text$n", text.length, n["StripView"])
                    assertTrue("$text$n", n.values.sum() <= 3 * text.length)
                }
                write("fin")
                // Tras el punto, una vez para poner las mayúsculas y otra para quitarlas.
                assertEquals(1, write(". ")["KeyboardView"])
                assertEquals(1, write("y")["KeyboardView"])
                frames(1000); drawn.clear(); frames(2000)
                assertEquals("quieto", emptyMap<String, Int>(), drawn)
            }
        } finally { ShadowChoreographer.setPaused(false) }
    }

    // --- Quien viene de la 2.0 -------------------------------------------------------------------------------------

    @Test fun `lo que se eligio en la version anterior se respeta`() {
        fun emoji() = deck.keys.painter.keys.any { it.key.kind == KeyKind.EMOJI }
        assertEquals(false, emoji())
        for (kept in listOf(true, false)) {
            settings.prefs.edit().clear().putBoolean("emojiKey", kept).putBoolean("vibrate", false).commit()
            pass(200); focus(Field())
            assertEquals(kept, emoji())
            assertEquals(EnterMode.APP, settings.enter)
            // Con su tecla, la coma mantenida da signos; sin ella, los emojis.
            press(at(",")); pass(420)
            assertEquals(!kept, deck.panel is EmojiPanel)
            assertEquals(if (kept) 1 else 0, lit().count { it.javaClass.simpleName == "Options" })
            lift(); pass(100)
            assertEquals(if (kept) ";" else "", field.text.toString())
            service.show(Place.KEYS); pass(300)
        }
    }
}
