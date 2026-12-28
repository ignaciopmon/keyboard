package io.github.ignaciopmon.meaculpa.ime

/** Traduce palabra por palabra y, si se le pide, cuando se le diga. */
class FakeTranslator : Translator {
    class Request(val text: String, val from: String, val to: String, val answer: (String?) -> Unit)

    val installed = mutableSetOf("en", "es", "fr", "de")
    /** Con false, cada petición espera en [waiting] a que la prueba la conteste. */
    var instant = true
    val waiting = ArrayDeque<Request>()
    val asked = ArrayList<String>()
    var broken = false
    /** Contesta, pero sin nada. */
    var empty = false
    var resting = false
    override var network = Network.FREE
    val downloads = ArrayList<Pair<Set<String>, Boolean>>()
    private var downloaded: ((Trouble?) -> Unit)? = null
    private var active = emptySet<String>()
    var percent: Float? = 0.4f

    override val languages = NAMES.map { (code, name) -> Language(code, name) }

    override fun missing(languages: Set<String>, then: (Set<String>?) -> Unit) = then(languages - installed)
    override fun size(models: Set<String>) = 36 * models.size

    override fun download(models: Set<String>, onlyWifi: Boolean, then: (Trouble?) -> Unit) {
        downloads += models to onlyWifi
        if (network == Network.NONE) return then(Trouble.NETWORK)
        active = models
        downloaded = then
    }

    fun endDownload(trouble: Trouble? = null) {
        if (trouble == null) installed += active
        active = emptySet()
        downloaded!!(trouble)
    }

    override fun isDownloading(models: Set<String>) = models.any { it in active }
    override fun progress() = percent
    override fun cancel(models: Set<String>) { active = emptySet() }

    override fun translate(text: String, from: String, to: String, then: (String?) -> Unit) {
        asked += text
        resting = false
        if (instant) then(translate(text, to)) else waiting += Request(text, from, to, then)
    }

    private fun translate(text: String, to: String) = if (broken) null else if (empty) "" else say(text, to)

    /** Contesta a la petición más antigua. */
    fun answer() = waiting.removeFirst().let { it.answer(translate(it.text, it.to)) }

    override fun rest() { resting = true }

    companion object {
        private val WORDS = mapOf("hola" to "hello", "mundo" to "world", "adios" to "bye", "amigo" to "friend", "casa" to "house")
        val NAMES = listOf("de" to "Alemán", "ar" to "Árabe", "bg" to "Búlgaro", "ca" to "Catalán", "zh" to "Chino", "ko" to "Coreano", "es" to "Español",
            "fr" to "Francés", "en" to "Inglés", "it" to "Italiano", "ja" to "Japonés", "pt" to "Portugués", "ru" to "Ruso")

        /** Lo que contesta: en inglés, con las palabras de la lista; en otros idiomas, con su código. */
        fun say(text: String, to: String = "en"): String = text.lines().joinToString("\n") { line -> line.split(' ').joinToString(" ") { word(it, to) } }

        private fun word(word: String, to: String): String {
            val bare = word.trimEnd('.', ',', '!', '?')
            val said = WORDS[bare.lowercase()] ?: bare
            return (if (to == "en" || bare.isEmpty()) said else "$said$to") + word.drop(bare.length)
        }
    }
}
