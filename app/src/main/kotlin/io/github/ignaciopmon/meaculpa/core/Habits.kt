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
    /** Lo que se ha dicho hace poco vuelve más: son [words], pero con prisa por olvidar. */
    internal val lately = Echo(400f)
    /**
     * Cómo escribe las palabras que no siempre pone como el diccionario, y las que no vienen en él: cuántas
     * veces de cada manera, sin contar las que empiezan frase, que la mayúscula se la pone el teclado.
     */
    val cases = HashMap<String, HashMap<String, Float>>()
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
        lately.saw(w)
        fresh[clock++ and FRESH - 1] = w
        total++
        letters += w.length
        version++
        if (total > MEMORY) fade()
    }

    /** Lo que apuntó [saw] no era: se ha deshecho, o esa palabra ha pasado a ser otra. */
    @Synchronized fun unsaw(word: String, before: Before) {
        val w = word.lowercase()
        fun less(counts: HashMap<String, Float>) {
            val left = (counts[w] ?: return) - 1f
            if (left > 0) counts[w] = left else counts.remove(w)
        }
        less(words)
        for (key in listOfNotNull(before.first, before.second?.let { "$it ${before.first}" })) {
            val list = pairs[key] ?: continue
            less(list)
            if (list.isEmpty()) pairs.remove(key)
        }
        lately.unsaw(w)
        fresh[clock++ and FRESH - 1] = w
        total = maxOf(0f, total - 1)
        letters = maxOf(0f, letters - w.length)
        version++
    }

    /** Las últimas [FRESH] palabras, solo en memoria: quien mira las costumbres se pone al día con ellas. */
    private val fresh = arrayOfNulls<String>(FRESH)
    internal var clock = 0
        private set
    /** La última es la 1. */
    internal fun fresh(back: Int) = fresh[clock - back and FRESH - 1]
    /** Sube cuando cambia algo más que la última palabra. */
    internal var upheaval = 0
        private set

    /** Lo que suma a la probabilidad de [word], en cualquier sitio, que esta persona la use. */
    internal fun usual(word: String): Double =
        USUAL * (words[word] ?: 0f) / (total + USUAL_AFTER) + LATELY * lately.of(word) / (lately.total + LATELY_AFTER)

    /**
     * Ha puesto [word] con estas mayúsculas porque ha querido, y no por empezar frase. [usual] es como viene en
     * el diccionario, si viene. Con [sure], porque le ha quitado o puesto la mayúscula a lo que le proponía.
     */
    @Synchronized fun cased(word: String, usual: String?, sure: Boolean = false) {
        val w = word.lowercase()
        val ways = cases[w] ?: run {
            if (word == usual) return
            HashMap<String, Float>(2).also { ways ->
                cases[w] = ways
                // Hasta ahora la escribía como todo el mundo: las veces que no empezaba frase.
                if (usual != null) ways[usual] = minOf(PRIOR, (words[w] ?: 0f) - STARTS.sumOf { (pairs[it]?.get(w) ?: 0f).toDouble() }.toFloat()).coerceAtLeast(0f)
            }
        }
        ways[word] = (ways[word] ?: 0f) + 1f
        if (sure) ways[word] = maxOf(ways.getValue(word), 2f, 3 * (ways.filterKeys { it != word }.values.maxOrNull() ?: 0f))
        version++
    }

    /** Cómo suele escribir [lower], o null si no se sabe, si lo hace de varias maneras o si no van [least] veces. */
    fun form(lower: String, least: Float = 1f): String? {
        if (cases.isEmpty()) return null
        val ways = cases[lower] ?: return null
        val best = ways.maxByOrNull { it.value } ?: return null
        return best.key.takeIf { best.value >= least && best.value > 2 * (ways.values.sum() - best.value) }
    }

    /** Como [form], pero solo si es siempre así: basta para corregirla. */
    fun always(lower: String): String? {
        val ways = cases[lower] ?: return null
        val best = ways.maxByOrNull { it.value } ?: return null
        return best.key.takeIf { best.value >= ALWAYS && best.value >= 0.9f * ways.values.sum() }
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
        for (list in cases.values) shrink(list)
        cases.values.removeAll { it.isEmpty() }
        upheaval++
        // De las que no caben se van solo las que sobran, empezando por las menos vistas.
        var spare = pairs.values.sumOf { it.size } - MAX_PAIRS
        var least = 0.5f
        while (spare > 0) {
            for (list in pairs.values) if (spare > 0) list.values.removeAll { it <= least && spare-- > 0 }
            least *= 2
        }
        pairs.values.removeAll { it.isEmpty() }
    }

    private fun shrink(counts: HashMap<String, Float>) {
        val each = counts.entries.iterator()
        for (e in each) if (e.value / 2 < 0.5f) each.remove() else e.setValue(e.value / 2)
    }

    /** Olvida una palabra: ni se propone ni pesa. */
    @Synchronized fun forget(word: String) {
        val w = word.lowercase()
        fixes.remove(w)
        unlearn(setOf(w))
    }

    /** Estas, en minúsculas, no eran palabras: como si no se hubieran escrito. En qué se corrigieron sí se recuerda. */
    @Synchronized fun unlearn(gone: Set<String>) {
        words.keys.removeAll(gone)
        cases.keys.removeAll(gone)
        lately.forget(gone)
        // Son miles de listas, y casi siempre se olvida una sola palabra: al dejar una errata bien escrita.
        val only = gone.singleOrNull()
        pairs.entries.removeAll { (key, list) ->
            if (only != null) list.remove(only) else list.keys.removeAll(gone)
            mentions(key, gone, only)
        }
        for (list in fixes.values) list.keys.removeAll { to -> to.lowercase().split(' ').any { it in gone } }
        fixes.values.removeAll { it.isEmpty() }
        fresh.fill(null)
        upheaval++
        version++
    }

    /** ¿Está alguna de [gone] entre las palabras de [key], que son una o dos? */
    private fun mentions(key: String, gone: Set<String>, only: String?): Boolean {
        val cut = key.indexOf(' ')
        if (cut < 0) return key in gone
        if (only == null) return key.substring(0, cut) in gone || key.substring(cut + 1) in gone
        return only.length == cut && key.startsWith(only) || only.length == key.length - cut - 1 && key.endsWith(only)
    }

    @Synchronized fun forgetFix(typed: String) {
        fixes.remove(typed.lowercase())
        version++
    }

    @Synchronized fun clear() {
        words.clear(); pairs.clear(); fixes.clear(); slips.fill(0f)
        cases.clear(); lately.clear(); fresh.fill(null)
        upheaval++
        letters = 0f; kept = 0f; undone = 0f; total = 0f
        version++
    }

    /** Para guardarlo con calma sin que nadie espere: pasarlo a texto tarda bastante más que copiarlo. */
    @Synchronized fun copy() = Habits().also {
        fun table(from: Map<String, HashMap<String, Float>>, into: HashMap<String, HashMap<String, Float>>) {
            for ((k, v) in from) into[k] = HashMap(v)
        }
        it.words += words
        table(pairs, it.pairs); table(fixes, it.fixes); table(cases, it.cases)
        slips.copyInto(it.slips)
        it.letters = letters; it.kept = kept; it.undone = undone; it.total = total
        it.remember(recent())
    }

    /** Para guardar [lately]. */
    fun recent(): Map<String, Float> = lately.now()
    fun remember(recent: Map<String, Float>) = lately.restore(recent)

    /** Al leer lo guardado. */
    fun restore(total: Float) { this.total = total; upheaval++ }

    companion object {
        /** La misma que en la 2.0: con menos, quien viene de ella olvidaría de golpe la mitad al escribir la primera palabra. */
        private const val MEMORY = 24_000f
        private const val MAX_PAIRS = 24_000
        private const val PRIOR_LETTERS = 1500f
        internal const val FRESH = 64
        /** Cuánto pesa cada recuento y cuántas palabras tarda en fiarse de él; ajustados tecleando diálogos como `LearnBench`. */
        private const val USUAL = 0.2
        private const val USUAL_AFTER = 600f
        private const val LATELY = 0.2
        private const val LATELY_AFTER = 250f
        /** Con más veces de estas ya no se tiene en cuenta cómo escribía una palabra antes de empezar a fijarse. */
        private const val PRIOR = 4f
        private const val ALWAYS = 3f
        private val STARTS = listOf(Before.START, Before.QUESTION, Before.SHOUT)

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

/** Recuentos que se apagan según se escribe: al cabo de [half] palabras, cada vez cuenta la mitad. */
internal class Echo(half: Float) {
    private val growth = Math.pow(2.0, 1.0 / half).toFloat()
    private val counts = HashMap<String, Float>()
    /** En vez de encoger todo lo de antes con cada palabra, crece lo que vale la nueva. */
    private var unit = 1f
    private var sum = 0f
    val total get() = sum / unit

    fun of(word: String) = (counts[word] ?: 0f) / unit

    fun saw(word: String) {
        unit *= growth
        counts[word] = (counts[word] ?: 0f) + unit
        sum += unit
        if (unit > 64) settle()
    }

    /** La última vez de [word] no cuenta. */
    fun unsaw(word: String) {
        val old = counts[word] ?: return
        val left = old - unit
        if (left > LEAST * unit) counts[word] = left else counts.remove(word)
        sum -= old - maxOf(0f, counts[word] ?: 0f)
    }

    /** Lo que queda de cada una, sin lo que ya no se nota. */
    fun now(): Map<String, Float> = counts.mapValues { it.value / unit }.filterValues { it >= LEAST }

    /** Vuelve a contar en unidades de ahora. */
    private fun settle() = restore(now())

    fun forget(gone: Set<String>) { if (counts.keys.removeAll(gone)) sum = counts.values.sum() }
    fun restore(saved: Map<String, Float>) { counts.clear(); counts += saved; unit = 1f; sum = counts.values.sum() }
    fun clear() { counts.clear(); sum = 0f }

    private companion object {
        const val LEAST = 0.05f
    }
}
