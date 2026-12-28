package io.github.ignaciopmon.meaculpa.core

import kotlin.math.ln

/**
 * Cómo escribe esta persona: qué palabras usa, cuál pone detrás de cuál y en qué se suele equivocar.
 * Todo son recuentos que se van apagando, para seguir los cambios de costumbres. Solo se cambian en el
 * hilo principal; el candado es para quien los lee desde otro al guardarlos.
 */
class Habits {
    val words = HashMap<String, Float>()
    val pairs = HashMap<String, HashMap<String, Float>>()
    /** Lo tecleado → lo que se quería → veces. En negativo, correcciones que no ha querido. */
    val fixes = HashMap<String, HashMap<String, Float>>()
    /** Letras de menos, de más, repetidas y cambiadas de orden. */
    val slips = FloatArray(Slip.entries.size)
    var letters = 0f
    /** Correcciones que se han dejado como estaban y las que se han deshecho. */
    var kept = 0f
    var undone = 0f
    var total = 0f
        private set
    /** Sube con cada cambio, para saber si hay algo que guardar. */
    var version = 0
        private set

    enum class Slip(val chance: Float) { MISSING(0.0067f), EXTRA(0.0067f), DOUBLED(0.05f), SWAPPED(0.018f) }

    /** Se ha escrito [word] detrás de [before]. */
    @Synchronized fun saw(word: String, before: Before) {
        val w = word.lowercase()
        words[w] = (words[w] ?: 0f) + 1f
        val next = pairs.getOrPut(before.first) { HashMap(4) }
        next[w] = (next[w] ?: 0f) + 1f
        // Las dos anteriores juntas distinguen mucho más: "un beso muy" → "fuerte".
        before.second?.let { second ->
            val longer = pairs.getOrPut("$second ${before.first}") { HashMap(2) }
            longer[w] = (longer[w] ?: 0f) + 1f
        }
        total++
        letters += w.length
        version++
        if (total > MEMORY) fade()
    }

    /** Lo escrito como [typed] ha acabado siendo [meant]. */
    @Synchronized fun fixed(typed: String, meant: String, sure: Boolean) {
        val from = typed.lowercase()
        // "iPhone" lleva sus mayúsculas; con todo en mayúsculas, no se sabe cuáles son suyas.
        val shouting = typed.length > 1 && typed.none(Char::isLowerCase)
        val to = if (!shouting && meant.drop(1).any(Char::isUpperCase)) meant else meant.lowercase()
        if (from == to.lowercase() || from.length < 2) return
        if (sure) {
            val list = fixes.getOrPut(from) { HashMap(2) }
            list[to] = maxOf(0f, list[to] ?: 0f) + 1f
        }
        slip(from, to.lowercase())?.let { slips[it.ordinal]++ }
        version++
    }

    /** No quería que [typed] pasara a ser [offered]. */
    @Synchronized fun refused(typed: String, offered: String) {
        fixes.getOrPut(typed.lowercase()) { HashMap(2) }[offered.lowercase()] = -1f
        undone++
        version++
    }

    /** Lo que esta persona quiere decir siempre que teclea [typed], si ya lo ha corregido a mano varias veces. */
    fun fix(typed: String, known: Boolean): String? {
        val list = fixes[typed.lowercase()] ?: return null
        val best = list.maxByOrNull { it.value } ?: return null
        val others = list.values.sumOf { maxOf(0f, it).toDouble() } - best.value
        // Si además es una palabra que usa tal cual, hace falta mucha más seguridad.
        val asIs = words[typed.lowercase()] ?: 0f
        return best.key.takeIf { best.value >= (if (known) 4f else 2f) && best.value > 2 * (others + asIs) }
    }

    fun refuses(typed: String, word: String) = (fixes[typed.lowercase()]?.get(word.lowercase()) ?: 0f) < 0f

    /** Cuánta ventaja extra hay que exigir a una corrección: más si suele deshacerlas, menos si las deja. */
    val caution: Float get() = ln((undone + 0.4f) / (undone + kept + 20f) / 0.02f).coerceIn(-0.7f, 2.5f)

    /** Lo que cuesta creer en cada tipo de despiste, según lo a menudo que le pasa. */
    fun cost(slip: Slip): Float =
        -ln((slips[slip.ordinal] + slip.chance * PRIOR_LETTERS) / (letters + PRIOR_LETTERS)).coerceIn(-7f, -2.5f)

    private fun fade() {
        total /= 2; letters /= 2; kept /= 2; undone /= 2
        for (i in slips.indices) slips[i] /= 2
        shrink(words)
        for (list in pairs.values) shrink(list)
        pairs.values.removeAll { it.isEmpty() }
        while (pairs.values.sumOf { it.size } > MAX_PAIRS) {
            for (list in pairs.values) list.values.removeAll { it <= 1f }
            if (!pairs.values.removeAll { it.isEmpty() }) break
        }
    }

    private fun shrink(counts: HashMap<String, Float>) {
        for (e in counts.entries) e.setValue(e.value / 2)
        counts.values.removeAll { it < 0.5f }
    }

    /** Olvida una palabra: ni se propone ni pesa. */
    @Synchronized fun forget(word: String) {
        val w = word.lowercase()
        words.remove(w)
        for (list in pairs.values) list.remove(w)
        pairs.keys.removeAll { key -> key.split(' ').any { it == w } }
        fixes.remove(w)
        for (list in fixes.values) list.keys.removeAll { it.lowercase() == w }
        version++
    }

    @Synchronized fun forgetFix(typed: String) {
        fixes.remove(typed.lowercase())
        version++
    }

    @Synchronized fun clear() {
        words.clear(); pairs.clear(); fixes.clear(); slips.fill(0f)
        letters = 0f; kept = 0f; undone = 0f; total = 0f
        version++
    }

    /** Al leer lo guardado. */
    fun restore(total: Float) { this.total = total }

    companion object {
        private const val MEMORY = 24_000f
        private const val MAX_PAIRS = 24_000
        private const val PRIOR_LETTERS = 1500f

        /** Qué clase de despiste convierte [meant] en [typed], si es uno solo. */
        fun slip(typed: String, meant: String): Slip? {
            val a = Letters.fold(typed)
            val b = Letters.fold(meant)
            var i = 0
            while (i < a.length && i < b.length && a[i] == b[i]) i++
            return when {
                a.length == b.length - 1 && a.substring(i) == b.substring(i + 1) -> Slip.MISSING
                a.length == b.length + 1 && a.substring(i + 1) == b.substring(i) ->
                    if (i > 0 && a[i] == a[i - 1]) Slip.DOUBLED else Slip.EXTRA
                a.length == b.length && i + 1 < a.length && a[i] == b[i + 1] && a[i + 1] == b[i] &&
                    a.substring(i + 2) == b.substring(i + 2) -> Slip.SWAPPED
                else -> null
            }
        }
    }
}
