package io.github.ignaciopmon.meaculpa.ime

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.app.MicActivity
import java.util.Locale

/**
 * Escribir por voz con el reconocimiento de Android: una frase detrás de otra hasta que se toca otra
 * vez el micrófono, se escribe algo o pasa un rato sin oír nada.
 */
class Dictation(private val context: Context, private val desk: Desk, private val listener: Listener) {
    interface Listener {
        fun onListening(on: Boolean)
        /** La frase tal como se entiende hasta ahora; con [done] ya no cambia. */
        fun onHeard(text: String, done: Boolean)
        /** No hay reconocimiento de voz, pero sí un teclado que escribe lo que oye. */
        fun onVoiceKeyboard(id: String, subtype: InputMethodSubtype)
    }

    enum class Answer { GRANTED, DENIED, /** Android ya ni lo pregunta. */ BLOCKED }

    private val main = Handler(Looper.getMainLooper())
    private var session: Session? = null
    /** El permiso solo se puede dar ya en los ajustes de Android, y se ha avisado. */
    private var blocked = false
    /** El reconocimiento sin conexión no tiene el idioma: se usa el otro. */
    private var offline = true

    fun toggle() = if (session != null) stop() else start()

    /** Deja de escuchar y da por bueno lo oído. */
    fun stop() {
        val heard = (session ?: return).partial
        leave()
        if (heard.isNotEmpty()) listener.onHeard(heard, true)
    }

    /** Deja de escuchar sin tocar el texto: el cursor ya está en otro sitio. */
    fun leave() {
        val last = session ?: return
        session = null
        main.removeCallbacksAndMessages(null)
        last.release()
        listener.onListening(false)
    }

    /** Al volver de pedir el permiso: escucha ya o explica por qué no puede. */
    fun resume() {
        val (answer, at) = answered ?: return
        answered = null
        // Si se fue a otra parte, no va a encenderse el micrófono solo la próxima vez que escriba.
        if (SystemClock.uptimeMillis() - at > FRESH) return
        blocked = answer == Answer.BLOCKED
        when (answer) {
            Answer.GRANTED -> start()
            Answer.DENIED -> say(R.string.voice_denied)
            Answer.BLOCKED -> say(R.string.voice_blocked)
        }
    }

    private fun start() {
        val editor = desk.editor ?: return
        when {
            EditorTarget.isPassword(editor) -> say(R.string.voice_password)
            !hasOffline() && !SpeechRecognizer.isRecognitionAvailable(context) -> useVoiceKeyboard()
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> askPermission()
            else -> {
                val new = Session()
                session = new
                listener.onListening(true)
                new.begin()
            }
        }
    }

    private fun say(text: Int) = desk.say(context.getString(text))

