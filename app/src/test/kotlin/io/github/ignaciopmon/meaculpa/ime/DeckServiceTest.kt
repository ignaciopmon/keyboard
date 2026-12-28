package io.github.ignaciopmon.meaculpa.ime

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.inputmethodservice.InputMethodService
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.app.TrainingActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.time.Duration

/** El servicio de verdad con su ventana: lo que mide, lo que le cuenta a la app y lo que se toca. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-w411dp-h891dp-port-420dpi")
class DeckServiceTest {
    private lateinit var controller: ServiceController<MeaCulpaService>
    private lateinit var service: MeaCulpaService
    private lateinit var connection: BaseInputConnection
    private val settings get() = service.settings
    private val window get() = service.window.window!!
    private val decor get() = window.decorView
    private val stage get() = views(decor).filterIsInstance<DeckStage>().first()
    private val deck get() = stage.deck
    private val d get() = service.resources.displayMetrics.density

    @Before fun open() {
        controller = Robolectric.buildService(MeaCulpaService::class.java).create()
        service = controller.get()
        settings.prefs.edit().clear().commit()
        ReflectionHelpers.callInstanceMethod<Any>(service.window, "setToken", ClassParameter.from(IBinder::class.java, Binder()))
        connection = BaseInputConnection(View(service), true)
        start()
        service.showWindow(true)
        pass(50)
    }

    @After fun close() { controller.destroy() }

    private fun start() {
        val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; packageName = "prueba" }
        service.onCreateInputMethodInterface().startInput(connection, info)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun views(root: View): Sequence<View> =
        sequenceOf(root) + if (root is ViewGroup) (root.childCount - 1 downTo 0).asSequence().flatMap { views(root.getChildAt(it)) } else emptySequence()
    private fun find(label: Int) = views(decor).first { it.contentDescription == service.getString(label) && it.width > 0 }

    private fun insets() = InputMethodService.Insets().also(service::onComputeInsets)
    private fun View.box() = Rect().also { val at = IntArray(2); getLocationInWindow(at); it.set(at[0], at[1], at[0] + width, at[1] + height) }

    private fun checkDocked() {
        pass(400)
        assertEquals(WRAP_CONTENT, window.attributes.height)
        assertEquals(deck.height, decor.height)
        val insets = insets()
        assertEquals(0, insets.contentTopInsets)
        assertEquals(0, insets.visibleTopInsets)
        assertEquals(InputMethodService.Insets.TOUCHABLE_INSETS_VISIBLE, insets.touchableInsets)
    }

    private fun checkFloating() {
        pass(400)
        assertEquals(MATCH_PARENT, window.attributes.height)
        assertTrue("${decor.height}", decor.height > 2 * deck.height || decor.width > decor.height)
        assertEquals(decor.height, stage.height)
        val insets = insets()
        assertEquals("la app no se encoge", decor.height, insets.contentTopInsets)
        assertEquals(decor.height, insets.visibleTopInsets)
        assertEquals(InputMethodService.Insets.TOUCHABLE_INSETS_REGION, insets.touchableInsets)
        assertEquals(deck.box(), insets.touchableRegion.bounds)
        assertTrue(insets.touchableRegion.isRect)
        assertTrue(deck.width < decor.width)
    }

    @Test fun `anclar y soltar cambian la ventana`() {
        checkDocked()
        val high = decor.height
        service.run(Shortcut.FLOATING)
        checkFloating()
        assertTrue(Shortcut.FLOATING in deck.strip.active)
        service.run(Shortcut.FLOATING)
        checkDocked()
        assertEquals(high, decor.height)
        assertFalse(service.onEvaluateFullscreenMode())
    }

    @Test fun `entrenar con las teclas grandes no descoloca el teclado a una mano`() {
        val brain = Brain.get(service)
        settings.hand = Hand.RIGHT
        pass(600)
        val narrow = brain.portrait.keyWidth
        val training = Robolectric.buildActivity(TrainingActivity::class.java).setup()
        pass(100)
        assertTrue("${brain.portrait.keyWidth}", brain.portrait.keyWidth > narrow + 3)
        // De vuelta a escribir: las teclas vuelven a ser las estrechas.
        training.pause().stop()
        start()
        service.onStartInputView(service.currentInputEditorInfo, false)
        pass(100)
        assertEquals(narrow, brain.portrait.keyWidth, 0.1f)
        // Y al seguir entrenando, las grandes.
        training.start().resume()
        pass(100)
        assertTrue("${brain.portrait.keyWidth}", brain.portrait.keyWidth > narrow + 3)
    }

    @Test fun `lo aprendido se pasa al tamano nuevo de las teclas y vuelve`() {
        val brain = Brain.get(service)
        val profile = brain.portrait
        brain.forget()
        assertTrue("ancho ${profile.keyWidth}", profile.keyWidth in 38f..42f)
        val full = profile.keyWidth to profile.keyHeight
        val key = io.github.ignaciopmon.meaculpa.core.Layouts.of(io.github.ignaciopmon.meaculpa.core.Page.LETTERS, false).keyFor('a')!!
        repeat(30) { profile.model.learn(key, key.cx + 0.2f, key.cy + 0.1f, 1f) }
        fun shift() = profile.model.stats.getValue("a").let { it.x to it.y }
        val before = shift()
        settings.hand = Hand.RIGHT
        pass(600)
        assertTrue("a una mano ${profile.keyWidth}", profile.keyWidth < full.first - 3)
        // El mismo desvío en milímetros es una parte mayor de una tecla más estrecha.
        assertEquals(before.first * full.first / profile.keyWidth, shift().first, 1e-3)
        settings.hand = Hand.BOTH
        pass(600)
        assertEquals(full.first, profile.keyWidth, 0.1f)
        assertEquals(before.first, shift().first, 1e-3)
        assertEquals(before.second, shift().second, 1e-3)
        brain.forget()
    }

    @Test fun `una mano y flotante se excluyen`() {
        service.run(Shortcut.ONE_HANDED)
        checkDocked()
        assertEquals(setOf(Shortcut.ONE_HANDED), deck.strip.active)
        assertTrue(deck.keys.width < decor.width)
        service.run(Shortcut.FLOATING)
        checkFloating()
        assertEquals(setOf(Shortcut.FLOATING), deck.strip.active)
        // Pedir una mano mientras flota lo ancla a una mano, no a lo ancho.
        service.run(Shortcut.ONE_HANDED)
        checkDocked()
        assertEquals(Hand.RIGHT, settings.hand)
        service.run(Shortcut.ONE_HANDED)
        checkDocked()
        assertEquals(decor.width, deck.keys.width)
    }

    @Test fun `al cambiar el tamano la app espera a que se suelte`() {
        checkDocked()
        val before = decor.height
        service.run(Shortcut.RESIZE)
        pass(100)
        assertEquals(MATCH_PARENT, window.attributes.height)
        val top = insets().contentTopInsets
        assertEquals("el hueco de la app es el mismo", decor.height - before, top)
        assertEquals(deck.box(), insets().touchableRegion.bounds)
        val handle = find(R.string.deck_edge_top).box()
        val x = handle.exactCenterX(); val y = handle.exactCenterY()
        fun touch(action: Int, dy: Float) { decor.dispatchTouchEvent(MotionEvent.obtain(0, 0, action, x, y + dy * d, 0)); pass(20) }
        touch(MotionEvent.ACTION_DOWN, 0f)
        touch(MotionEvent.ACTION_MOVE, -40f)
        assertEquals("arrastrando no se rehace", top, insets().contentTopInsets)
        assertEquals("pero lo que se toca sí crece", deck.box(), insets().touchableRegion.bounds)
        assertTrue(deck.box().top < top - 30 * d)
        touch(MotionEvent.ACTION_UP, -40f)
        pass(400)
        assertEquals(deck.box().top, insets().contentTopInsets)
        assertTrue(settings.height > 110)
        find(R.string.deck_done).performClick()
        checkDocked()
        assertTrue(decor.height > before + 30 * d)
    }

    @Test fun `esconder el teclado quita el marco`() {
        service.run(Shortcut.RESIZE)
        pass(50)
        assertTrue(stage.resizing)
        service.hideWindow()
        pass(50)
        service.showWindow(true)
        pass(50)
        assertFalse(stage.resizing)
        checkDocked()
    }

    @Test fun `flotando sobrevive a esconderse al tema y al giro`() {
        service.run(Shortcut.FLOATING)
        checkFloating()
        service.hideWindow(); pass(50)
        service.showWindow(true)
        checkFloating()
        val old = stage
        RuntimeEnvironment.setQualifiers("+night")
        service.onConfigurationChanged(Configuration(service.resources.configuration))
        assertNotSame(old, stage)
        checkFloating()
        settings.setFloatAt(false, 0f, 0f)
        pass(20)
        assertEquals(0 to 0, deck.box().let { it.left to it.top })
        RuntimeEnvironment.setQualifiers("+land")
        service.onConfigurationChanged(Configuration(service.resources.configuration))
        pass(50)
        assertTrue("girado", decor.width > decor.height)
        checkFloating()
        assertTrue("cada postura, en su sitio", deck.box().left > 0)
        service.run(Shortcut.FLOATING)
        checkDocked()
    }

    /** El arreglo de Android 16: tras cambiar de tema la ventana tiene que cambiar de tamaño, también a pantalla completa. */
    @Test fun `el empujon cambia el tamano de la ventana en los dos modos`() {
        val nudge = ReflectionHelpers.getField<Runnable>(service, "nudge")
        val docked = decor.height
        nudge.run(); pass(20)
        assertEquals(docked + 1, decor.height)
        nudge.run(); pass(20)
        assertEquals(docked, decor.height)
        service.run(Shortcut.FLOATING)
        checkFloating()
        val full = decor.height
        val card = deck.height
        nudge.run(); pass(20)
        assertEquals(full - 1, window.attributes.height)
        assertEquals(card, deck.height)
        nudge.run(); pass(20)
        assertEquals(MATCH_PARENT, window.attributes.height)
        checkFloating()
    }

    @Test fun `los ajustes de sitio no interrumpen lo que se escribe`() {
        connection.setComposingText("hol", 1)
        val editable = connection.editable!!
        settings.lift = 20
        settings.hand = Hand.LEFT
        pass(400)
        assertEquals("sigue a medio escribir", 0, BaseInputConnection.getComposingSpanStart(editable))
        assertEquals(20f, deck.pose.lift, 0f)
        checkDocked()
    }

    @Suppress("DEPRECATION")
    @Test fun `la barra de navegacion se ve a traves mientras flota`() {
        service.run(Shortcut.FLOATING)
        checkFloating()
        assertEquals(Color.TRANSPARENT, window.navigationBarColor)
        service.run(Shortcut.FLOATING)
        checkDocked()
        // Con Android 15 y más el sistema ya no pinta la barra: detrás queda el fondo del teclado.
        if (Build.VERSION.SDK_INT < 35) assertEquals(service.palette.background, window.navigationBarColor)
    }

    @Test fun `los paneles que mas tardan se preparan sin molestar a quien escribe`() {
        fun ready() = ReflectionHelpers.getField<Map<*, *>>(service, "panels").size
        repeat(8) {
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val now = SystemClock.uptimeMillis()
                decor.dispatchTouchEvent(MotionEvent.obtain(now, now, action, decor.width / 2f, decor.height - deck.keys.height / 2f, 0))
                pass(400)
            }
            assertEquals("escribiendo", 0, ready())
        }
        pass(6_000)
        assertEquals("quieto", 2, ready())
        assertEquals(null, deck.panel)
    }
}
