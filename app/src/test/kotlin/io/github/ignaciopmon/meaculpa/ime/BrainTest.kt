package io.github.ignaciopmon.meaculpa.ime

import android.app.Application
import android.content.Context
import android.os.Looper
import io.github.ignaciopmon.meaculpa.core.Before
import io.github.ignaciopmon.meaculpa.core.Habits
import io.github.ignaciopmon.meaculpa.core.Layouts
import io.github.ignaciopmon.meaculpa.core.Page
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** Lo que se guarda, y sobre todo que quien viene de la 1.1 no pierda nada. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "es-w411dp-h891dp-port-420dpi")
class BrainTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private val device: Context get() = context.createDeviceProtectedStorageContext()

    private fun fresh(): Brain {
        // Como si el proceso acabara de arrancar.
        Brain::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        val brain = Brain.get(context)
        val deadline = System.currentTimeMillis() + 30_000
        while (brain.sources.isEmpty() && System.currentTimeMillis() < deadline) { Thread.sleep(20); idle() }
        return brain
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun settle(brain: Brain) {
        brain.saveNow()
        Thread.sleep(400)
        idle()
    }

    /** Archivos escritos por la 1.1 de verdad tras unos 2000 toques. */
    private fun install(vararg names: String) {
        for (name in names) {
            val folder = if (name == "words") context.filesDir else device.filesDir
            folder.mkdirs()
            javaClass.getResourceAsStream("/1.1/$name.json")!!.use { from -> File(folder, "$name.json").outputStream().use(from::copyTo) }
        }
    }

    private fun original(name: String) = JSONObject(javaClass.getResourceAsStream("/1.1/$name.json")!!.reader().readText())

    @Test fun `lo aprendido con la 1_1 sigue ahi tras actualizar`() {
        install("portrait", "landscape", "words")
        val brain = fresh()
        for (profile in listOf(brain.portrait, brain.landscape)) {
            val old = original(profile.name)
            assertEquals(old.getInt("taps"), profile.stats.taps)
            assertEquals(old.getInt("blames"), profile.stats.blames)
            assertEquals(old.getInt("rescued"), profile.stats.rescued)
            assertEquals(old.getJSONArray("history").length(), profile.history.size)
            val confusions = old.getJSONObject("confusions")
            assertEquals(confusions.keys().asSequence().associateWith { confusions.getInt(it) }, profile.stats.confusions)
            val keys = old.getJSONObject("keys")
            assertEquals(keys.keys().asSequence().toSet(), profile.model.stats.keys)
            for (id in keys.keys()) {
                val s = profile.model.stats.getValue(id)
                listOf(s.n, s.x, s.y, s.xx, s.yy).forEachIndexed { i, v -> assertEquals("$id[$i]", keys.getJSONArray(id).getDouble(i), v, 1e-9) }
            }
        }
        assertTrue(brain.portrait.stats.taps > 1000)
        brain.ensurePersonal()
        val words = original("words")
        val untouchable = words.getJSONArray("untouchable")
        assertEquals((0 until untouchable.length()).map(untouchable::getString).toSet(), brain.untouchable)
        val own = brain.sources.first { it.personal }
        for (word in words.getJSONObject("words").keys()) assertTrue(word, own.frequency(word) > 0)
    }

    @Test fun `el desvio se reajusta a las teclas nuevas, que son mas altas`() {
        install("portrait")
        val brain = fresh()
        val layout = Layouts.of(Page.LETTERS, false)
        val old = brain.portrait.model.copy().fit(layout, now = false)
        brain.portrait.fitTo(41.1f, 65.8f)
        val now = brain.portrait.model.fit(layout, now = false)
        for (i in layout.keys.indices.filter { layout.keys[it].learnsX }) {
            // El mismo desvío en milímetros: en alto ocupa menos parte de la tecla; en ancho, lo mismo.
            assertEquals(layout.keys[i].id, old[i].dy * 55 / 65.8f, now[i].dy, 0.02f)
            assertEquals(layout.keys[i].id, old[i].dx, now[i].dx, 0.01f)
        }
        // Y solo una vez: al volver a abrir el teclado no se encoge otra vez.
        settle(brain)
        val again = fresh()
        again.portrait.fitTo(41.1f, 65.8f)
        val later = again.portrait.model.fit(layout, now = false)
        for (i in layout.keys.indices) assertEquals(now[i].dy, later[i].dy, 0.002f)
        assertEquals(brain.portrait.stats.taps, again.portrait.stats.taps)
    }

    @Test fun `guardar y volver a leer deja las costumbres igual`() {
        val brain = fresh()
        brain.ensurePersonal()
        repeat(3) { brain.saw("casa", Before("mi", "en")) }
        brain.fixed("pexto", "perfecto", sure = true)
        brain.fixed("pexto", "perfecto", sure = true)
        brain.kept("holq", "hola")
        brain.neverCorrect("wasa", "casa")
        brain.hideWord("Cosa")
        settle(brain)
        val again = fresh()
        again.ensurePersonal()
        assertEquals(brain.habits.words, again.habits.words)
        assertEquals(brain.habits.pairs, again.habits.pairs)
        assertEquals("perfecto", again.habits.fix("pexto", known = false))
        assertTrue(again.habits.refuses("wasa", "casa"))
        assertTrue("wasa" in again.untouchable)
        assertEquals(setOf("cosa"), again.hidden)
        assertEquals(brain.habits.total, again.habits.total, 0f)
        for (slip in Habits.Slip.entries) assertEquals(brain.habits.cost(slip), again.habits.cost(slip), 0.001f)
    }

    @Test fun `de una palabra desconocida no se apunta nada hasta que se repite`() {
        val brain = fresh()
        brain.ensurePersonal()
        brain.saw("hunter2zz", Before("es", "clave"))
        brain.saw("casa", Before("hunterzz", "clave"))
        settle(brain)
        val saved = File(context.filesDir, "habits.json").readText()
        assertFalse(saved, "hunter" in saved)
        assertTrue("casa" in saved)
    }

    @Test fun `borrar las palabras borra tambien los archivos`() {
        install("words")
        val brain = fresh()
        brain.ensurePersonal()
        brain.saw("casa", Before("mi"))
        settle(brain)
        assertTrue(File(context.filesDir, "habits.json").exists())
        brain.clearPersonal()
        settle(brain)
        assertFalse(File(context.filesDir, "habits.json").exists())
        assertFalse(File(context.filesDir, "words.json").exists())
        assertTrue(brain.ownWords().isEmpty() && brain.untouchable.isEmpty())
    }

    @Test fun `lo quitado que se vuelve a escribir deja de estar quitado`() {
        val brain = fresh()
        brain.ensurePersonal()
        brain.hideWord("teclado")
        brain.saw("teclado", Before("el"))
        assertEquals(setOf("teclado"), brain.hidden)
        brain.saw("teclado", Before("el"))
        assertEquals(emptySet<String>(), brain.hidden)
        settle(brain)
        assertEquals(emptySet<String>(), fresh().apply { ensurePersonal() }.hidden)
    }

    @Test fun `un archivo roto no impide escribir ni se pisa`() {
        device.filesDir.mkdirs()
        File(device.filesDir, "portrait.json").writeText("{\"version\":2,\"keys\":{\"a\":[1,2")
        val brain = fresh()
        assertEquals(0, brain.portrait.stats.taps)
        assertTrue(File(device.filesDir, "portrait.roto.json").exists())
    }

    // --- Tercera revisión --------------------------------------------------------------------

    @Test fun `sin palabras propias las costumbres tampoco se pierden al reiniciar`() {
        val brain = fresh()
        brain.ensurePersonal()
        repeat(3) { brain.saw("casa", Before("mi", "en")) }
        settle(brain)
        assertFalse(File(context.filesDir, "words.json").exists())
        val again = fresh()
        again.ensurePersonal()
        assertEquals(brain.habits.words, again.habits.words)
        assertEquals(brain.habits.pairs, again.habits.pairs)
        // Y lo siguiente que se guarda no pisa lo de antes.
        again.saw("casa", Before("mi", "en"))
        settle(again)
        assertEquals(4f, fresh().apply { ensurePersonal() }.habits.words["casa"])
    }

    @Test fun `lo aprendido en horizontal se mide con las teclas de entonces aunque luego cambien los ajustes`() {
        install("portrait", "landscape")
        val layout = Layouts.of(Page.LETTERS, false)
        val first = fresh()
        val old = first.landscape.model.copy().fit(layout, now = false)
        // Se usa en vertical un tiempo, se cambia el tamaño y solo después se gira el móvil.
        first.portrait.fitTo(41.1f, 65.8f)
        settle(first)
        first.settings.height = 130
        val again = fresh()
        again.settings.height = 100
        again.landscape.fitTo(88f, 42f)
        val now = again.landscape.model.fit(layout, now = false)
        for (i in layout.keys.indices.filter { layout.keys[it].learnsX }) assertEquals(layout.keys[i].id, old[i].dy * 40 / 42, now[i].dy, 0.01f)
    }

    @Test fun `lo medido de la 1_1 se guarda aunque no se llegue a escribir nada`() {
        install("portrait", "landscape")
        val layout = Layouts.of(Page.LETTERS, false)
        val first = fresh()
        val old = first.portrait.model.copy().fit(layout, now = false)
        // Solo se abre la app, se cambia el tamaño y el proceso se acaba.
        Thread.sleep(400)
        first.settings.height = 130
        val again = fresh()
        again.settings.height = 100
        again.portrait.fitTo(41.1f, 55f)
        val now = again.portrait.model.fit(layout, now = false)
        for (i in layout.keys.indices.filter { layout.keys[it].learnsX }) assertEquals(layout.keys[i].id, old[i].dy, now[i].dy, 0.01f)
    }

    @Test fun `abrir y cerrar muchas veces no va encogiendo lo aprendido`() {
        install("portrait", "landscape", "words")
        val layout = Layouts.of(Page.LETTERS, false)
        val first = fresh()
        first.portrait.fitTo(41.1f, 65.8f)
        val taps = first.portrait.stats.taps
        val before = first.portrait.model.fit(layout, now = false)
        settle(first)
        repeat(12) { n ->
            val brain = fresh()
            // A una mano, flotando, otra vez entero…
            if (n % 3 == 0) brain.portrait.fitTo(33.7f, 65.8f)
            if (n % 4 == 0) brain.portrait.fitTo(24f, 38f)
            brain.portrait.fitTo(41.1f, 65.8f)
            settle(brain)
        }
        val last = fresh()
        val after = last.portrait.model.fit(layout, now = false)
        for (i in layout.keys.indices) {
            assertEquals(before[i].dx, after[i].dx, 0.003f); assertEquals(before[i].dy, after[i].dy, 0.003f)
            assertEquals(before[i].sx, after[i].sx, 0.003f); assertEquals(before[i].sy, after[i].sy, 0.003f)
        }
        assertEquals(taps, last.portrait.stats.taps)
        assertEquals(setOf("zurine", "txikito"), last.ownWords().toSet())
    }

    @Test fun `archivos raros de la 1_1`() {
        val empty = """{"version":1,"keys":{},"taps":0,"blames":0,"rescued":0,"confusions":{},"history":[]}"""
        device.filesDir.mkdirs(); context.filesDir.mkdirs()
        File(device.filesDir, "portrait.json").writeText(empty)
        install("landscape")
        File(context.filesDir, "words.json").writeText("""{"words":{"una":1},"untouchable":[]}""")
        val brain = fresh()
        val layout = Layouts.of(Page.LETTERS, true)
        for (profile in listOf(brain.portrait, brain.landscape)) {
            profile.fitTo(41.1f, 65.8f)
            assertTrue(profile.geometry(layout).fits.all { it.dx.isFinite() && it.dy.isFinite() && it.sx > 0.05f && it.sy > 0.05f })
        }
        assertEquals(0, brain.portrait.stats.taps)
        assertTrue(brain.landscape.stats.taps > 0)
        assertTrue(brain.ownWords().isEmpty())
        settle(brain)
        assertFalse(File(device.filesDir, "portrait.roto.json").exists())
    }

    @Test fun `antes del primer desbloqueo no se guarda nada y despues aparece todo`() {
        install("portrait", "words")
        val users = shadowOf(context.getSystemService(android.os.UserManager::class.java))
        users.setUserUnlocked(false)
        val brain = fresh()
        brain.ensurePersonal()
        assertTrue(brain.portrait.stats.taps > 1000)
        brain.saw("casa", Before("mi")); brain.keepWord("zurinetxo"); brain.keepWord("zurinetxo")
        brain.neverCorrect("wasa", "casa"); brain.kept("holq", "hola"); brain.fixed("pexto", "perfecto", true)
        settle(brain)
        assertFalse(File(context.filesDir, "habits.json").exists())
        assertEquals(original("words").toString(), JSONObject(File(context.filesDir, "words.json").readText()).toString())
        users.setUserUnlocked(true)
        brain.ensurePersonal()
        assertEquals(setOf("zurine", "txikito"), brain.ownWords().toSet())
        assertTrue(brain.sources.any { it.personal })
    }

    @Test fun `solo se dice que se cambia lo que de verdad se cambia solo`() {
        val brain = fresh()
        brain.ensurePersonal()
        repeat(2) { brain.fixed("pexto", "perfecto", sure = true); brain.fixed("casa", "cosa", sure = true) }
        assertEquals(listOf("pexto" to "perfecto"), brain.ownFixes())
        repeat(2) { brain.fixed("casa", "cosa", sure = true) }
        assertEquals(listOf("casa" to "cosa", "pexto" to "perfecto"), brain.ownFixes())
        brain.neverCorrect("pexto", "perfecto")
        assertEquals(listOf("casa" to "cosa"), brain.ownFixes())
    }

    @Test fun `guardar mientras se escribe no pierde ni rompe nada`() {
        val brain = fresh()
        brain.ensurePersonal()
        val random = java.util.Random(1)
        var before = Before(Before.START)
        // Miles de palabras distintas: pasarlas a texto dura lo bastante para pisarse con lo que se escribe.
        repeat(12_000) { n ->
            val word = "p${Math.exp(random.nextDouble() * 9.5).toInt()}"
            brain.habits.saw(word, before)
            before = Before(word, before.first)
            if (n % 200 == 0) brain.saveNow()
        }
        settle(brain)
        val again = fresh()
        again.ensurePersonal()
        assertEquals(brain.habits.words, again.habits.words)
        assertEquals(brain.habits.pairs, again.habits.pairs)
    }
}
