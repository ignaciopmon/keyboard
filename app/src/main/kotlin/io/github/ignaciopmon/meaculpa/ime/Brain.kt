package io.github.ignaciopmon.meaculpa.ime

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.util.Log
import io.github.ignaciopmon.meaculpa.core.Before
import io.github.ignaciopmon.meaculpa.core.ContextModel
import io.github.ignaciopmon.meaculpa.core.Dictionary
import io.github.ignaciopmon.meaculpa.core.Expectation
import io.github.ignaciopmon.meaculpa.core.Geometry
import io.github.ignaciopmon.meaculpa.core.Habits
import io.github.ignaciopmon.meaculpa.core.KeyLayout
import io.github.ignaciopmon.meaculpa.core.LanguageMix
import io.github.ignaciopmon.meaculpa.core.LearningStats
import io.github.ignaciopmon.meaculpa.core.OwnWords
import io.github.ignaciopmon.meaculpa.core.Source
import io.github.ignaciopmon.meaculpa.core.TouchModel
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Cómo estaba el teclado en un momento dado, para poder ver cómo ha ido cambiando. No cambia nunca: se guarda desde otro hilo. */
class Snapshot(val taps: Int, val model: TouchModel)

/** Lo aprendido con el móvil en una orientación: los pulgares no caen igual en vertical que en horizontal. */
class Profile(val name: String) {
    val model = TouchModel()
    /** Por dónde pasa el dedo al escribir deslizando: no cae igual que al tocar. */
    val strokes = TouchModel()
    /** Tamaño en dp de las teclas con el que está medido el modelo; 0 si aún no se sabe. */
    var keyWidth = 0f
        private set
    var keyHeight = 0f
        private set
    val stats = LearningStats()
    val history = ArrayList<Snapshot>()
    /** Hay cambios sin guardar. */
    var dirty = false

    /** Con [now], ajustada a cómo se coge el móvil en este momento; si no, a lo de siempre. */
    fun geometry(layout: KeyLayout, now: Boolean = true): Geometry = Geometry(layout, model.fit(layout, now))

    /**
     * Las teclas miden ahora esto. El dedo se desvía milímetros, no porcentajes: si las teclas
     * crecen, el mismo desvío es una parte menor de la tecla.
     */
    /** False si ya estaba a esa medida. */
    fun fitTo(width: Float, height: Float): Boolean {
        if (width <= 0 || height <= 0 || width == keyWidth && height == keyHeight) return false
        val fx = if (keyWidth > 0) width / keyWidth.toDouble() else 1.0
        val fy = if (keyHeight > 0) height / keyHeight.toDouble() else 1.0
        if (fx != 1.0 || fy != 1.0) {
            model.resize(fx, fy)
            strokes.resize(fx, fy)
            history.replaceAll { Snapshot(it.taps, it.model.copy().apply { resize(fx, fy) }) }
        }
        keyWidth = width
        keyHeight = height
        dirty = true
        return true
    }

    internal fun measured(width: Float, height: Float) { keyWidth = width; keyHeight = height }

    /** Cómo está ahora mismo, para guardarlo mientras se sigue escribiendo. */
    fun copy() = Profile(name).also {
        it.measured(keyWidth, keyHeight)
        model.copy(it.model)
        strokes.copy(it.strokes)
        it.stats.taps = stats.taps
        it.stats.blames = stats.blames
        it.stats.rescued = stats.rescued
        it.stats.confusions += stats.confusions
        it.history += history
    }