    private fun hasOffline() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    private fun askPermission() {
        if (!context.getSystemService(UserManager::class.java).isUserUnlocked) return say(R.string.voice_locked)
        if (blocked) {
            blocked = false
            desk.launch(Intent(ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            return
        }
        // Sin esconder el teclado, para que siga ahí al volver.
        context.startActivity(Intent(context, MicActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
    }

    private fun useVoiceKeyboard() {
        val manager = context.getSystemService(InputMethodManager::class.java)
        for (method in manager.enabledInputMethodList) {
            if (method.packageName == context.packageName) continue
            val voice = manager.getEnabledInputMethodSubtypeList(method, true).firstOrNull { it.mode == "voice" } ?: continue
            return listener.onVoiceKeyboard(method.id, voice)
        }
        say(R.string.voice_none)
    }

    private inner class Session : RecognitionListener {
        var partial = ""; private set
        private var recognizer: SpeechRecognizer? = null
        private var local = false
        private var heard = false
        private var retries = 0
        private val silence = Runnable { stop() }

        /** Los mensajes de la tira duran poco: se repite mientras se escucha. */
        private val prompt = object : Runnable {
            override fun run() {
                say(if (heard) R.string.voice_listening else R.string.voice_speak)
                main.postDelayed(this, PROMPT)
            }
        }

        fun begin() {
            prompt.run()
            keepWaiting()
            listen()
        }

        fun release() {
            val old = recognizer ?: return
            recognizer = null
            // Si el servicio de reconocimiento se ha caído, cerrarlo también falla.
            runCatching { old.cancel() }
            runCatching { old.destroy() }
        }

        private fun listen() {
            if (session !== this) return
            runCatching {
                val r = recognizer ?: create().also { recognizer = it; it.setRecognitionListener(this) }
                r.startListening(request())
            }.onFailure { fail(R.string.voice_server) }
        }

        private fun listenSoon(delay: Long) { main.postDelayed({ listen() }, delay) }

        private fun create(): SpeechRecognizer {
            local = offline && hasOffline() || !SpeechRecognizer.isRecognitionAvailable(context)
            return if (local && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            else SpeechRecognizer.createSpeechRecognizer(context)
        }

        private fun keepWaiting() {
            main.removeCallbacks(silence)
            main.postDelayed(silence, SILENCE)
        }

        private fun hear(text: String, done: Boolean) {
            partial = if (done) "" else text
            retries = 0
            keepWaiting()
            if (!heard) {
                heard = true
                main.removeCallbacks(prompt)
                prompt.run()
            }
            listener.onHeard(text, done)
        }

        private fun fail(message: Int) {
            stop()
            say(message)
        }

        private fun retry(message: Int) {
            if (++retries > RETRIES) return fail(message)
            release()
            listenSoon(300)
        }

        private fun best(results: Bundle?) = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()

        override fun onBeginningOfSpeech() { if (session === this) keepWaiting() }

        override fun onPartialResults(partialResults: Bundle?) {
            if (session !== this) return
            best(partialResults).let { if (it.isNotEmpty()) hear(it, false) }
        }

        override fun onResults(results: Bundle?) {
            if (session !== this) return
            // Algunos reconocedores acaban con un resultado vacío aunque hayan ido dando la frase.
            best(results).ifEmpty { partial }.let { if (it.isNotEmpty()) hear(it, true) }
            listen()
        }

        override fun onError(error: Int) {
            if (session !== this) return
            if (partial.isNotEmpty()) hear(partial, true)
            when (error) {
                // Nadie ha dicho nada: se sigue esperando hasta que se acabe el tiempo.
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> listenSoon(100)
                SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> retry(R.string.voice_server)
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> retry(R.string.voice_busy)
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> otherRecognizer(error)
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> fail(R.string.voice_network)
                SpeechRecognizer.ERROR_AUDIO -> fail(R.string.voice_audio)
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> fail(R.string.voice_recognizer_permission)
                SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> fail(R.string.voice_too_many)
                else -> fail(R.string.voice_server)
            }
        }

        private fun otherRecognizer(error: Int) {
            if (!local || !SpeechRecognizer.isRecognitionAvailable(context)) return fail(R.string.voice_language)
            // Se pide el idioma para otra vez y mientras tanto se usa el reconocimiento normal.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) {
                runCatching { recognizer?.triggerModelDownload(request()) }
            }
            offline = false
            release()
            listen()
        }

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun request() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, language(desk.settings.languages, phoneLocales()))
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Con puntuación, pero sin que el punto final aparezca y desaparezca mientras se habla.
            putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_LATENCY)
            putExtra(RecognizerIntent.EXTRA_HIDE_PARTIAL_TRAILING_PUNCTUATION, true)
            putExtra(RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS, false)
        }
    }

    private fun phoneLocales() = Resources.getSystem().configuration.locales.let { all -> (0 until all.size()).map { all[it] } }

    companion object {
        /** Sin oír nada durante este tiempo, se apaga solo. */
        private const val SILENCE = 8_000L
        private const val PROMPT = 2_500L
        private const val RETRIES = 3
        private const val FRESH = 5_000L

        /** Lo que se contestó en [MicActivity], y cuándo. */
        private var answered: Pair<Answer, Long>? = null

        fun answer(answer: Answer) { answered = answer to SystemClock.uptimeMillis() }

        /** El idioma principal del teclado, con el acento del móvil si es el mismo. */
        fun language(keyboard: Set<String>, phone: List<Locale>): String {
            val main = Settings.LANGUAGES.firstOrNull { it in keyboard } ?: Settings.LANGUAGES[0]
            // Regiones como «419» (toda Latinoamérica) no las conocen los reconocedores.
            val region = phone.firstOrNull { it.language == main && it.country.length == 2 }?.country
            return "$main-" + (region ?: when (main) { "en" -> "US"; "pt" -> "BR"; else -> "ES" })
        }
    }
}
