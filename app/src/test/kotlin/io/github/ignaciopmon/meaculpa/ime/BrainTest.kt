package io.github.ignaciopmon.meaculpa.ime

import android.app.Application
import android.content.Context
import android.os.Looper
import io.github.ignaciopmon.meaculpa.core.Before
import io.github.ignaciopmon.meaculpa.core.Habits
import io.github.ignaciopmon.meaculpa.core.Layouts
import io.github.ignaciopmon.meaculpa.core.Page
import org.json.JSONArray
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
import java.time.Duration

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

    private fun file(name: String) = File(if (name == "words" || name == "habits") context.filesDir else device.filesDir, "$name.json")

    /** Archivos escritos por la 1.1 de verdad tras unos 2000 toques, o por la 2.0 tras unos 4600. */
    private fun install(vararg names: String, version: String = "1.1") {
        for (name in names) {
            file(name).parentFile!!.mkdirs()
            javaClass.getResourceAsStream("/$version/$name.json")!!.use { from -> file(name).outputStream().use(from::copyTo) }
        }
    }

    private fun original(name: String, version: String = "1.1") = JSONObject(javaClass.getResourceAsStream("/$version/$name.json")!!.reader().readText())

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

    @Test fun `lo que se deshace deja de contar`() {
        val brain = fresh()
        brain.ensurePersonal()
        brain.saw("casa", Before("mi", "en"))
        val words = HashMap(brain.habits.words)
        val pairs = brain.habits.pairs.mapValues { HashMap(it.value) }
        for (before in listOf(Before("casa", "mi"), Before("hunterzz", "clave"), Before.NOTHING)) {
            brain.saw("qué", before)
            brain.unsaw("qué", before)
        }
        // Lo desconocido no se apuntó, así que tampoco se descuenta.
        brain.unsaw("hunter2zz", Before("mi", "en"))
        assertEquals(words, brain.habits.words)
        assertEquals(pairs, brain.habits.pairs)
        assertEquals(1f, brain.habits.total, 0f)
    }

    @Test fun `de lo que no se ha dejado escrito como palabra no se apunta nada`() {
        val brain = fresh()
        brain.ensurePersonal()
        brain.saw("hunter2zz", Before("es", "clave"))
        brain.saw("casa", Before("hunterzz", "clave"))
        settle(brain)
        val saved = File(context.filesDir, "habits.json").readText()
        assertFalse(saved, "hunter" in saved)
        assertTrue("casa" in saved)
    }

    @Test fun `una palabra nueva se recuerda entre sesiones, y a la segunda es suya`() {
        val first = fresh()
        first.ensurePersonal()
        first.keepWord("zurinetxo"); first.saw("zurinetxo", Before("con"))
        assertTrue(first.ownWords().isEmpty())
        settle(first)
        val second = fresh()
        second.ensurePersonal()
        assertTrue(second.ownWords().isEmpty()); assertEquals(1, second.waiting())
        assertEquals(1f, second.habits.pairs["con"]?.get("zurinetxo"))
        second.keepWord("zurinetxo"); second.saw("zurinetxo", Before("con"))
        assertEquals(listOf("zurinetxo"), second.ownWords())
        settle(second)
        val third = fresh().apply { ensurePersonal() }
        assertEquals(listOf("zurinetxo"), third.ownWords())
        assertTrue(third.sources.single { it.personal }.frequency("zurinetxo") > 0)
    }

    @Test fun `la que no vuelve en dos meses se olvida del todo`() {
        val day = (System.currentTimeMillis() / 86_400_000).toInt()
        context.filesDir.mkdirs()
        File(context.filesDir, "words.json").writeText("""{"words":{"zurine":3},"waiting":{"viejuna":[1,${day - 70},0],"elegidilla":[1,${day - 70},1],"recientilla":[1,${day - 5},0]},"untouchable":[],"hidden":[]}""")
        File(context.filesDir, "habits.json").writeText("""{"words":{"viejuna":1,"recientilla":1,"zurine":3},"pairs":{"la":{"viejuna":1,"recientilla":1},"viejuna":{"casa":1}},"fixes":{},"letters":20,"kept":0,"undone":0,"slips":[0,0,0,0],"total":5}""")
        val brain = fresh()
        brain.ensurePersonal()
        assertEquals(listOf("zurine"), brain.ownWords()); assertEquals(1, brain.waiting())
        settle(brain)
        for (name in listOf("words.json", "habits.json")) {
            val saved = File(context.filesDir, name).readText()
            assertFalse(saved, "viejuna" in saved || "elegidilla" in saved)
            assertTrue(saved, "recientilla" in saved)
        }
    }

    @Test fun `la elegida a la primera se queda si se usa, aunque sea desde la barra`() {
        val brain = fresh()
        brain.ensurePersonal()
        brain.keepWord("zurinetxo", sure = true); brain.saw("zurinetxo", Before("con"))
        brain.keepWord("txikitero", sure = true); brain.saw("txikitero", Before("un"))
        repeat(3) { brain.saw("zurinetxo", Before("con")) }
        settle(brain)
        val json = JSONObject(File(context.filesDir, "words.json").readText())
        assertTrue("$json", json.getJSONObject("words").has("zurinetxo"))
        assertTrue("$json", json.getJSONObject("waiting").has("txikitero"))
    }

    @Test fun `nada con cifras`() {
        val brain = fresh()
        brain.ensurePersonal()
        repeat(3) { brain.keepWord("hunter2zz", sure = true); brain.saw("hunter2zz", Before("es")) }
        settle(brain)
        assertEquals(0, brain.waiting() + brain.ownWords().size)
        assertFalse(context.filesDir.walk().filter { it.isFile }.any { "hunter" in it.readText() })
    }

    @Test fun `las mayusculas que pone se guardan y llegan a sus palabras`() {
        val brain = fresh()
        brain.ensurePersonal()
        repeat(2) { brain.keepWord("Zurinetxo"); brain.cased("Zurinetxo", sure = false); brain.saw("Zurinetxo", Before("con")) }
        repeat(3) { brain.cased("Pilar", sure = false); brain.saw("Pilar", Before("con")) }
        settle(brain)
        val again = fresh()
        again.ensurePersonal()
        assertEquals(listOf("Zurinetxo"), again.ownWords())
        assertEquals("Pilar", again.habits.form("pilar"))
        // Gritar o empezar a escribirla en minúscula lo deshace, no lo confunde.
        again.cased("NO", sure = false)
        assertEquals(null, again.habits.form("no"))
    }

    @Test fun `una errata apuntada deja de estarlo al cambiarla por la buena`() {
        val brain = fresh()
        brain.ensurePersonal()
        brain.keepWord("teclasdo", sure = true); brain.saw("teclasdo", Before("el"))
        assertEquals(listOf("teclasdo"), brain.ownWords())
        brain.fixed("teclasdo", "teclado", sure = true)
        assertTrue(brain.ownWords().isEmpty())
        assertEquals(null, brain.habits.words["teclasdo"])
    }

    @Test fun `una errata aprendida a la tercera tambien se va al cambiarla`() {
        val brain = fresh()
        brain.ensurePersonal()
        repeat(3) { brain.keepWord("bque"); brain.saw("bque", Before("con")) }
        assertEquals(listOf("bque"), brain.ownWords())
        brain.fixed("bque", "que", sure = true)
        assertTrue(brain.ownWords().isEmpty())
        assertEquals(null, brain.habits.words["bque"])
    }

    @Test fun `una palabra que ahora viene en el diccionario no se olvida`() {
        val day = (System.currentTimeMillis() / 86_400_000).toInt()
        context.filesDir.mkdirs()
        // Se escribió una vez con el inglés quitado, y desde que está puesto se usa a diario.
        File(context.filesDir, "words.json").writeText("""{"words":{},"waiting":{"casa":[1,${day - 70},0],"viejuna":[1,${day - 70},0]},"untouchable":[],"hidden":[]}""")
        File(context.filesDir, "habits.json").writeText("""{"words":{"casa":40,"viejuna":1},"pairs":{"mi":{"casa":30,"viejuna":1}},"fixes":{},"letters":20,"kept":0,"undone":0,"slips":[0,0,0,0],"total":50}""")
        val brain = fresh()
        brain.ensurePersonal()
        assertEquals(0, brain.waiting())
        assertEquals(mapOf("casa" to 40f), brain.habits.words)
        assertEquals(mapOf("mi" to mapOf("casa" to 30f)), brain.habits.pairs)
    }

    @Test fun `la que caduca deja de proponerse sin tener que reiniciar`() {
        val brain = fresh()
        brain.ensurePersonal()
        brain.keepWord("elegidilla", sure = true)
        assertTrue(brain.sources.any { it.personal && it.frequency("elegidilla") > 0 })
        // Pasan dos meses con el teclado siempre en marcha.
        brain.own.each { it.day -= 70 }
        Brain::class.java.getDeclaredField("tidied").apply { isAccessible = true }.setInt(brain, 0)
        brain.keepWord("otrapalabreja")
        assertTrue(brain.ownWords().isEmpty())
        assertFalse(brain.sources.any { it.personal })
    }

    @Test fun `lo olvidado y lo recien aprendido no esperan a guardarse`() {
        val brain = fresh()
        brain.ensurePersonal()
        fun saved(name: String): String { Thread.sleep(400); return File(context.filesDir, name).readText() }
        // Sin una pausa al escribir: nadie llega a llamar a saveNow.
        repeat(2) { brain.keepWord("zurinetxo"); brain.saw("zurinetxo", Before("con")) }
        assertTrue("zurinetxo" in saved("words.json"))
        settle(brain)
        assertTrue("zurinetxo" in saved("habits.json"))
        brain.forgetWord("zurinetxo")
        assertFalse("zurinetxo" in saved("words.json") || "zurinetxo" in saved("habits.json"))
    }

    @Test fun `una pausa corta guarda los toques, y las costumbres esperan a que se pare de verdad`() {
        val brain = fresh()
        brain.ensurePersonal()
        settle(brain)
        fun later(ms: Long) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); Thread.sleep(400) }
        file("portrait").delete(); file("habits").delete()
        brain.saw("casa", Before("con"))
        brain.traced(brain.portrait)
        later(1600)
        assertTrue(file("portrait").exists())
        assertFalse(file("habits").exists())
        // Seguir escribiendo no guarda nada a medias.
        brain.saw("casa", Before("una"))
        brain.traced(brain.portrait)
        later(3000)
        assertFalse(file("habits").exists())
        later(1100)
        assertEquals(2.0, JSONObject(file("habits").readText()).getJSONObject("words").getDouble("casa"), 0.0)
        // Y al esconder el teclado no se espera a nada.
        brain.saw("casa", Before("la"))
        settle(brain)
        assertEquals(3.0, JSONObject(file("habits").readText()).getJSONObject("words").getDouble("casa"), 0.0)
    }

    @Test fun `la 2_0 puede seguir leyendo lo que se guarda`() {
        val brain = fresh()
        brain.ensurePersonal()
        repeat(2) { brain.keepWord("zurine") }
        brain.keepWord("unavez"); brain.keepWord("elegidilla", sure = true)
        brain.neverCorrect("wasa", "casa")
        settle(brain)
        // Lo mismo que hacía al leer: todo lo de "words" son enteros, y solo lo que ya era suyo.
        val json = JSONObject(File(context.filesDir, "words.json").readText())
        val words = json.getJSONObject("words")
        assertEquals(mapOf("zurine" to 2), words.keys().asSequence().associateWith { words.getInt(it) })
        assertEquals("wasa", json.getJSONArray("untouchable").getString(0))
        assertEquals(0, json.getJSONArray("hidden").length())
    }

    @Test fun `lo guardado por la 2_0 se lee igual`() {
        context.filesDir.mkdirs()
        File(context.filesDir, "words.json").writeText("""{"words":{"zurine":7,"iPhono":2},"untouchable":["wasa"],"hidden":["cosa"]}""")
        File(context.filesDir, "habits.json").writeText("""{"words":{"casa":9,"zurine":7},"pairs":{"mi":{"casa":6}},"fixes":{"pexto":{"perfecto":2}},"letters":400,"kept":3,"undone":1,"slips":[1,0,2,0],"total":90}""")
        val brain = fresh()
        brain.ensurePersonal()
        assertEquals(listOf("zurine", "iPhono"), brain.ownWords())
        assertEquals(mapOf("casa" to 9f, "zurine" to 7f), brain.habits.words)
        assertEquals(6f, brain.habits.pairs["mi"]?.get("casa"))
        assertEquals("perfecto", brain.habits.fix("pexto", known = false))
        assertEquals(setOf("cosa"), brain.hidden); assertEquals(setOf("wasa"), brain.untouchable)
        assertEquals(90f, brain.habits.total, 0f)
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

    @Test fun `borrar lo aprendido borra tambien lo que quedo a medio guardar o apartado`() {
        install("words", "habits", "landscape", version = "2.0")
        for (name in listOf("words", "habits")) File(file(name).path + ".tmp").writeText(file(name).readText().dropLast(20))
        file("portrait").writeText("{\"version\":2,\"keys\":{\"a\":[1,2")
        val brain = fresh()
        brain.clearPersonal(); brain.forget()
        settle(brain)
        assertEquals(emptyList<String>(), context.filesDir.list()!!.filter { "words" in it || "habits" in it })
        assertEquals(setOf("portrait.json", "landscape.json"), device.filesDir.list()!!.filter { "portrait" in it || "landscape" in it }.toSet())
        assertEquals(0, fresh().run { portrait.stats.taps + landscape.stats.taps + vocabulary() + waiting() })
    }

    @Test fun `borrarlas tambien quita las que estaban a la espera`() {
        val brain = fresh()
        brain.ensurePersonal()
        brain.keepWord("zurinetxo"); brain.saw("zurinetxo", Before("con")); brain.cased("Zurinetxo", sure = false)
        settle(brain)
        assertTrue("Zurinetxo" in File(context.filesDir, "words.json").readText())
        brain.keepWord("otrapalabreja")
        brain.clearPersonal()
        settle(brain)
        assertEquals(0, brain.waiting() + brain.vocabulary())
        assertTrue(brain.habits.cases.isEmpty())
        assertFalse(context.filesDir.walk().filter { it.isFile }.any { it.readText().let { t -> "zurinetxo" in t.lowercase() || "otrapalabreja" in t } })
        assertEquals(0, fresh().apply { ensurePersonal() }.waiting())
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

    // --- De la 2.0 a la 2.1 --------------------------------------------------------------------

    private val all = arrayOf("portrait", "landscape", "words", "habits")

    /** Lo mismo que hay en un JSON, para compararlo sin que importe el orden. */
    private fun plain(o: Any?): Any? = when (o) {
        is JSONObject -> o.keys().asSequence().associateWith { plain(o.get(it)) }
        is JSONArray -> (0 until o.length()).map { plain(o.get(it)) }
        is Number -> o.toDouble()
        else -> o
    }

    /** Todo lo de [old] está en [new] y vale igual; en [new] puede haber cosas que antes no se guardaban. */
    private fun kept(name: String, old: JSONObject, new: JSONObject) {
        for (key in old.keys()) assertEquals("$name.$key", plain(old.get(key)), plain(new.get(key)))
    }

    @Test fun `todo lo que guardo la 2_0 sigue igual al leerlo, al usarlo y al volver a guardarlo`() {
        install(*all, version = "2.0")
        val brain = fresh()
        val habits = original("habits", "2.0")
        assertEquals(plain(habits.getJSONObject("words")), brain.habits.words.mapValues { it.value.toDouble() })
        assertEquals(setOf("zurinetxo", "gatzaga", "garzaga"), brain.ownWords().toSet())
        val own = brain.sources.single { it.personal }
        for (word in brain.ownWords()) assertTrue(word, own.frequency(word) > 0)
        assertEquals(listOf("pexto" to "perfecto"), brain.ownFixes())
        // Se guarda todo otra vez sin haber aprendido nada más.
        brain.portrait.dirty = true; brain.landscape.dirty = true
        brain.forgetFix("nadadenada")
        brain.neverCorrect("wasa", "casa"); brain.hideWord("cosilla")
        settle(brain)
        for (name in listOf("portrait", "landscape")) kept(name, original(name, "2.0"), JSONObject(file(name).readText()))
        kept("habits", habits.apply { put("undone", getDouble("undone") + 1) }, JSONObject(file("habits").readText()))
        kept("words", original("words", "2.0").apply { remove("hidden") }, JSONObject(file("words").readText()))
        // Y otra vuelta más: lo que se lee de la 2.1 es lo que se guardó.
        val again = fresh()
        assertEquals(brain.habits.words, again.habits.words); assertEquals(brain.habits.pairs, again.habits.pairs)
        assertEquals(brain.habits.fixes, again.habits.fixes); assertEquals(brain.habits.letters, again.habits.letters, 0f)
        assertEquals(brain.untouchable, again.untouchable); assertEquals(setOf("cosa", "cosilla"), again.hidden)
    }

    @Test fun `guardar y leer no cambia nada de lo nuevo`() {
        install(*all, version = "2.0")
        val brain = fresh()
        var before = Before("mañana")
        for (word in List(60) { "vamos a Gatzaga con Zurinetxo y sus txikiteros" }.joinToString(" ").split(' ') + "unavezsola") {
            brain.keepWord(word); if (word[0].isUpperCase()) brain.cased(word, sure = false)
            brain.saw(word, before)
            before = Before(word.lowercase(), before.first)
        }
        settle(brain)
        val again = fresh()
        fun words(b: Brain) = ArrayList<String>().also { list -> b.own.each { list += "${it.form} ${it.times} ${it.settled || it.known} ${if (it.settled) 0 else it.day}" } }.toSet()
        assertEquals(words(brain), words(again))
        assertEquals(brain.habits.cases, again.habits.cases); assertEquals(brain.habits.total, again.habits.total, 0f)
        for ((word, n) in brain.habits.recent()) assertEquals(word, n, again.habits.recent()[word] ?: 0f, 0.051f)
        assertTrue("${again.ownWords()}", again.ownWords().containsAll(listOf("Gatzaga", "Zurinetxo", "txikiteros"))); assertEquals(1, again.waiting())
    }

    @Test fun `un archivo a medias, vacio o de otra cosa no se lleva por delante a los demas`() {
        val broken = listOf<(String) -> String>({ "" }, { it.take(it.length / 2) }, { "{}" }, { "[]" }, { it.dropLast(1) }, { "\u0000".repeat(it.length) })
        for ((i, harm) in broken.withIndex()) for (bad in all) {
            install(*all, version = "2.0")
            file(bad).writeText(harm(file(bad).readText()))
            // Y lo que deja a medias quien se muere guardando.
            for (name in all) File(file(name).path + ".tmp").writeText("{\"version\":2,\"ke")
            val brain = fresh()
            val where = "$bad, caso $i"
            assertTrue(where, brain.sources.isNotEmpty())
            if (bad != "portrait") assertEquals(where, 3757, brain.portrait.stats.taps)
            if (bad != "landscape") assertEquals(where, 883, brain.landscape.stats.taps)
            if (bad != "words") assertEquals(where, 3, brain.ownWords().size)
            if (bad != "habits") assertEquals(where, 336, brain.habits.words.size)
            // Se puede seguir escribiendo, y lo siguiente se guarda bien.
            repeat(2) { brain.keepWord("txikitero"); brain.saw("txikitero", Before("un")) }
            brain.portrait.dirty = true
            settle(brain)
            val again = fresh()
            assertTrue(where, "txikitero" in again.ownWords())
            assertEquals(where, 2f, again.habits.words["txikitero"])
            if (bad != "words") assertEquals(where, 4, again.ownWords().size)
        }
    }
}
