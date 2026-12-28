package io.github.ignaciopmon.meaculpa.ime

import android.app.DownloadManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.MlKit
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import org.json.JSONObject
import java.text.Collator
import java.util.Locale
import com.google.mlkit.nl.translate.R as Models
import com.google.mlkit.nl.translate.Translator as Client

/** Un idioma que se sabe traducir, con su nombre en español. */
class Language(val code: String, val name: String)

enum class Network { NONE, METERED, FREE }

enum class Trouble { NETWORK, SPACE, OTHER }

/**
 * Quien traduce. Cada idioma es un modelo aparte que hay que bajar una vez; después se traduce sin
 * salir del móvil. Se usa desde el hilo principal, y las respuestas llegan a él.
 */
interface Translator {
    /** Por orden alfabético. */
    val languages: List<Language>
    val network: Network

    /** Cuáles de [languages] hay que bajar antes de usarlos; null si ni siquiera se puede saber. */
    fun missing(languages: Set<String>, then: (Set<String>?) -> Unit)
    /** Lo que ocupan, en megas. */
    fun size(models: Set<String>): Int
    /** Baja [models]; si ya se estaban bajando, espera a que acaben. */
    fun download(models: Set<String>, onlyWifi: Boolean, then: (Trouble?) -> Unit)
    fun isDownloading(models: Set<String>): Boolean
    /** De 0 a 1; null mientras se espera a tener conexión. */
    fun progress(): Float?
    fun cancel(models: Set<String>)

    /** Null si no se ha podido traducir. */
    fun translate(text: String, from: String, to: String, then: (String?) -> Unit)
    /** Suelta la memoria del modelo en cuanto acabe lo que tenga a medias. */
    fun rest()

    companion object {
        private var shared: Translator? = null

        fun of(context: Context) = shared ?: MlKitTranslator(context.applicationContext).also { shared = it }

        /** Para las pruebas: pone a otro en su lugar. */
        internal fun replace(translator: Translator?) { shared = translator }
    }
}

/**
 * La traducción de Google que funciona dentro del móvil. ML Kit no arranca con el teclado, sino la
 * primera vez que se traduce: así no pesa a quien no la usa ni hace nada antes del primer
 * desbloqueo, cuando sus archivos aún están cifrados.
 */
class MlKitTranslator(private val context: Context) : Translator {
    private val manager by lazy {
        // Lanza una excepción si ya estaba en marcha.
        try { MlKit.initialize(context) } catch (_: IllegalStateException) { }
        RemoteModelManager.getInstance()
    }
    private var client: Client? = null
    private var pair = ""
    private var working = 0
    private var resting = false
    private val downloading = HashSet<String>()

    override val languages by lazy {
        val spanish = Locale.forLanguageTag("es")
        TranslateLanguage.getAllLanguages()
            .map { Language(it, Locale.forLanguageTag(it).getDisplayLanguage(spanish).replaceFirstChar { c -> c.titlecase(spanish) }) }
            .sortedWith(compareBy(Collator.getInstance(spanish)) { it.name })
    }