    fun clear() {
        model.clear(); strokes.clear(); stats.clear(); history.clear()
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
 * palabras propias. Todo vive en el móvil y no sale de él.
 */
class Brain private constructor(private val context: Context) {
    val settings = Settings(context)
    val portrait = Profile("portrait")
    val landscape = Profile("landscape")
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "mea-culpa").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private val folder = context.createDeviceProtectedStorageContext().filesDir
    private val loaded = HashMap<String, Language>()
    /** Cómo escribe esta persona. Se guarda junto a las palabras propias, cifrado hasta desbloquear el móvil. */
    val habits = Habits()
    @Volatile var rude: Set<String> = emptySet()
        private set
    @Volatile var chat: Set<String> = emptySet()
        private set
    internal val own = OwnWords()
    private val rejected = HashSet<String>()
    private val banned = HashSet<String>()

    /** Palabras cuya corrección se deshizo: no se vuelven a tocar. */
    val untouchable: Set<String> get() = rejected

    /** Lo que no se propone nunca: las groserías y lo que se ha quitado de las sugerencias. */
    val unwanted: Set<String> get() = if (banned.isEmpty()) rude else rude + banned
    val hidden: Set<String> get() = banned
    private var personal: Source? = null
    @Volatile private var personalReady = false
    private val listeners = LinkedHashSet<() -> Unit>()

    @Volatile var sources: List<Source> = emptyList()
        private set

    init {
        for (profile in listOf(portrait, landscape)) load(profile)
        if (portrait.dirty || landscape.dirty) main.post { saveNow() }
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
            if (rude.isEmpty()) runCatching {
                fun list(name: String) = context.assets.open("dict/$name.txt").reader().use { it.readText() }.split(Regex("\\s+")).toSet()
                rude = list("rude")
                chat = list("chat")
            }.onFailure { Log.e(TAG, "No se pueden leer las listas de palabras", it) }
            val languages = wanted.mapNotNull { lang -> loaded[lang] ?: read(lang)?.also { loaded[lang] = it } }
            loaded.keys.retainAll(wanted.toSet())
            val views = languages.map { Expectation(it.dictionary, it.context, habits) }
            for (file in listOf(personalFile, habitsFile)) runCatching {
                if (!personalReady && file.exists()) early[file.name] = JSONObject(file.readText())
            }
            main.post {
                loadPersonal()
                base = languages.map { it.dictionary }
                mix = LanguageMix(views)
                tidy()
                publishSources()
            }
        }
    }

    private class Language(val dictionary: Dictionary, val context: ContextModel?)

    private fun read(lang: String): Language? {
        val dictionary = attempt(lang) { context.assets.open("dict/$lang.txt").reader().use(Dictionary::read) } ?: return null
        // Sin él se sigue pudiendo escribir y corregir: solo se pierde el contexto.
        return Language(dictionary, attempt(lang) { context.assets.open("context/$lang.bin").use(ContextModel::read) })
    }

