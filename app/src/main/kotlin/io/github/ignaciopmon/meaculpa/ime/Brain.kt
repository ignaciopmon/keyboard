package io.github.ignaciopmon.meaculpa.ime

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.util.Log
import io.github.ignaciopmon.meaculpa.core.Dictionary
import io.github.ignaciopmon.meaculpa.core.Geometry
import io.github.ignaciopmon.meaculpa.core.KeyLayout
import io.github.ignaciopmon.meaculpa.core.LanguageMix
import io.github.ignaciopmon.meaculpa.core.LearningStats
import io.github.ignaciopmon.meaculpa.core.Source
import io.github.ignaciopmon.meaculpa.core.TouchModel
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

/** Cómo estaba el teclado en un momento dado, para poder ver cómo ha ido cambiando. */
class Snapshot(val taps: Int, val model: TouchModel)

/** Lo aprendido con el móvil en una orientación: los pulgares no caen igual en vertical que en horizontal. */
class Profile(val name: String) {
    val model = TouchModel()
    val stats = LearningStats()
    val history = ArrayList<Snapshot>()
    /** Hay cambios sin guardar. */
    var dirty = false

    fun geometry(layout: KeyLayout): Geometry = Geometry(layout, model.fit(layout))

    fun clear() {
        model.clear(); stats.clear(); history.clear()
    }

    fun remember() {
        val last = history.lastOrNull()?.taps ?: 0
        val step = if (stats.taps < 300) 30 else 200
        if (stats.taps - last < step) return
        history += Snapshot(stats.taps, model.copy())
        // Se aclara lo antiguo para no crecer sin fin.
        if (history.size > 48) for (i in history.size - 2 downTo 1 step 2) history.removeAt(i)
    }
}

/**
 * Memoria del teclado, compartida por el servicio y la app: modelos, vocabulario y
 * palabras propias. Vive en el móvil; la app ni siquiera tiene permiso de Internet.
 */
class Brain private constructor(private val context: Context) {
    val settings = Settings(context)
    val portrait = Profile("portrait")
    val landscape = Profile("landscape")
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "mea-culpa").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private val folder = context.createDeviceProtectedStorageContext().filesDir
    private val loaded = HashMap<String, Dictionary>()
    private val personalWords = HashMap<String, Int>()
    private val rejected = HashSet<String>()

    /** Palabras cuya corrección se deshizo: no se vuelven a tocar. */
    val untouchable: Set<String> get() = rejected
    private var personal: Dictionary? = null
    private var personalReady = false
    private val listeners = LinkedHashSet<() -> Unit>()

    @Volatile var sources: List<Source> = emptyList()
        private set

    init {
        for (profile in listOf(portrait, landscape)) load(profile)
        loadDictionaries()
    }

    fun profile(isLandscape: Boolean) = if (isLandscape) landscape else portrait

    /** Avisa (en el hilo principal) cuando cambia lo aprendido o el vocabulario. */
    fun observe(listener: () -> Unit) { listeners += listener }
    fun ignore(listener: () -> Unit) { listeners -= listener }
    private fun changed() = listeners.toList().forEach { it() }

    fun loadDictionaries() {
        val wanted = settings.languages.sortedBy { Settings.LANGUAGES.indexOf(it) }
        worker.execute {
            val dictionaries = wanted.mapNotNull { lang -> loaded[lang] ?: read(lang)?.also { loaded[lang] = it } }
            loaded.keys.retainAll(wanted.toSet())
            main.post {
                loadPersonal()
                base = dictionaries
                mix = LanguageMix(dictionaries)
                publishSources()
            }
        }
    }

    private fun read(lang: String): Dictionary? {
        repeat(3) {
            runCatching { context.assets.open("dict/$lang.txt").reader().use(Dictionary::read) }
                .onSuccess { return it }
                .onFailure { Log.e(TAG, "No se puede leer el diccionario $lang", it) }
        }
        return null
    }

    private var base: List<Dictionary> = emptyList()
    private var mix = LanguageMix(emptyList())

    private fun publishSources() {
        combine()
        changed()
    }

    private fun combine() {
        sources = mix.sources() + listOfNotNull(personal?.let { Source(it, personal = true) })
    }

    /** Se ha escrito [word]: ajusta qué idioma pesa más. No se guarda. */
    fun saw(word: String) {
        if (mix.saw(word)) combine()
    }

    // --- Palabras propias -------------------------------------------------------------

    internal val personalFile get() = File(context.filesDir, "words.json")

    private fun loadPersonal() {
        if (personalReady || !context.getSystemService(UserManager::class.java).isUserUnlocked) return
        personalReady = true
        runCatching {
            if (!personalFile.exists()) return
            val json = JSONObject(personalFile.readText())
            val words = json.getJSONObject("words")
            for (word in words.keys()) words.getInt(word).let { if (it >= KEEP_AFTER) personalWords[word] = it }
            val list = json.getJSONArray("untouchable")
            for (i in 0 until list.length()) rejected += list.getString(i)
        }.onFailure { Log.e(TAG, "No se pueden leer las palabras propias", it) }
        rebuildPersonal()
    }

    /** Las palabras propias no se pueden leer hasta desbloquear el móvil por primera vez. */
    fun ensurePersonal() {
        if (personalReady) return
        loadPersonal()
        // Sin los diccionarios cargados, solo con ellas, el teclado lo corregiría todo.
        if (personalReady && base.isNotEmpty()) publishSources()
    }

    private fun rebuildPersonal() {
        val words = personalWords.filterValues { it >= KEEP_AFTER }
        personal = if (words.isEmpty()) null else Dictionary.of(words.mapValues { minOf(520, 400 + 10 * it.value) })
    }

    /** Una palabra desconocida pasa a ser tuya a la segunda vez que la escribes; hasta entonces no se guarda. */
    fun keepWord(word: String) {
        ensurePersonal()
        if (!personalReady || word.length !in 2..24 || base.isEmpty()) return
        if (base.any { it.frequency(word) >= 0 }) return
        // "DNI" o "iPhone" llevan sus mayúsculas; las del principio de frase o las de gritar, no.
        val shouting = word.length > 4 && word.all { !it.isLowerCase() }
        val key = if (word.drop(1).any(Char::isUpperCase) && !shouting) word else word.lowercase()
        val times = (personalWords[key] ?: 0) + 1
        personalWords[key] = times
        if (personalWords.size > 3000) personalWords.entries.removeAll { it.value < KEEP_AFTER }
        if (times < KEEP_AFTER) return
        rebuildPersonal()
        publishSources()
        savePersonal()
    }

    fun neverCorrect(word: String) {
        ensurePersonal()
        if (!personalReady || !rejected.add(word.lowercase())) return
        publishSources()
        savePersonal()
    }

    private fun savePersonal() {
        val json = JSONObject()
            .put("words", JSONObject(personalWords.filterValues { it >= KEEP_AFTER } as Map<*, *>))
            .put("untouchable", JSONArray(rejected))
            .toString()
        worker.execute { write(personalFile, json) }
    }

    val personalCount get() = (personalWords.filterValues { it >= KEEP_AFTER }.keys.map(String::lowercase) + rejected).toSet().size

    fun clearPersonal() {
        personalWords.clear()
        rejected.clear()
        personal = null
        settings.prefs.edit().apply { Settings.EMOJI_KEYS.forEach(::remove) }.apply()
        publishSources()
        worker.execute { personalFile.delete() }
    }

    // --- Lo aprendido de los toques ------------------------------------------------------

    fun learned(profile: Profile) {
        profile.remember()
        profile.dirty = true
        main.removeCallbacks(save)
        main.postDelayed(save, 1500)
        changed()
    }

    private val save = Runnable { saveNow() }

    fun saveNow() {
        main.removeCallbacks(save)
        for (profile in listOf(portrait, landscape)) {
            if (!profile.dirty) continue
            profile.dirty = false
            val json = Codec.encode(profile).toString()
            worker.execute { write(File(folder, "${profile.name}.json"), json) }
        }
    }

    fun forget() {
        for (profile in listOf(portrait, landscape)) {
            profile.clear()
            profile.dirty = true
        }
        saveNow()
        changed()
    }

    private fun load(profile: Profile) {
        val file = File(folder, "${profile.name}.json")
        if (!file.exists()) return
        runCatching { Codec.decode(JSONObject(file.readText()), profile) }.onFailure {
            Log.e(TAG, "No se puede leer lo aprendido (${profile.name}); se empieza de cero", it)
            profile.clear()
        }
    }

    private fun write(file: File, text: String) {
        // Primero a un archivo aparte: si se corta a medias o no queda sitio, lo anterior sigue intacto.
        val temp = File(file.path + ".tmp")
        runCatching {
            FileOutputStream(temp).use { it.write(text.toByteArray()); it.fd.sync() }
            check(temp.renameTo(file)) { "No se puede renombrar" }
        }.onFailure {
            temp.delete()
            Log.e(TAG, "No se puede guardar ${file.name}", it)
        }
    }

    companion object {
        private const val TAG = "MeaCulpa"
        private const val KEEP_AFTER = 2

        @android.annotation.SuppressLint("StaticFieldLeak") // Es el contexto de la aplicación.
        private var instance: Brain? = null

        fun get(context: Context): Brain = instance ?: Brain(context.applicationContext).also { instance = it }
    }
}

