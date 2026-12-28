package io.github.ignaciopmon.meaculpa.app

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Insets
import android.graphics.Rect
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Switch
import android.widget.TextView
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.core.Before
import io.github.ignaciopmon.meaculpa.core.Letters
import io.github.ignaciopmon.meaculpa.ime.Brain
import io.github.ignaciopmon.meaculpa.ime.KeyboardView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/** Las pantallas de la app: que digan la verdad y que quepan. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-w411dp-h891dp-port-420dpi")
class ScreensTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** Como si el proceso acabara de arrancar. */
    private fun fresh(): Brain {
        Brain::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        val brain = Brain.get(context)
        val limit = System.currentTimeMillis() + 30_000
        while (brain.sources.isEmpty() && System.currentTimeMillis() < limit) { Thread.sleep(20); pass(0) }
        brain.ensurePersonal()
        brain.settings.wallpaper = false
        return brain
    }

    /** Que lo de una prueba no le llegue a la siguiente. */
    @After fun forget() = Brain::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)

    private fun views(root: View): List<View> =
        listOf(root) + if (root is ViewGroup) (0 until root.childCount).flatMap { views(root.getChildAt(it)) } else emptyList()

    private fun Activity.views() = views(window.decorView)
    private fun Activity.labels() = views().filterIsInstance<TextView>().filter { it.isShown }
    private fun Activity.texts() = labels().map { it.text.toString() }
    private fun Activity.remove(word: String) {
        views().single { it.contentDescription == getString(R.string.words_remove, word) }.performClick()
        pass(50)
    }

    private fun picture(name: String, activity: Activity) {
        val of = activity.window.decorView
        val bitmap = Bitmap.createBitmap(of.width, of.height, Bitmap.Config.ARGB_8888)
        of.draw(Canvas(bitmap))
        File("build/pictures").mkdirs()
        File("build/pictures/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun words() = Robolectric.buildActivity(WordsActivity::class.java).setup().get().also { pass(50) }

    // --- Ajustes ---------------------------------------------------------------------------------

    @Test fun `los interruptores siguen a lo que se cambia desde el teclado`() {
        val settings = fresh().settings
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val main = controller.get()
        fun on(label: Int) = main.views().filterIsInstance<Switch>().single { it.contentDescription == main.getString(label) }.isChecked
        assertFalse(on(R.string.shortcut_incognito)); assertTrue(on(R.string.opt_clipboard))
        // Con la app delante, escribiendo en el campo de prueba.
        settings.incognito = true
        settings.height = 120
        pass(50)
        assertTrue(on(R.string.shortcut_incognito))
        assertTrue("${main.texts()}", main.getString(R.string.percent, 120) in main.texts())
        // Y con la app detrás.
        controller.pause().stop()
        settings.incognito = false
        settings.clipboard = false
        pass(50)
        controller.start().resume()
        pass(50)
        assertFalse(on(R.string.shortcut_incognito)); assertFalse(on(R.string.opt_clipboard))
    }

    @Test fun `lo de internet va en su propio parrafo`() {
        fresh()
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertTrue(main.texts().any { "\n\nInternet solo" in it })
    }

    @Test fun `las palabras que no estan en el diccionario se cuentan bien`() {
        val brain = fresh()
        repeat(2) { brain.keepWord("chispún") }
        brain.neverCorrect("esta", "está")
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertTrue(main.texts().any { "(fuera del diccionario: 1)" in it })
    }

    @Test fun `tras actualizar desde la 1_1 se ve todo lo aprendido`() {
        val device = context.createDeviceProtectedStorageContext()
        for (name in listOf("portrait", "landscape", "words")) {
            val folder = (if (name == "words") context.filesDir else device.filesDir).apply { mkdirs() }
            javaClass.getResourceAsStream("/1.1/$name.json")!!.use { from -> File(folder, "$name.json").outputStream().use(from::copyTo) }
        }
        device.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean("wallpaper", false).putInt("theme", 2).putInt("height", 110).commit()
        val brain = fresh()
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        pass(50)
        assertTrue(main.texts().any { it.replace(".", "") == "${brain.portrait.stats.taps}" })
        assertTrue(main.getString(R.string.percent, 110) in main.texts())
        assertTrue(main.texts().any { "(fuera del diccionario: ${brain.ownWords().size})" in it })
        picture("inicio-tras-1.1", main)
        picture("palabras-tras-1.1", words())
    }

    // --- Lo que sé de cómo escribes -----------------------------------------------------------------

    @Test fun `solo dice que cambia lo que cambia de verdad`() {
        val brain = fresh()
        repeat(2) {
            brain.fixed("cassa", "casa", sure = true)
            // Es una palabra que existe: con dos veces todavía no se atreve.
            brain.fixed("esta", "está", sure = true)
            // Unas veces una cosa y otras otra: tampoco.
            brain.fixed("qe", "que", sure = true); brain.fixed("qe", "qué", sure = true)
        }
        val shown = words().texts()
        assertTrue("$shown", "cassa → casa" in shown)
        assertEquals("$shown", 1, shown.count { "→" in it })
    }

    @Test fun `quitar y volver a mostrar`() {
        val brain = fresh()
        val empty = words()
        assertTrue(empty.getString(R.string.words_empty) in empty.texts())
        repeat(2) { brain.fixed("cassa", "casa", sure = true); brain.keepWord("Nekane"); brain.keepWord("chispún") }
        brain.neverCorrect("holi", "hola")
        repeat(6) { brain.saw("ordenador", Before.NOTHING) }
        brain.hideWord("teclado")
        val activity = words()
        picture("palabras", activity)
        for (word in listOf("cassa → casa", "nekane", "chispún", "holi", "teclado", "ordenador")) assertTrue(word, word in activity.texts())
        activity.remove("nekane")
        assertFalse("nekane" in activity.texts()); assertEquals(listOf("chispún"), brain.ownWords())
        activity.remove("teclado")
        assertFalse("teclado" in brain.unwanted)
        activity.remove("cassa → casa"); activity.remove("holi"); activity.remove("ordenador"); activity.remove("chispún")
        assertTrue(activity.getString(R.string.words_empty) in activity.texts())
    }

    @Test fun `cuenta las palabras que sabe y pone delante las que mas se usan`() {
        val brain = fresh()
        repeat(2) { brain.keepWord("chispún"); brain.saw("chispún", Before.NOTHING) }
        repeat(4) { brain.keepWord("Zurine"); brain.cased("Zurine", sure = false); brain.saw("Zurine", Before.NOTHING) }
        brain.keepWord("unasolavez"); brain.saw("unasolavez", Before.NOTHING)
        brain.saw("casa", Before.NOTHING)
        val activity = words()
        val shown = activity.texts()
        assertTrue("$shown", activity.getString(R.string.words_count, 3, 2, 1) in shown)
        assertTrue("$shown", shown.indexOf("Zurine") in 1 until shown.indexOf("chispún"))
        assertFalse("unasolavez" in shown)
        picture("palabras-propias", activity)
    }

    @Test fun `una lista larguisima no lo atasca`() {
        val brain = fresh()
        for (i in 0 until 400) repeat(2) { brain.keepWord("zz" + i.toString().map { 'a' + (it - '0') }.joinToString("")) }
        val activity = words()
        assertEquals(400, brain.ownWords().size)
        assertTrue("${activity.views().size} vistas", activity.views().size < 150)
        activity.remove("zzaa".dropLast(1))
        assertEquals(399, brain.ownWords().size)
    }

    // --- Entrenamiento --------------------------------------------------------------------------------

    private fun KeyboardView.at(c: Char) = painter.keys.first { it.key.id == if (c == ' ') "space" else Letters.base(c).toString() }
    private fun KeyboardView.press(x: Float, y: Float) {
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(0, 0, action, x, y, 0).also { dispatchTouchEvent(it); it.recycle() }
        pass(30)
    }

    private fun Activity.phrase() = labels().single { it.text.toString() in resources.getStringArray(R.array.training_phrases) }

    /** ¿Se ve entera en la pantalla la franja de [view] entre [top] y [bottom]? */
    private fun seen(view: View, top: Int = 0, bottom: Int = view.height): Boolean {
        val box = Rect()
        return view.isShown && view.getLocalVisibleRect(box) && box.top <= top && box.bottom >= bottom
    }

    /** El texto se desliza en un cuarto de segundo y avanza al dibujarse, que aquí no pasa solo. */
    private fun slide(activity: Activity) {
        pass(300)
        activity.window.decorView.let { it.draw(Canvas(Bitmap.createBitmap(1, it.height, Bitmap.Config.ARGB_8888))) }
        pass(0)
    }

    private fun trainSmall(name: String, numbers: Boolean = false) {
        fresh().settings.numberRow = numbers
        val activity = Robolectric.buildActivity(TrainingActivity::class.java).setup().get()
        // La barra de estado y la de los tres botones, que aquí no salen solas.
        val dp = activity.resources.displayMetrics.density
        activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0).dispatchApplyWindowInsets(
            WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars(), Insets.of(0, (24 * dp).toInt(), 0, (48 * dp).toInt())).build(),
        )
        pass(100)
        // Todas, y no cinco al azar: solo alguna es demasiado larga.
        val phrases = activity.resources.getStringArray(R.array.training_phrases).toList()
        val first = activity.phrase().text.toString()
        TrainingActivity::class.java.getDeclaredField("phrases").apply { isAccessible = true }.set(activity, listOf(first) + (phrases - first))
        val keyboard = activity.views().filterIsInstance<KeyboardView>().single()
        repeat(phrases.size) { round ->
            val phrase = activity.phrase()
            val text = phrase.text.toString()
            for ((i, c) in text.withIndex()) {
                val line = phrase.layout.getLineForOffset(i)
                val top = phrase.totalPaddingTop
                fun shown() = seen(phrase, top + phrase.layout.getLineTop(line), top + phrase.layout.getLineBottom(line))
                if (!shown()) slide(activity)
                assertTrue("«$text», $i", shown())
                keyboard.at(c).let { keyboard.press(it.cx, it.cy) }
            }
            slide(activity)
            assertTrue("nota de «$text»", seen(activity.labels().single { it.text == activity.getString(R.string.training_perfect) }))
            if (round == 0) picture("entrenar-$name", activity)
            pass(1300)
        }
        picture("entrenar-$name-fin", activity)
        for (label in listOf(R.string.training_finish, R.string.training_more)) {
            assertTrue(activity.getString(label), seen(activity.labels().single { it.text == activity.getString(label) }))
        }
        activity.labels().single { it.text == activity.getString(R.string.training_more) }.performClick()
        pass(50)
        assertTrue(keyboard.isShown)
        activity.phrase()
    }

    @Test @Config(qualifiers = "es-w360dp-h640dp-port-xhdpi")
    fun `se entrena en un movil pequeno`() = trainSmall("360")

    @Test @Config(fontScale = 2f, qualifiers = "es-w360dp-h640dp-port-xhdpi")
    fun `se entrena en un movil pequeno con letra enorme`() = trainSmall("360-enorme")

    @Test @Config(fontScale = 2f, qualifiers = "es-w320dp-h533dp-port-xhdpi")
    fun `se entrena en un movil diminuto con letra enorme`() = trainSmall("320-enorme", numbers = true)

    @Test fun `el espacio se llama por su nombre`() {
        fresh()
        val activity = Robolectric.buildActivity(TrainingActivity::class.java).setup().get()
        pass(100)
        val keyboard = activity.views().filterIsInstance<KeyboardView>().single()
        val text = activity.phrase().text.toString()
        for (c in text.substringBefore(' ')) keyboard.at(c).let { keyboard.press(it.cx, it.cy) }
        keyboard.at('q').let { keyboard.press(it.cx, it.cy) }
        assertTrue("${activity.texts()}", activity.texts().any { "tocaba el espacio." in it })
    }
}
