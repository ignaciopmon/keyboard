package io.github.ignaciopmon.meaculpa.app

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.core.Letters
import io.github.ignaciopmon.meaculpa.ime.Brain
import io.github.ignaciopmon.meaculpa.ime.EnterMode
import io.github.ignaciopmon.meaculpa.ime.KeyboardView
import io.github.ignaciopmon.meaculpa.ime.Theme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import java.util.Random

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-w411dp-h891dp-port-420dpi")
class AppUiTest {
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun views(root: View): List<View> =
        listOf(root) + if (root is ViewGroup) (0 until root.childCount).flatMap { views(root.getChildAt(it)) } else emptyList()

    private fun Activity.texts() = views(window.decorView).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }

    private fun picture(name: String, of: View) {
        val bitmap = Bitmap.createBitmap(of.width, of.height, Bitmap.Config.ARGB_8888)
        of.draw(Canvas(bitmap))
        File("build/pictures").mkdirs()
        File("build/pictures/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun Activity.tap(x: Float, y: Float, view: View) {
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            MotionEvent.obtain(0, 0, action, x, y, 0).also { view.dispatchTouchEvent(it); it.recycle() }
        }
    }

    private fun train(random: Random): Activity {
        val activity = Robolectric.buildActivity(TrainingActivity::class.java).setup().get()
        pass(100)
        val keyboard = views(activity.window.decorView).filterIsInstance<KeyboardView>().single()
        val all = activity.resources.getStringArray(R.array.training_phrases)
        repeat(5) { round ->
            val phrase = activity.texts().single { it in all }
            phrase.forEachIndexed { i, c ->
                val painted = keyboard.painter.keys.first { it.key.id == if (c == ' ') "space" else Letters.base(c).toString() }
                val right = painted.key.cx > 5
                val x = painted.cx + ((if (right) -0.2f else 0.22f) + random.nextGaussian().toFloat() * 0.17f) * keyboard.painter.unitX
                val y = painted.cy + (0.17f + random.nextGaussian().toFloat() * 0.14f) * keyboard.painter.unitY
                activity.tap(x, y, keyboard)
                pass(60)
                if (round == 0 && i == 20) picture("entrenar", activity.window.decorView)
            }
            pass(700)
            if (round == 0) picture("entrenar-frase", activity.window.decorView)
            pass(1000)
        }
        return activity
    }

    @Test fun `el entrenamiento ensena de verdad`() {
        val brain = Brain.get(RuntimeEnvironment.getApplication())
        brain.settings.wallpaper = false
        brain.forget()
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        picture("inicio", main.window.decorView)

        val activity = train(Random(5))
        picture("entrenar-fin", activity.window.decorView)
        val result = activity.texts().single { "habrían fallado" in it }
        val (_, before, after) = Regex("\\d+").findAll(result).map { it.value.toInt() }.toList()
        assertTrue(result, after < before)
        assertTrue(brain.portrait.stats.taps > 180)

        val again = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val content = (again.findViewById<View>(R.id.scroll) as ViewGroup).getChildAt(0)
        picture("inicio-entrenado", content)
        assertTrue(again.texts().any { it == brain.portrait.stats.taps.toString() })

        brain.settings.theme = Theme.DARK
        val dark = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        picture("inicio-oscuro", dark.window.decorView)
        brain.settings.theme = Theme.SYSTEM

        brain.forget()
        assertEquals(0, brain.portrait.stats.taps)
        assertTrue(brain.portrait.model.stats.isEmpty())
    }

    @Test fun `deslizar se enciende y se apaga en los ajustes`() {
        val settings = Brain.get(RuntimeEnvironment.getApplication()).settings
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val texts = main.texts()
        assertTrue(texts.toString(), texts.containsAll(listOf("Escribir deslizando", "Dibujar el trazo")))
        fun press(title: String) {
            val row = generateSequence<View>(views(main.window.decorView).filterIsInstance<TextView>().first { it.text.toString() == title }) { it.parent as? View }
                .first { it.isClickable }
            row.performClick(); pass(50)
        }
        assertTrue(settings.glide && settings.glideTrail)
        press("Escribir deslizando"); press("Dibujar el trazo")
        assertTrue(!settings.glide && !settings.glideTrail)
        press("Escribir deslizando"); press("Dibujar el trazo")
        assertTrue(settings.glide && settings.glideTrail)
    }

    @Test fun `la tecla intro se elige en los ajustes`() {
        val settings = Brain.get(RuntimeEnvironment.getApplication()).settings
        settings.prefs.edit().clear().commit()
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        fun find(text: String) = views(main.window.decorView).filterIsInstance<TextView>().firstOrNull { it.text.toString() == text }
        val (asks, sends) = main.resources.getStringArray(R.array.enter_texts)
        assertEquals("viene puesto lo que pida el campo", EnterMode.APP, settings.enter)
        assertTrue(find(asks) != null && find(sends) == null)
        find("Enviar siempre")!!.performClick(); pass(50)
        assertEquals(EnterMode.SEND, settings.enter)
        assertTrue("se explica la elegida", find(asks) == null && find(sends) != null)
        picture("ajuste_intro", generateSequence<View>(find("Tecla intro")) { it.parent as? View }.elementAt(2))
        find("Según el campo")!!.performClick(); pass(50)
        assertEquals(EnterMode.APP, settings.enter)
    }

    @Test fun `el aviso de lejos se borra al acertar`() {
        val activity = Robolectric.buildActivity(TrainingActivity::class.java).setup().get()
        pass(100)
        val keyboard = views(activity.window.decorView).filterIsInstance<KeyboardView>().single()
        val phrase = activity.texts().single { it in activity.resources.getStringArray(R.array.training_phrases) }
        fun at(id: String) = keyboard.painter.keys.first { it.key.id == id }
        val first = at(Letters.base(phrase[0]).toString())
        val far = at(if (first.key.cx > 5) "q" else "p")
        activity.tap(far.cx, far.cy, keyboard); pass(60)
        assertTrue(activity.texts().any { "Demasiado lejos" in it })
        activity.tap(first.cx, first.cy, keyboard); pass(60)
        assertTrue(activity.texts().none { "Demasiado lejos" in it })
    }

    @Test @Config(fontScale = 2f, qualifiers = "es-w360dp-h740dp-port-xxhdpi")
    fun `con letra enorme los numeros salen enteros`() {
        val brain = Brain.get(RuntimeEnvironment.getApplication())
        brain.portrait.stats.taps = 123_456
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        pass(100)
        val number = views(main.window.decorView).filterIsInstance<TextView>().single { it.text.toString() == "123.456" }
        assertEquals(1, number.layout.lineCount)
        assertTrue("${number.layout.getLineWidth(0)} en ${number.width}", number.layout.getLineWidth(0) <= number.width)
        assertTrue(number.layout.height <= number.height)
        picture("letra-enorme", main.window.decorView)
    }

    @Test @Config(qualifiers = "es-w891dp-h411dp-land-420dpi")
    fun `en horizontal explica que aprende aparte`() {
        Brain.get(RuntimeEnvironment.getApplication()).portrait.stats.taps = 210
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertTrue(main.texts().toString(), views(main.window.decorView).filterIsInstance<TextView>().any { "en horizontal aprendo aparte" in it.text })
    }
}