fun TouchModel.copy(): TouchModel = TouchModel().also { copy ->
    for ((id, s) in stats) copy.stats[id] = TouchModel.Stats().apply { n = s.n; x = s.x; y = s.y; xx = s.xx; yy = s.yy }
}

/** Paso de lo aprendido a JSON y vuelta. */
internal object Codec {
    fun encode(profile: Profile) = JSONObject().apply {
        put("version", 1)
        put("keys", encode(profile.model))
        put("taps", profile.stats.taps)
        put("blames", profile.stats.blames)
        put("rescued", profile.stats.rescued)
        put("confusions", JSONObject(profile.stats.confusions as Map<*, *>))
        put("history", JSONArray().apply {
            for (s in profile.history) put(JSONObject().put("taps", s.taps).put("keys", encode(s.model)))
        })
    }

    fun decode(json: JSONObject, profile: Profile) {
        decode(json.getJSONObject("keys"), profile.model)
        profile.stats.taps = json.getInt("taps")
        profile.stats.blames = json.getInt("blames")
        profile.stats.rescued = json.getInt("rescued")
        val confusions = json.getJSONObject("confusions")
        for (pair in confusions.keys()) profile.stats.confusions[pair] = confusions.getInt(pair)
        val history = json.getJSONArray("history")
        for (i in 0 until history.length()) {
            val s = history.getJSONObject(i)
            profile.history += Snapshot(s.getInt("taps"), TouchModel().also { decode(s.getJSONObject("keys"), it) })
        }
    }

    private fun encode(model: TouchModel) = JSONObject().apply {
        for ((id, s) in model.stats) put(id, JSONArray(listOf(s.n, s.x, s.y, s.xx, s.yy).map { Math.round(it * 1e4) / 1e4 }))
    }

    private fun decode(json: JSONObject, model: TouchModel) {
        for (id in json.keys()) {
            val a = json.getJSONArray(id)
            model.stats[id] = TouchModel.Stats().apply {
                n = a.getDouble(0); x = a.getDouble(1); y = a.getDouble(2); xx = a.getDouble(3); yy = a.getDouble(4)
            }
        }
    }
}

