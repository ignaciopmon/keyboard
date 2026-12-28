package io.github.ignaciopmon.meaculpa.ime

import android.app.DownloadManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import com.google.mlkit.common.sdkinternal.MlKitContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDownloadManager
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35])
class TranslatorTest {
    private fun polish(source: String, translation: String, language: String = "en") = Interpreter.polish(source, translation, language)

    @Test fun `la mayuscula del principio es la de quien escribe`() {
        assertEquals("hello friend", polish("hola amigo", "Hello friend"))
        assertEquals("Hello friend", polish("Hola amigo", "hello friend"))
        assertEquals("¿How are you?", polish("¿Cómo estás?", "¿how are you?"))
        assertEquals("I want to go", polish("quiero ir", "I want to go"))
        assertEquals("USA is far", polish("eeuu está lejos", "USA is far"))
        assertEquals("Haus", polish("casa", "Haus", "de"))
        assertEquals("İyi", polish("Bien", "iyi", "tr"))
        assertEquals("2 houses", polish("2 casas", "2 houses"))
        assertEquals("مرحبا", polish("Hola", "مرحبا", "ar"))
    }

    @Test fun `el punto final es el de quien escribe`() {
        assertEquals("I'm going", polish("voy", "I'm going."))
        assertEquals("I'm going.", polish("Voy.", "I'm going"))
        assertEquals("Are you coming?", polish("¿Vienes?", "Are you coming"))
        assertEquals("Are you coming?", polish("¿Vienes", "Are you coming?"))
        assertEquals("at 5 p.m.", polish("a las 5 de la tarde", "at 5 p.m."))
        assertEquals("well...", polish("bueno", "well..."))
        assertEquals("well...", polish("bueno...", "well..."))
        assertEquals("你好。", polish("Hola.", "你好", "zh"))
        assertEquals("你好", polish("hola", "你好。", "zh"))
        assertEquals("كيف حالك؟", polish("¿Qué tal?", "كيف حالك", "ar"))
        assertEquals("", polish("hola", " "))
    }

    @Test fun `el espacio entre frases`() {
        assertTrue(Interpreter.needsSpace("a", "Hello"))
        assertTrue(Interpreter.needsSpace(".", "¿Qué"))
        assertFalse(Interpreter.needsSpace("", "Hello"))
        assertFalse(Interpreter.needsSpace(" ", "Hello"))
        assertFalse(Interpreter.needsSpace("\n", "Hello"))
        assertFalse(Interpreter.needsSpace("(", "Hello"))
        assertFalse(Interpreter.needsSpace("a", ", y"))
        assertFalse(Interpreter.needsSpace("好", "你好"))
    }

    /** Sin llegar a traducir: aquí no hay motor nativo, y sin R8 la biblioteca saldría a Internet. */
    @Test fun `ML Kit arranca a mano y no guarda estadisticas`() {
        val app = RuntimeEnvironment.getApplication()
        assertTrue("el proveedor no debe estar en el manifiesto",
            app.packageManager.getPackageInfo(app.packageName, android.content.pm.PackageManager.GET_PROVIDERS).providers.isNullOrEmpty())
        val translator = MlKitTranslator(app)
        assertEquals(59, translator.languages.size)
        assertEquals("Afrikáans", translator.languages.first().name)
        assertEquals("Español", translator.languages.first { it.code == "es" }.name)
        assertTrue(translator.size(setOf("es")) in 30..45)
        assertTrue(translator.languages.all { it.code == "en" || translator.size(setOf(it.code)) in 25..60 })

        var missing: Set<String>? = null
        translator.missing(setOf("es", "en", "fr")) { missing = it }
        wait { missing != null }
        assertEquals(setOf("es", "fr"), missing)

        translator.rest()
        Thread.sleep(500)
        // La cola de estadísticas de la biblioteca, que existe pero debe estar vacía.
        for (name in app.databaseList().filter { "datatransport" in it && "journal" !in it }) {
            app.openOrCreateDatabase(name, 0, null).use { queue ->
                queue.rawQuery("SELECT COUNT(*) FROM events", null).use { it.moveToFirst(); assertEquals("no se guarda ninguna", 0, it.getInt(0)) }
            }
        }
    }

    /** El de Robolectric deja lo encargado en un estado que no existe, y ML Kit lo da por fallido. */
    @Implements(DownloadManager::class)
    class Downloads : ShadowDownloadManager() {
        @Implementation public override fun enqueue(request: DownloadManager.Request): Long {
            shadowOf(request).status = DownloadManager.STATUS_PENDING
            return super.enqueue(request)
        }
    }

    @Config(shadows = [Downloads::class])
    @Test fun `si ahora se aceptan datos moviles no se sigue esperando al wifi`() {
        val app = RuntimeEnvironment.getApplication()
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        val mobile = ShadowNetworkCapabilities.newInstance().also { shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) }
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, mobile)
        val android = shadowOf(app.getSystemService(DownloadManager::class.java))
        fun asked() = (0L..9L).mapNotNull { android.getRequest(it) }.map { shadowOf(it) }

        MlKitTranslator(app).download(setOf("fr"), onlyWifi = true) { }
        wait { asked().isNotEmpty() }
        assertEquals(DownloadManager.Request.NETWORK_WIFI, asked().single().allowedNetworkTypes)
        asked().single().status = DownloadManager.STATUS_PAUSED

        // Al reiniciar el móvil Android recuerda la descarga, pero la biblioteca empieza de cero.
        ReflectionHelpers.setStaticField(MlKitContext::class.java, "zzb", null)
        MlKitTranslator(app).download(setOf("fr"), onlyWifi = false) { }
        wait { asked().singleOrNull()?.allowedNetworkTypes == ANY_NETWORK }
        // Y sigue ahí: no era una pasajera que ML Kit retira enseguida.
        Thread.sleep(300)
        assertEquals(ANY_NETWORK, asked().single().allowedNetworkTypes)

        // Otra vez lo mismo. La biblioteca recuerda por qué servidor iba, y ya ha pasado por los dos.
        val before = asked().single()
        before.status = DownloadManager.STATUS_PAUSED
        ReflectionHelpers.setStaticField(MlKitContext::class.java, "zzb", null)
        var trouble: Trouble? = null
        MlKitTranslator(app).download(setOf("fr"), onlyWifi = false) { trouble = it }
        wait { trouble != null || asked().singleOrNull().let { it != null && it !== before } }
        assertEquals("se vuelve a bajar", null, trouble)
        assertEquals(1, asked().size)
    }

    private fun wait(done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!done() && System.currentTimeMillis() < deadline) { Thread.sleep(10); shadowOf(Looper.getMainLooper()).idle() }
        assertTrue("no ha contestado", done())
    }

    private companion object { const val ANY_NETWORK = -1 }
}