    private fun <T> attempt(lang: String, read: () -> T): T? {
        repeat(3) {
            runCatching(read).onSuccess { return it }.onFailure { Log.e(TAG, "No se puede leer el vocabulario $lang", it) }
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
        sources = mix.sources() + listOfNotNull(personal)
    }

    /** Se ha escrito [word] detrás de [before]: ajusta qué idioma pesa más y aprende qué sueles poner ahí. */
    fun saw(word: String, before: Before) {
        if (mix.saw(word)) { combine(); onMix() }
        ensurePersonal()
        // De lo que ni es una palabra ni se ha dejado escrito como tal no se apunta nada: podría ser cualquier cosa.
        if (!personalReady || !knows(word)) return
        habits.saw(word, known(before))
        val w = word.lowercase()
        if ((habits.words[w] ?: 0f) >= OwnWords.KEEP_AFTER) {
            // También se usa una palabra al elegirla de la barra o deslizarla.
            if (own.settle(w)) ownChanged = true
            // Lo quitado de las sugerencias que se vuelve a usar deja de estar quitado.
            if (banned.remove(w)) savePersonal()
        }
        saveHabits()
    }

    /** Lo que apuntó [saw] no vale: se ha deshecho, o esa palabra ha pasado a ser otra. */
    fun unsaw(word: String, before: Before) {
        if (!personalReady || !knows(word)) return
        habits.unsaw(word, known(before))
        saveHabits()
    }

    private fun known(before: Before) = Before(before.first.takeIf(::knows) ?: UNKNOWN, before.second?.takeIf(::knows))

    /** Avisa de que ha cambiado el peso de los idiomas (y con él, [sources]). */
    var onMix: () -> Unit = {}

    private fun knows(word: String) = word.startsWith("<") || base.any { it.frequency(word) >= 0 } || own.has(word)

    /** En mitad de una frase ha escrito [word] con esas mayúsculas porque ha querido (ver [Habits.cased]). */
    fun cased(word: String, sure: Boolean) {
        if (!personalReady || !knows(word)) return
        val usual = base.filter { it.frequency(word) >= 0 }.maxByOrNull { it.frequency(word) }?.spelling(word)
        // "Me dijo que NO" no enseña cómo se escribe "no".
        if (usual != null && word != usual && word.none(Char::isLowerCase)) return
        habits.cased(word, usual, sure)
        if (habits.form(word.lowercase())?.let(own::spell) == true) { rebuildPersonal(); publishSources() }
        saveHabits()
    }

    fun kept(typed: String, applied: String) {
        if (!personalReady) return
        habits.kept++
        habits.fixed(typed, applied, sure = false)
        saveHabits()
    }

    fun fixed(typed: String, meant: String, sure: Boolean) {
        if (!personalReady || !meant.split(' ').all(::knows)) return
        if (sure) notWord(typed)
        habits.fixed(typed, meant, sure)
        // La dejó como estaba una vez, pero ahora la ha cambiado: se puede volver a corregir.
        if (sure && rejected.remove(typed.lowercase())) savePersonal()
        saveHabits()
    }

    // --- Palabras propias -------------------------------------------------------------

    internal val personalFile get() = File(context.filesDir, "words.json")

    /** Lo que ya se ha leído al cargar los diccionarios, en otro hilo: tras meses de uso no se lee en un momento. */
    private val early = ConcurrentHashMap<String, JSONObject>()
    private fun saved(file: File) = early.remove(file.name) ?: JSONObject(file.readText())

    private fun loadPersonal() {
        if (personalReady || !context.getSystemService(UserManager::class.java).isUserUnlocked) return
        personalReady = true
        runCatching {
            if (!personalFile.exists()) return@runCatching
            val json = saved(personalFile)
            Codec.decode(json, own)
            val list = json.getJSONArray("untouchable")
            for (i in 0 until list.length()) rejected += list.getString(i)
            json.optJSONArray("hidden")?.let { for (i in 0 until it.length()) banned += it.getString(i) }
        // Los errores de JSON llevan dentro el texto del archivo: solo se apunta de qué clase son.
        }.onFailure { Log.e(TAG, "No se pueden leer las palabras propias: ${it.javaClass.simpleName}") }
        runCatching {
            if (habitsFile.exists()) Codec.decode(saved(habitsFile), habits)
            // Quien viene de la 1.1 ya tenía palabras propias: cuentan como usadas.
            else {
                own.each { habits.words[it.form.lowercase()] = it.times.toFloat().coerceAtMost(20f) }
                habits.restore(habits.total)
            }
        }.onFailure {
            Log.e(TAG, "No se pueden leer las costumbres: ${it.javaClass.simpleName}")
            habits.clear()
        }
        savedHabits = habits.version
        rebuildPersonal()
    }

    internal val habitsFile get() = File(context.filesDir, "habits.json")
    private var savedHabits = 0

    private fun saveHabits() {
        main.removeCallbacks(save)
        main.postDelayed(save, 4000)
    }

    /** Las palabras propias no se pueden leer hasta desbloquear el móvil por primera vez. */
    fun ensurePersonal() {
        if (personalReady) return
        loadPersonal()
        // Sin los diccionarios cargados, solo con ellas, el teclado lo corregiría todo.
        if (!personalReady || base.isEmpty()) return
        tidy()
        publishSources()
    }

    private fun rebuildPersonal() {
        personal = own.dictionary()?.let { Source(it, personal = true, view = Expectation(it, null, habits)) }
    }

    private fun today() = (System.currentTimeMillis() / 86_400_000).toInt()
    private var tidied = 0

    /** Olvida lo que se escribió una vez y no ha vuelto; lo que mientras tanto ha entrado en un diccionario, no. */
    private fun tidy() {
        if (!personalReady || base.isEmpty()) return
        tidied = today()
        val gone = own.expire(tidied)
        if (gone.isEmpty()) return
        habits.unlearn(gone.filterTo(HashSet()) { word -> base.none { it.frequency(word) >= 0 } })
        rebuildPersonal()
        ownChanged = true
        saveHabits()
    }

    /**
     * Ha escrito y dejado así una palabra que no está en ningún diccionario (ver [OwnWords.keep]). Hasta que
     * pasa a ser suya se apunta, con lo que va delante y detrás, pero no se propone.
     */
    fun keepWord(word: String, sure: Boolean = false) {
        ensurePersonal()
        if (!personalReady || word.length !in 2..24 || base.isEmpty()) return
        // Una clave o un código no son una palabra.
        if (word.any(Character::isDigit) || base.any { it.frequency(word) >= 0 }) return
        val news = own.keep(word, sure, today(), base)
        ownChanged = true
        val old = own.crowded || today() != tidied
        if (old) tidy()
        if (news) { rebuildPersonal(); savePersonal() }
        if (news || old) publishSources()
        saveHabits()
    }

    /**
     * Era una errata, o un trozo de otra, y ya estaba apuntada como palabra. Si la usa más, será que sí lo es; las que
     * parecen una errata no lo son hasta la tercera (ver [OwnWords.keep]).
     */
    fun notWord(word: String) {
        val most = OwnWords.KEEP_AFTER + 1
        if (!personalReady || own.times(word) !in 1..most || (habits.words[word.lowercase()] ?: 0f) > most) return
        habits.unlearn(setOf(word.lowercase()))
        if (own.forget(word)) { rebuildPersonal(); publishSources() }
        ownChanged = true
        saveHabits()
    }

    fun neverCorrect(word: String, offered: String) {
        ensurePersonal()
        if (personalReady) { habits.refused(word, offered); saveHabits() }
        if (!personalReady || !rejected.add(word.lowercase())) return
        publishSources()
        savePersonal()
    }

    /** Hay palabras propias sin guardar. */
    private var ownChanged = false

    private fun savePersonal() {
        ownChanged = false
        val never = JSONArray(rejected)
        val hidden = JSONArray(banned)
        worker.execute { write(personalFile, synchronized(own) { Codec.encode(own) }.put("untouchable", never).put("hidden", hidden).toString()) }
    }

    /** Quita una palabra: ni se propone ni cuenta como propia. */
    fun forgetWord(word: String) {
        ensurePersonal()
        if (!personalReady) return
        habits.forget(word)
        own.forget(word)
        rejected.remove(word.lowercase())
        rebuildPersonal()
        publishSources()
        ownChanged = true
        // Sin esperar: si el proceso se muere ahora, tiene que seguir olvidada.
        saveNow()
    }

    /** Que no se vuelva a proponer [word], a no ser que se escriba más veces. */
    fun hideWord(word: String) {
        ensurePersonal()
        if (!personalReady) return
        banned += word.lowercase()
        forgetWord(word)
    }

    fun unhideWord(word: String) {
        if (!banned.remove(word.lowercase())) return
        publishSources()
        savePersonal()
    }

    /** Palabras que no están en ningún diccionario y ya son tuyas, las que más usas primero. */
    fun ownWords(): List<String> = own.known().sortedWith(compareByDescending<String> { habits.words[it.lowercase()] ?: 0f }.thenBy { it.lowercase() })

    /** Cuántas palabras distintas te conoce, contando esas. */
    fun vocabulary(): Int = own.known().size + habits.words.keys.count { !own.has(it) }

    /** Lo que has escrito una vez y espera a que lo repitas. */
    fun waiting(): Int = own.waiting()

    /** Lo que se cambia sin preguntar, con la misma regla que al escribir. */
    fun ownFixes(): List<Pair<String, String>> =
        (habits.fixes.keys - rejected).mapNotNull { from -> habits.fix(from, knows(from))?.let { from to it } }.sortedBy { it.first }

    fun forgetFix(typed: String) {
        habits.forgetFix(typed)
        saveHabits()
    }

    fun clearPersonal() {
        own.clear()
        ownChanged = false
        habits.clear()
        savedHabits = habits.version
        rejected.clear()
        banned.clear()
        personal = null
        settings.prefs.edit().apply { Settings.EMOJI_KEYS.forEach(::remove) }.apply()
        publishSources()
        // Si el proceso murió guardando, también queda lo que iba a medias.
        worker.execute { for (file in listOf(personalFile, habitsFile)) { file.delete(); half(file).delete() } }
    }

    // --- Lo aprendido de los toques ------------------------------------------------------

    fun learned(profile: Profile) {
        profile.remember()
        traced(profile)
        changed()
    }

    /** Han cambiado los trazos de [profile], que no tienen que ver con sus toques. */
    fun traced(profile: Profile) {
        profile.dirty = true
        // Solo los toques: con cada pausa al escribir se rehacía también el archivo de las costumbres, que tras meses de
        // uso es medio mega y deja diez de basura. Ese espera a [saveHabits], o a que se esconda el teclado.
        main.removeCallbacks(saveTouches)
        main.postDelayed(saveTouches, 1500)
    }

    private val save = Runnable { saveNow() }
    private val saveTouches = Runnable { saveProfiles() }

    fun saveNow() {
        main.removeCallbacks(save)
        if (ownChanged) savePersonal()
        if (personalReady && habits.version != savedHabits) {
            savedHabits = habits.version
            // Tras meses de uso pasarlas a texto lleva su tiempo, y mientras tanto se puede seguir escribiendo.
            worker.execute { write(habitsFile, Codec.encode(habits.copy()).toString()) }
        }
        saveProfiles()
    }

    private fun saveProfiles() {
        main.removeCallbacks(saveTouches)
        for (profile in listOf(portrait, landscape)) {
            if (!profile.dirty) continue
            profile.dirty = false
            // Pasarlo a texto lleva su tiempo, y para entonces quizá se haya vuelto a escribir.
            val copy = profile.copy()
            worker.execute { write(File(folder, "${copy.name}.json"), Codec.encode(copy).toString()) }
        }
    }

    fun forget() {
        for (profile in listOf(portrait, landscape)) {
            profile.clear()
            profile.dirty = true
            worker.execute { broken(profile).delete() }
        }
        saveNow()
        changed()
    }

    private fun load(profile: Profile) {
        val file = File(folder, "${profile.name}.json")
        if (!file.exists()) return
        runCatching {
            val json = JSONObject(file.readText())
            Codec.decode(json, profile)
            // La 1.1 no apuntaba el tamaño de las teclas, que eran más bajas que las de ahora.
            // Se guarda ya: en horizontal puede tardar en usarse, y para entonces los ajustes serían otros.
            if (json.getInt("version") == 1) {
                profile.measured(0f, oldRowHeight(profile === landscape))
                profile.dirty = true
            }
        }.onFailure {
            Log.e(TAG, "No se puede leer lo aprendido (${profile.name}); se empieza de cero", it)
            profile.clear()
            // Se aparta en vez de pisarlo: puede que otra versión sí sepa leerlo.
            file.renameTo(broken(profile))
        }
    }

    private fun broken(profile: Profile) = File(folder, "${profile.name}.roto.json")

    private fun oldRowHeight(landscape: Boolean): Float {
        val dp = if (landscape) (if (settings.numberRow) 34f else 40f) else if (settings.numberRow) 48f else 55f
        return dp * settings.height / 100
    }

    private fun half(file: File) = File(file.path + ".tmp")

    private fun write(file: File, text: String) {
        // Primero a un archivo aparte: si se corta a medias o no queda sitio, lo anterior sigue intacto.
        val temp = half(file)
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
        private const val UNKNOWN = "<?>"

        @android.annotation.SuppressLint("StaticFieldLeak") // Es el contexto de la aplicación.
        private var instance: Brain? = null

        fun get(context: Context): Brain = instance ?: Brain(context.applicationContext).also { instance = it }
    }
}

fun TouchModel.copy(into: TouchModel = TouchModel()): TouchModel = into.also { copy ->
    for ((id, s) in stats) copy.stats[id] = TouchModel.Stats().apply { n = s.n; x = s.x; y = s.y; xx = s.xx; yy = s.yy }
}

/** Paso de lo aprendido a JSON y vuelta. */
internal object Codec {
    fun encode(profile: Profile) = JSONObject().apply {
        put("version", 2)
        put("keyWidth", profile.keyWidth.toDouble())
        put("keyHeight", profile.keyHeight.toDouble())
        put("keys", encode(profile.model))
        put("strokes", encode(profile.strokes))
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
        json.optJSONObject("strokes")?.let { decode(it, profile.strokes) }
        profile.measured(json.optDouble("keyWidth", 0.0).toFloat(), json.optDouble("keyHeight", 0.0).toFloat())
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

    /**
     * Lo de "words" es lo mismo que guardaban las versiones anteriores, por si se vuelve a una; las que aún no
     * se quedan, que no las saben leer, van aparte: cuántas veces, qué día y si ya se proponen.
     */
    fun encode(own: OwnWords) = JSONObject().apply {
        val words = JSONObject()
        val waiting = JSONObject()
        own.each { if (it.settled) words.put(it.form, it.times) else waiting.put(it.form, JSONArray(listOf(it.times, it.day, if (it.known) 1 else 0))) }
        put("words", words)
        put("waiting", waiting)
    }

    fun decode(json: JSONObject, own: OwnWords) {
        val words = json.getJSONObject("words")
        for (form in words.keys()) words.getInt(form).let { if (it >= OwnWords.KEEP_AFTER) own.restore(form, it, 0, true) }
        val waiting = json.optJSONObject("waiting") ?: return
        for (form in waiting.keys()) waiting.getJSONArray(form).let { own.restore(form, it.getInt(0), it.getInt(1), it.getInt(2) == 1) }
    }

    fun encode(habits: Habits) = JSONObject().apply {
        fun counts(map: Map<String, Float>) = JSONObject().apply { for ((k, v) in map) put(k, Math.round(v * 100) / 100.0) }
        fun table(map: Map<String, Map<String, Float>>) = JSONObject().apply { for ((k, v) in map) put(k, counts(v)) }
        put("version", 1)
        put("total", habits.total.toDouble())
        put("letters", habits.letters.toDouble())
        put("kept", habits.kept.toDouble())
        put("undone", habits.undone.toDouble())
        put("slips", JSONArray(habits.slips.map { it.toDouble() }))
        put("words", counts(habits.words))
        put("pairs", table(habits.pairs))
        put("fixes", table(habits.fixes))
        put("cases", table(habits.cases))
        // Con un decimal, que basta: con más se podría sacar en qué orden se escribieron.
        put("lately", JSONObject().apply { for ((k, v) in habits.recent()) put(k, Math.round(v * 10) / 10.0) })
    }

    fun decode(json: JSONObject, habits: Habits) {
        fun counts(o: JSONObject) = HashMap<String, Float>().apply { for (k in o.keys()) put(k, o.getDouble(k).toFloat()) }
        json.optJSONObject("lately")?.let { habits.remember(counts(it)) }
        habits.restore(json.getDouble("total").toFloat())
        habits.letters = json.getDouble("letters").toFloat()
        habits.kept = json.getDouble("kept").toFloat()
        habits.undone = json.getDouble("undone").toFloat()
        val slips = json.getJSONArray("slips")
        for (i in 0 until minOf(slips.length(), habits.slips.size)) habits.slips[i] = slips.getDouble(i).toFloat()
        habits.words += counts(json.getJSONObject("words"))
        for ((name, into) in listOf("pairs" to habits.pairs, "fixes" to habits.fixes, "cases" to habits.cases)) {
            val table = json.optJSONObject(name) ?: continue
            for (k in table.keys()) into[k] = counts(table.getJSONObject(k))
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

