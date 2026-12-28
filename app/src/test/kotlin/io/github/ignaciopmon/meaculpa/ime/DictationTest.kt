package io.github.ignaciopmon.meaculpa.ime

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.os.Looper
import android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodInfo
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.app.MicActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowInputMethodManager
import org.robolectric.shadows.ShadowSpeechRecognizer
import java.time.Duration
import java.util.Locale

/** Los subtipos activados de un teclado; el de Robolectric no los sabe. */
@Implements(InputMethodManager::class)
class ShadowKeyboards : ShadowInputMethodManager() {
    @Implementation fun getEnabledInputMethodSubtypeList(method: InputMethodInfo, implicit: Boolean): List<InputMethodSubtype> =
        (0 until method.subtypeCount).map(method::getSubtypeAt)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "es-rES", shadows = [ShadowKeyboards::class])
class DictationTest : Desk, Dictation.Listener {
    private lateinit var app: Application
    private lateinit var dictation: Dictation
    private val heard = ArrayList<String>()
    private val said = ArrayList<String>()
    private val launched = ArrayList<Intent>()
    private var listening = false
    private var voiceKeyboard = ""

    override val settings by lazy { Settings(app) }
    override val palette get() = error("no se dibuja nada")
    override val editor = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }
    override val remembers = true
    override fun show(place: Place) = Unit
    override fun run(shortcut: Shortcut) = Unit
    override fun edit(action: Edit) = Unit
    override fun insert(text: String) = Unit
    override fun backspace(repeating: Boolean) = Unit
    override fun say(text: String) { said += text }
    override fun launch(intent: Intent) { launched += intent }

    override fun onListening(on: Boolean) { listening = on }
    /** Lo definitivo, con un punto al final para distinguirlo. */
    override fun onHeard(text: String, done: Boolean) { heard += if (done) "$text." else text }
    override fun onVoiceKeyboard(id: String, subtype: InputMethodSubtype) { voiceKeyboard = "$id ${subtype.mode}" }

    @Before fun prepare() {
        app = org.robolectric.RuntimeEnvironment.getApplication()
        ShadowSpeechRecognizer.reset()
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(false)
        dictation = Dictation(app, this, this)
    }

    private fun allow() = shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)

    /** Instala un reconocimiento de voz normal, de los que usan la red. */
    private fun install() {
        val name = ComponentName("com.otra.app", "Oido")
        shadowOf(app.packageManager).addServiceIfNotPresent(name)
        shadowOf(app.packageManager).addIntentFilterForService(name, IntentFilter(RecognitionService.SERVICE_INTERFACE))
    }

    private fun ready() { allow(); install() }
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private val latest get() = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
    private val ear get() = shadowOf(latest)
    private fun words(text: String) = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text, "otra cosa")) }
    private fun text(id: Int) = app.getString(id)

    @Test fun `una frase detras de otra hasta tocar otra vez`() {
        ready()
        dictation.toggle(); pass(10)
        assertTrue(listening)
        val asked = ear.lastRecognizerIntent
        assertEquals("es-ES", asked.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
        assertTrue(asked.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false))
        ear.triggerOnPartialResults(words("hola"))
        ear.triggerOnPartialResults(words("hola qué"))
        ear.triggerOnResults(words("hola qué tal")); pass(200)
        assertTrue("sigue escuchando", listening)
        ear.triggerOnPartialResults(words("bien"))
        dictation.toggle()
        assertFalse(listening)
        assertEquals("lo que quedaba a medias se da por bueno", listOf("hola", "hola qué", "hola qué tal.", "bien", "bien."), heard)
        assertTrue("el reconocedor se libera", ear.isDestroyed)
        pass(20_000)
        assertEquals(5, heard.size)
    }

    @Test fun `el aviso de hablar no se apaga mientras no se oye nada`() {
        ready()
        dictation.toggle()
        assertEquals(listOf(text(R.string.voice_speak)), said)
        pass(6_000)
        assertEquals(3, said.size)
        assertEquals(setOf(text(R.string.voice_speak)), said.toSet())
        ear.triggerOnPartialResults(words("ya"))
        assertEquals(text(R.string.voice_listening), said.last())
        dictation.stop()
        val before = said.size
        pass(10_000)
        assertEquals(before, said.size)
    }

    @Test fun `se apaga solo tras ocho segundos de silencio`() {
        ready()
        dictation.toggle(); pass(5_000)
        ear.triggerOnPartialResults(words("hola")); pass(7_900)
        assertTrue("oír algo vuelve a dar tiempo", listening)
        pass(200)
        assertFalse(listening)
        assertEquals(listOf("hola", "hola."), heard)
        // Que el reconocedor se canse antes no lo para.
        dictation.toggle(); pass(10)
        ear.triggerOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT); pass(1_000)
        ear.triggerOnError(SpeechRecognizer.ERROR_NO_MATCH); pass(1_000)
        assertTrue(listening)
        pass(6_100)
        assertFalse(listening)
        assertEquals("callarse no es un error", setOf(text(R.string.voice_speak), text(R.string.voice_listening)), said.toSet())
    }

    @Test fun `un final vacio no borra lo que se habia oido`() {
        ready()
        dictation.toggle(); pass(10)
        ear.triggerOnPartialResults(words("hola"))
        ear.triggerOnResults(Bundle())
        assertEquals(listOf("hola", "hola."), heard)
        ear.triggerOnPartialResults(words("adiós"))
        ear.triggerOnError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals(listOf("hola", "hola.", "adiós", "adiós."), heard)
    }

    @Test fun `dejarlo sin tocar el texto no escribe nada mas`() {
        ready()
        dictation.toggle(); pass(10)
        val old = ear
        old.triggerOnPartialResults(words("hola"))
        dictation.leave()
        assertFalse(listening)
        old.triggerOnResults(words("hola qué tal")); pass(1_000)
        assertEquals(listOf("hola"), heard)
        assertTrue(old.isDestroyed)
    }

    @Test fun `cada fallo con su mensaje`() {
        ready()
        val messages = mapOf(
            SpeechRecognizer.ERROR_NETWORK to R.string.voice_network, SpeechRecognizer.ERROR_NETWORK_TIMEOUT to R.string.voice_network,
            SpeechRecognizer.ERROR_AUDIO to R.string.voice_audio, SpeechRecognizer.ERROR_SERVER to R.string.voice_server,
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS to R.string.voice_recognizer_permission,
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS to R.string.voice_too_many,
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED to R.string.voice_language, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE to R.string.voice_language,
            99 to R.string.voice_server,
        )
        for ((error, message) in messages) {
            dictation.toggle(); pass(10)
            ear.triggerOnError(error)
            assertFalse("$error", listening)
            assertTrue("$error", ear.isDestroyed)
            assertEquals("$error", text(message), said.last())
        }
        assertTrue(heard.isEmpty())
    }

    @Test fun `si esta ocupado insiste unas pocas veces con otro reconocedor`() {
        ready()
        dictation.toggle(); pass(10)
        val first = latest
        repeat(3) { ear.triggerOnError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY); assertTrue(listening); pass(400) }
        assertTrue(first !== latest && shadowOf(first).isDestroyed)
        ear.triggerOnError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        assertFalse(listening)
        assertEquals(text(R.string.voice_busy), said.last())
    }

    @Test fun `primero sin conexion y, si no tiene el idioma, el normal`() {
        ready()
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        dictation.toggle(); pass(10)
        val local = latest
        ear.triggerOnError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE); pass(10)
        assertTrue(listening)
        assertTrue(shadowOf(local).isDestroyed)
        assertEquals("pide que se descargue", "es-ES", shadowOf(local).latestModelDownloadIntent!!.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
        assertTrue(local !== latest)
        ear.triggerOnResults(words("hola"))
        assertEquals(listOf("hola."), heard)
        // La próxima vez ya no lo intenta sin conexión.
        dictation.stop(); dictation.toggle(); pass(10)
        ear.triggerOnError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
        assertFalse(listening)
    }

    @Test fun `basta con el reconocimiento sin conexion`() {
        allow()
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        dictation.toggle(); pass(10)
        assertTrue(listening)
        ear.triggerOnError(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED)
        assertEquals(text(R.string.voice_language), said.last())
    }

    @Test fun `en contrasenas no escucha nunca`() {
        ready()
        for (type in listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
        )) {
            editor.inputType = type
            dictation.toggle(); pass(10)
            assertFalse(listening)
            assertNull(latest)
            assertEquals(text(R.string.voice_password), said.last())
        }
    }

    // --- El permiso ------------------------------------------------------------------------------------

    private fun ask(granted: Boolean, after: Long) {
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(MicActivity::class.java.name, intent.component!!.className)
        val controller = Robolectric.buildActivity(MicActivity::class.java, intent).setup()
        val request = shadowOf(controller.get()).lastRequestedPermission
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO), request.requestedPermissions.toList())
        pass(after)
        if (granted) allow()
        controller.get().onRequestPermissionsResult(request.requestCode, request.requestedPermissions, intArrayOf(if (granted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED))
        assertTrue(controller.get().isFinishing)
    }

    @Test fun `el manifiesto declara el permiso y la pantalla que lo pide, solo para la app`() {
        val declared = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions!!
        assertTrue(Manifest.permission.RECORD_AUDIO in declared)
        assertFalse(app.packageManager.getActivityInfo(ComponentName(app, MicActivity::class.java), 0).exported)
    }

    @Test fun `pide el permiso la primera vez y al darlo empieza`() {
        install()
        dictation.toggle()
        assertFalse(listening)
        ask(granted = true, after = 2_000)
        dictation.resume(); pass(10)
        assertTrue(listening)
        dictation.stop()
        dictation.resume()
        assertFalse("solo una vez", listening)
    }

    @Test fun `si se deniega lo explica y lo vuelve a pedir`() {
        install()
        dictation.toggle()
        ask(granted = false, after = 2_000)
        dictation.resume()
        assertEquals(text(R.string.voice_denied), said.last())
        dictation.toggle()
        assertEquals(MicActivity::class.java.name, shadowOf(app).nextStartedActivity.component!!.className)
        assertTrue(launched.isEmpty())
    }

    @Test fun `denegado para siempre, el siguiente toque abre los ajustes`() {
        install()
        dictation.toggle()
        ask(granted = false, after = 50)
        dictation.resume()
        assertEquals(text(R.string.voice_blocked), said.last())
        dictation.toggle()
        assertEquals(ACTION_APPLICATION_DETAILS_SETTINGS, launched.single().action)
        assertEquals("package:${app.packageName}", launched.single().dataString)
        assertFalse(listening)
    }

    @Test fun `el microfono no se enciende solo mucho despues de dar el permiso`() {
        install()
        dictation.toggle()
        ask(granted = true, after = 2_000)
        pass(60_000)
        dictation.resume(); pass(10)
        assertFalse(listening)
    }

    // --- Sin reconocimiento --------------------------------------------------------------------------------

    /** Un teclado activado con subtipos de [modes]; el constructor que los admite no es público. */
    private fun keyboard(owner: String, vararg modes: String): InputMethodInfo {
        val service = ServiceInfo().apply { packageName = owner; name = "Teclado"; applicationInfo = ApplicationInfo().apply { packageName = owner } }
        val subtypes = modes.map { InputMethodSubtype.InputMethodSubtypeBuilder().setSubtypeMode(it).build() }
        return InputMethodInfo::class.java.getDeclaredConstructor(
            ResolveInfo::class.java, Boolean::class.java, String::class.java, List::class.java, Int::class.java, Boolean::class.java,
        ).apply { isAccessible = true }.newInstance(ResolveInfo().apply { serviceInfo = service }, false, null, subtypes, 0, false)
    }

    @Test fun `sin reconocimiento pasa al teclado de voz o lo dice`() {
        allow()
        dictation.toggle()
        assertEquals(text(R.string.voice_none), said.last())
        val manager = shadowOf(app.getSystemService(InputMethodManager::class.java))
        manager.setEnabledInputMethodInfoList(listOf(keyboard(app.packageName, "keyboard"), keyboard("com.otra", "keyboard")))
        dictation.toggle()
        assertEquals(2, said.size)
        manager.setEnabledInputMethodInfoList(listOf(keyboard("com.otra", "keyboard"), keyboard("com.voz", "voice")))
        dictation.toggle()
        assertEquals("com.voz/Teclado voice", voiceKeyboard)
        assertEquals(2, said.size)
        assertFalse(listening)
    }

    @Test fun `el idioma es el del teclado con el acento del movil`() {
        val mexico = listOf(Locale("en", "GB"), Locale("es", "MX"))
        assertEquals("es-MX", Dictation.language(setOf("es", "en"), mexico))
        assertEquals("en-GB", Dictation.language(setOf("en"), mexico))
        assertEquals("pt-BR", Dictation.language(setOf("pt"), mexico))
        assertEquals("es-ES", Dictation.language(setOf("es"), listOf(Locale("ca", "ES"))))
        assertEquals("es-ES", Dictation.language(setOf("en", "es"), listOf(Locale("es", "419"))))
        assertEquals("es-ES", Dictation.language(emptySet(), emptyList()))
    }
}