    override val network: Network
        get() {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            val now = manager.getNetworkCapabilities(manager.activeNetwork)
            return when {
                now?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true -> Network.NONE
                now.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) -> Network.FREE
                else -> Network.METERED
            }
        }

    private fun model(code: String) = TranslateRemoteModel.Builder(code).build()

    override fun missing(languages: Set<String>, then: (Set<String>?) -> Unit) {
        safely({ manager.getDownloadedModels(TranslateRemoteModel::class.java) }) { models ->
            // Todo pasa por el inglés, que viene de serie.
            then(models?.let { languages - TranslateLanguage.ENGLISH - it.map { model -> model.language }.toSet() })
        }
    }

    /** Lo que pesa cada descarga según la propia biblioteca, por parejas con el inglés: "en_es", "de_en". */
    private val sizes by lazy {
        runCatching {
            val all = JSONObject(context.resources.openRawResource(Models.raw.translate_models_metadata).bufferedReader().use { it.readText() })
                .getJSONObject("PKG_HIGH")
            all.keys().asSequence().associateWith { all.getJSONObject(it).getLong("DL_SZ") }
        }.getOrDefault(emptyMap())
    }

    override fun size(models: Set<String>) = models.sumOf {
        val name = listOf("en", if (it == TranslateLanguage.HEBREW) "iw" else it).sorted().joinToString("_")
        ((sizes[name] ?: TYPICAL_SIZE) / 1_000_000).toInt()
    }

    override fun download(models: Set<String>, onlyWifi: Boolean, then: (Trouble?) -> Unit) {
        val joining = isDownloading(models)
        trouble(models)?.takeIf { !joining && !(onlyWifi && it == Trouble.NETWORK) }?.let { return then(it) }
        // Parada de antes de reiniciar el móvil, puede ser que espere al wifi, y ML Kit se quedaría con ella.
        if (!joining && !onlyWifi && progress() == null) cancel(models)
        // ML Kit sigue por el servidor siguiente al último que probó, aunque fuera antes de reiniciar.
        // Si ya había pasado por los dos, no volvería a bajar nada nunca.
        if (downloading.isEmpty()) context.getSharedPreferences(ATTEMPTS, Context.MODE_PRIVATE).edit().clear().apply()
        if (!joining) arriving = false
        downloading += models
        val conditions = DownloadConditions.Builder().apply { if (onlyWifi) requireWifi() }.build()
        safely({ Tasks.whenAll(models.map { manager.download(model(it), conditions) }).continueWith { it.isSuccessful } }) { done ->
            downloading -= models
            // ML Kit falla siempre con el mismo código: el motivo hay que mirarlo aparte.
            then(if (done == true) null else trouble(models) ?: Trouble.OTHER)
        }
    }

    private fun trouble(models: Set<String>) = when {
        // Mientras se instala conviven el archivo comprimido y el modelo.
        context.filesDir.usableSpace < size(models) * 3_000_000L -> Trouble.SPACE
        network == Network.NONE -> Trouble.NETWORK
        else -> null
    }

    override fun isDownloading(models: Set<String>) = models.any { it in downloading }

    /** De la descarga en marcha ya se ha visto llegar algo. */
    private var arriving = false

    /** De bajar se encarga Android; esta app no baja otra cosa. */
    override fun progress(): Float? = runCatching {
        val active = DownloadManager.STATUS_RUNNING or DownloadManager.STATUS_PENDING or DownloadManager.STATUS_PAUSED
        context.getSystemService(DownloadManager::class.java).query(DownloadManager.Query().setFilterByStatus(active)).use {
            var done = 0L
            var total = 0L
            var paused = false
            while (it.moveToNext()) {
                done += it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)).coerceAtLeast(0)
                total += it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)).coerceAtLeast(0)
                paused = paused || it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_PAUSED
            }
            if (total > 0) arriving = true
            // Al acabar, Android olvida la descarga mientras ML Kit la instala.
            if (paused) null else if (total == 0L) if (arriving) 1f else 0f else done.toFloat() / total
        }
    }.getOrDefault(0f)

    override fun cancel(models: Set<String>) {
        downloading -= models
        for (code in models) safely({ manager.deleteDownloadedModel(model(code)) }) { }
    }

    override fun translate(text: String, from: String, to: String, then: (String?) -> Unit) {
        if (from == to) return then(text)
        resting = false
        working++
        safely({
            manager
            val client = client(from, to)
            // Línea a línea: el modelo está hecho para frases y se come los saltos.
            Tasks.whenAllSuccess<String>(text.split('\n').map { if (it.isBlank()) Tasks.forResult(it) else client.translate(it) })
        }) { lines ->
            working--
            then(lines?.joinToString("\n"))
            if (resting) rest()
        }
    }

    private fun client(from: String, to: String): Client {
        client?.takeIf { pair == "$from $to" }?.let { return it }
        client?.close()
        val options = TranslatorOptions.Builder().setSourceLanguage(from).setTargetLanguage(to).build()
        return Translation.getClient(options).also { client = it; pair = "$from $to" }
    }

    override fun rest() {
        resting = working > 0
        if (resting) return
        client?.close()
        client = null
    }

    /** La biblioteca avisa de los fallos de dos maneras; aquí todos acaban en null. */
    private fun <T> safely(task: () -> Task<T>, then: (T?) -> Unit) {
        val started = runCatching(task).getOrElse { return then(null) }
        started.addOnCompleteListener { then(if (it.isSuccessful) it.result else null) }
    }

    private companion object {
        const val TYPICAL_SIZE = 36_000_000L
        /** Donde ML Kit 17.0.3 apunta el último servidor probado de cada idioma. */
        const val ATTEMPTS = "com.google.mlkit.translate.download_manager"
    }
}
