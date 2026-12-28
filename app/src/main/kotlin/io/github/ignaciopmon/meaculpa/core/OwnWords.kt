package io.github.ignaciopmon.meaculpa.core

/**
 * Las palabras que escribe esta persona y no vienen en ningún diccionario. A la segunda vez ya son suyas, o a la
 * tercera si parecen una errata; mientras, esperan un tiempo por si vuelven. Si ha dejado claro que no lo es, no
 * hace falta esperar, pero también se olvida si no se repite. Solo se cambian en el hilo principal; el candado
 * es para quien las lee desde otro al guardarlas.
 */
class OwnWords {
    /** [day] es el último día que se escribió; solo importa mientras no se quede ([settled]). */
    class Word(var form: String, var times: Int, var day: Int, var known: Boolean) {
        val settled get() = known && times >= KEEP_AFTER
    }

    /** Por su forma en minúsculas. */
    private val words = HashMap<String, Word>()

    /** Está apuntada, aunque aún no se proponga. */
    fun has(word: String) = word.lowercase() in words
    fun knows(word: String) = words[word.lowercase()]?.known == true
    fun times(word: String) = words[word.lowercase()]?.times ?: 0
    /** Las que ya son suyas, con sus mayúsculas. */
    fun known(): List<String> = words.values.filter { it.known }.map { it.form }

    /**
     * Ha terminado [word] y la ha dejado así; con [sure], no es una errata. [others] son los diccionarios en los
     * que no está. Devuelve true si con eso cambia el [dictionary].
     */
    @Synchronized fun keep(word: String, sure: Boolean, today: Int, others: List<Dictionary> = emptyList()): Boolean {
        val key = word.lowercase()
        val own = words.getOrPut(key) { Word(key, 0, today, false) }
        // "DNI" o "iPhone" llevan sus mayúsculas; de las del principio se ocupa [Habits.cased], y las de gritar no
        // cuentan: ni las de una palabra larga ni las de una que ya se había escrito de otra manera.
        val shouting = word.none(Char::isLowerCase) && (word.length > 4 || own.times > 0)
        val form = if (word.drop(1).any(Char::isUpperCase) && !shouting) word else own.form
        own.times++
        val news = if (own.known) form != own.form else sure || own.times > KEEP_AFTER || own.times == KEEP_AFTER && !isSlip(key, others)
        own.form = form
        own.day = today
        own.known = own.known || news
        return news
    }

    /** La ha usado varias veces: si ya era suya, se queda. Devuelve true si no estaba claro. */
    @Synchronized fun settle(word: String): Boolean {
        val own = words[word.lowercase()]?.takeIf { it.known && !it.settled } ?: return false
        own.times = KEEP_AFTER
        return true
    }

    /** La escribe ahora como [form]. Devuelve lo mismo que [keep]. */
    @Synchronized fun spell(form: String): Boolean {
        val own = words[form.lowercase()] ?: return false
        if (own.form == form) return false
        own.form = form
        return own.known
    }

    /** Devuelve true si era suya. */
    @Synchronized fun forget(word: String): Boolean = words.remove(word.lowercase())?.known == true

    /**
     * ¿Está a una letra de una palabra corrientísima? Son tres de cada cinco erratas que se repiten
     * ("bque", "tenemo") y una de cada seis palabras propias.
     */
    private fun isSlip(word: String, others: List<Dictionary>): Boolean {
        fun common(s: String) = others.any { it.frequency(s) >= VERY_COMMON }
        return (0..word.length).any { i ->
            val head = word.substring(0, i)
            val tail = word.substring(i)
            val rest = tail.drop(1)
            LETTERS.any { common(head + it + tail) || tail.isNotEmpty() && common(head + it + rest) } ||
                tail.isNotEmpty() && common(head + rest) || rest.isNotEmpty() && common(head + rest[0] + tail[0] + rest.drop(1))
        }
    }

    /** Las que todavía no son suyas. */
    fun waiting() = words.values.count { !it.known }

    /** Hay tantas esperando que toca quitar las más viejas. */
    val crowded get() = words.size > MAX_WAITING && words.values.count { !it.settled } > MAX_WAITING

    /** Quita las que no han vuelto en [PATIENCE] días y, si son demasiadas, las más viejas. */
    @Synchronized fun expire(today: Int): Set<String> {
        val waiting = words.entries.filter { !it.value.settled }.sortedByDescending { it.value.day }
        // Si el reloj va hacia atrás, el día apuntado puede ser de mañana: no por eso va a quedarse para siempre.
        // Al pasarse se hace sitio para unas cuantas, y así no hay que volver con cada palabra nueva.
        val room = if (waiting.size > MAX_WAITING) MAX_WAITING * 9 / 10 else MAX_WAITING
        val gone = waiting.filterIndexed { i, (_, w) -> i >= room || today - w.day !in -1..PATIENCE }.mapTo(HashSet()) { it.key }
        if (words.size - gone.size > MAX) words.entries.filter { it.key !in gone }.sortedBy { it.value.times }.take(words.size - gone.size - MAX).mapTo(gone) { it.key }
        words.keys.removeAll(gone)
        return gone
    }

    /** Al leer lo guardado. */
    fun restore(form: String, times: Int, day: Int, known: Boolean) {
        val old = words[form.lowercase()]
        if (old == null || old.times < times) words[form.lowercase()] = Word(form, times, day, known)
    }

    @Synchronized fun clear() = words.clear()

    internal inline fun each(action: (Word) -> Unit) = words.values.forEach(action)

    /** Las suyas, como un diccionario más; null si no hay ninguna. */
    fun dictionary(): Dictionary? = known().ifEmpty { null }?.let { list -> Dictionary.of(list.associateWith { COMMON }) }

    companion object {
        const val KEEP_AFTER = 2
        /** Días que espera a que vuelva una palabra que aún no se queda, y cuántas de esas caben. */
        const val PATIENCE = 60
        const val MAX_WAITING = 500
        private const val MAX = 4000
        /** Lo corriente que es una palabra propia de la que no se sabe nada más; lo que se use se le suma. */
        private const val COMMON = 440
        /** Unas 300 palabras por idioma. */
        private const val VERY_COMMON = 550
        private const val LETTERS = "abcdefghijklmnopqrstuvwxyzñ'"
    }
}
