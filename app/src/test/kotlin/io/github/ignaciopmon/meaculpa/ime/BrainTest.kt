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
}
