package io.github.ignaciopmon.meaculpa.core

import kotlin.math.log10

/**
 * El vocabulario visto desde donde está el cursor: las mismas palabras del diccionario, con las que
 * vienen a cuento realzadas por lo que hay escrito antes y por lo que esta persona suele escribir.
 */
class Expectation(val dictionary: Dictionary, private val context: ContextModel?, internal val habits: Habits?) {
    internal val freq = dictionary.freq.copyOf()
    internal val best = dictionary.best.copyOf()
    internal val mass = dictionary.mass.copyOf()

    internal val accents = Accents(dictionary, context)

    /** Nodos cambiados y lo que valían, para deshacerlo sin recorrerlo todo. */
    private var touched = IntArray(1024)
    private var oldFreq = ShortArray(1024)
    private var oldBest = ShortArray(1024)
    private var oldMass = FloatArray(1024)
    private var count = 0

    /** Lo que suma cada palabra que usa esta persona, esté donde esté el cursor: son los primeros [kept] cambios. */
    private val mine = Extras()
    private var kept = 0
    private var clock = 0
    private var reviewed = 0
    private var upheaval = -1
    /** Las palabras que usa y las que pone al empezar una frase: dos listas largas que se repasan una y otra vez. */
    private val everywhere = Places(dictionary)
    private val starting = Places(dictionary)
    /** Las que más usa, por si no hay nada mejor que proponer. */
    private val regulars = IntArray(TOP)
    private var regular = 0

    /** Para qué se miró la última vez, y con qué costumbres: si no ha cambiado nada, ya está todo hecho. */
    private var seen: Before? = null
    private var seenRest = 1.0
    private var version = 0

    /** Frecuencia de cada `grade` de [ContextModel.successors], o −1 si aún no se ha calculado. */
    private val scales = ShortArray(ContextModel.GRADES)

    private val nodes = IntArray(TOP)
    private val scores = DoubleArray(TOP)
    private var found = 0

    /** Las palabras más probables ahora mismo, sin haber tecleado nada: nodo y probabilidad. */
    internal inline fun likely(each: (node: Int, probability: Double) -> Unit) {
        for (i in 0 until found) each(nodes[i], scores[i])
    }

    /** Lo que hay antes, con los números de [context]. */
    private var first = -1
    private var second = -1
    /** Lo que el contexto ha descontado a las palabras de las que no sabe nada. */
    internal var rest = 1.0
        private set

    /** Las palabras propias no están en ningún contexto: [rest] es el del idioma en el que se escribe. */
    fun look(before: Before, rest: Double = 1.0) {
        if (before == seen && rest == seenRest && (habits == null || habits.version == version && habits.upheaval == upheaval)) return
        seen = before
        seenRest = rest
        version = habits?.version ?: 0
        undo(kept)
        found = 0
        this.rest = rest
        if (habits != null) keepUp(habits)
        if (context != null) {
            first = context.id(before.first, dictionary)
            second = context.id(before.second, dictionary)
            this.rest = follow(context, first, 1.0)
            accents.doubts(before) { id, share -> follow(context, id, share) }
        }
        if (habits != null) {
            behind(habits.pairs[before.first], PAIR, PAIR_AFTER, starting.takeIf { before.first == Before.START })
            before.second?.let { behind(habits.pairs["$it ${before.first}"], TRIPLE, TRIPLE_AFTER) }
            for (i in 0 until regular) propose(regulars[i], value(regulars[i]))
        }
    }

    /** Lo que suele ir detrás de la palabra [id], si lo que hay escrito es ella con probabilidad [share]. */
    private fun follow(context: ContextModel, id: Int, share: Double): Double {
        scales.fill(-1)
        return context.successors(id, second) { line, grade, p ->
            val node = dictionary.nodeOf(line)
            if (node > 0) {
                val own = mine[node]
                val both = p * share + own
                // Casi todas son palabras que esta persona no usa, y entonces hay pocos valores distintos.
                var f = if (own == 0.0) scales[grade] else scaled(both).toShort()
                if (f < 0) { f = scaled(both).toShort(); scales[grade] = f }
                if (f > freq[node]) put(node, f)
                propose(node, both)
            }
        }
    }

    /** Lo que esta persona ha puesto otras veces en este mismo sitio. */
    private fun behind(list: Map<String, Float>?, weight: Double, after: Double, places: Places? = null) {
        if (list == null) return
        val share = weight / (list.values.sum() + after) / rest
        places?.open(list.size)
        for ((word, n) in list) {
            val node = places?.next(word) ?: dictionary.node(word)
            if (node <= 0) continue
            val p = value(node) + share * n
            raise(node, p)
            propose(node, p)
        }
    }

    /**
     * Pone al día lo que suele escribir. Con cada palabra se retoca solo esa; lo que se van apagando las
     * demás se nota poco, y se rehace todo de vez en cuando.
     */
    private fun keepUp(habits: Habits) {
        if (upheaval == habits.upheaval && habits.clock - reviewed <= Habits.FRESH) {
            for (i in habits.clock - clock downTo 1) use(habits, habits.fresh(i) ?: continue)
        } else {
            undo(0)
            mine.clear()
            regular = 0
            upheaval = habits.upheaval
            reviewed = habits.clock
            everywhere.open(habits.words.size)
            for (word in habits.words.keys) use(habits, word, everywhere.next(word))
        }
        clock = habits.clock
        kept = count
    }

    private fun use(habits: Habits, word: String, node: Int = dictionary.node(word)) {
        if (node <= 0) return
        val extra = habits.usual(word)
        mine[node] = extra
        // Si se ha deshecho puede valer menos que antes, y no solo más.
        put(node, maxOf(dictionary.freq[node], scaled(alone(node) + extra).toShort()))
        var i = 0
        while (i < regular && regulars[i] != node) i++
        if (extra <= 0) { if (i < regular) regulars[i] = regulars[--regular]; return }
        if (i == regular) { if (regular < TOP) regular++ else { i = rarest(); if (freq[regulars[i]] >= freq[node]) return } }
        regulars[i] = node
    }

    private fun rarest(): Int {
        var least = 0
        for (i in 1 until TOP) if (freq[regulars[i]] < freq[regulars[least]]) least = i
        return least
    }

    /** Frecuencia que tiene aquí la palabra de [node] para cualquiera, sin contar lo que suele escribir esta persona. */
    internal fun common(node: Int): Int {
        val p = context?.probability(first, second, dictionary.lineOf(node))
        return maxOf(dictionary.freq[node].toInt(), if (p == null) 0 else scaled(p))
    }

    /** Frecuencia de [second] justo detrás de [first] (nodos), en la escala de [freq]. */
    internal fun after(first: Int, second: Int): Int {
        val alone = dictionary.freq[second].toInt()
        val p = context?.probability(dictionary.lineOf(first), dictionary.lineOf(second)) ?: return alone
        return maxOf(alone, (100 * (9 + log10(p))).toInt())
    }

    /** Probabilidad que tiene ahora la palabra que acaba en [node]. */
    private fun value(node: Int) = if (freq[node] < 0) 0.0 else chance(freq[node].toInt())

    /** La que tiene para cualquiera, sin saber qué hay escrito. */
    private fun alone(node: Int) = chance(dictionary.freq[node].toInt())

    private fun scaled(probability: Double) = (100 * (9 + log10(probability))).toInt().coerceIn(0, HIGHEST)

    private fun raise(node: Int, probability: Double) {
        if (node <= 0 || dictionary.freq[node] < 0) return
        val f = scaled(probability).toShort()
        if (f > freq[node]) put(node, f)
    }

    /** La palabra de [node] pasa a valer [f], y con ella lo que hay por encima. */
    private fun put(node: Int, f: Short) {
        val was = freq[node]
        if (f == was) return
        val extra = (weight(f.toInt()) - weight(was.toInt())).toFloat()
        // Hay sitio de sobra para todo el camino hasta la raíz: así no se mira en cada paso.
        if (count + DEPTH > touched.size) {
            val size = 2 * touched.size
            touched = touched.copyOf(size); oldFreq = oldFreq.copyOf(size); oldBest = oldBest.copyOf(size); oldMass = oldMass.copyOf(size)
        }
        // Esto se hace decenas de miles de veces por palabra: con los campos a mano va bastante más deprisa.
        val freq = freq; val best = best; val mass = mass; val parent = dictionary.parent
        val touched = touched; val oldFreq = oldFreq; val oldBest = oldBest; val oldMass = oldMass
        var at = count
        var n = node
        while (true) {
            val top = best[n]
            val sum = mass[n]
            touched[at] = n; oldFreq[at] = freq[n]; oldBest[at] = top; oldMass[at] = sum
            at++
            if (n == node) freq[n] = f
            if (top < f) best[n] = f else if (top == was) best[n] = highest(n)
            mass[n] = sum + extra
            if (n == 0) break
            n = parent[n]
        }
        count = at
    }

    private fun highest(node: Int): Short {
        var most = freq[node]
        var c = dictionary.child[node]
        while (c != 0) { if (best[c] > most) most = best[c]; c = dictionary.sibling[c] }
        return most
    }

    private fun undo(to: Int) {
        val freq = freq; val best = best; val mass = mass
        val touched = touched; val oldFreq = oldFreq; val oldBest = oldBest; val oldMass = oldMass
        for (i in count - 1 downTo to) {
            val n = touched[i]
            freq[n] = oldFreq[i]; best[n] = oldBest[i]; mass[n] = oldMass[i]
        }
        count = to
    }

    private fun propose(node: Int, p: Double) {
        if (node <= 0 || found == TOP && p <= scores[TOP - 1]) return
        for (i in 0 until found) if (nodes[i] == node) {
            if (p <= scores[i]) return
            for (k in i until found - 1) { nodes[k] = nodes[k + 1]; scores[k] = scores[k + 1] }
            found--
            break
        }
        var i = if (found < TOP) found++ else TOP - 1
        while (i > 0 && scores[i - 1] < p) { nodes[i] = nodes[i - 1]; scores[i] = scores[i - 1]; i-- }
        nodes[i] = node
        scores[i] = p
    }

    internal companion object {
        /** De aquí no pasa la frecuencia de ninguna palabra, por mucho que venga a cuento. */
        const val HIGHEST = 900
        private const val TOP = 12
        /** Más de lo que mide la palabra más larga de un diccionario. */
        private const val DEPTH = 66
        /** Peso de lo que pone detrás de la última palabra y detrás de las dos últimas, y cuánto tarda en fiarse. */
        private const val PAIR = 0.2
        private const val PAIR_AFTER = 8.0
        private const val TRIPLE = 0.2
        private const val TRIPLE_AFTER = 0.4

        /** Las potencias que hacen falta, ya calculadas: con cada palabra se usan miles de veces. */
        private val WEIGHTS = DoubleArray(1000) { Math.pow(10.0, it / 100.0) }
        private val CHANCES = DoubleArray(1000) { Math.pow(10.0, it / 100.0 - 9) }
        private fun weight(f: Int) = if (f in WEIGHTS.indices) WEIGHTS[f] else Math.pow(10.0, f / 100.0)
        private fun chance(f: Int) = if (f in CHANCES.indices) CHANCES[f] else Math.pow(10.0, f / 100.0 - 9)
    }
}

/**
 * En qué nodo está cada palabra de una lista que cambia poco. Buscarlas en el diccionario era la mitad de lo que
 * costaba repasarla; como casi siempre salen las mismas y en el mismo orden, basta con recordar la última vez.
 */
private class Places(private val dictionary: Dictionary) {
    private var words = emptyArray<String?>()
    private var nodes = IntArray(0)
    private var old = words
    private var oldNodes = nodes
    private var at = 0
    private var from = 0

    /** Se va a recorrer la lista, que ahora tiene [size]. */
    fun open(size: Int) {
        old = words; oldNodes = nodes
        words = arrayOfNulls(size); nodes = IntArray(size)
        at = 0; from = 0
    }

    /** El de la siguiente, o −1 si no está. */
    fun next(word: String): Int {
        // Alguna puede haber entrado o salido desde la otra vez.
        var i = from
        while (i < old.size && i < from + 3 && old[i] !== word) i++
        val node = if (i < old.size && old[i] === word) { from = i + 1; oldNodes[i] } else dictionary.node(word)
        words[at] = word
        nodes[at++] = node
        return node
    }
}

/** Nodo → lo que suma, o 0. Un mapa normal crearía un objeto por cada consulta, y son miles por palabra. */
private class Extras {
    /** El 0 es un hueco: la raíz no es ninguna palabra. */
    private var nodes = IntArray(1024)
    private var extras = DoubleArray(1024)
    private var size = 0

    private fun slot(node: Int): Int {
        val last = nodes.size - 1
        var i = node * -0x61c88647 ushr 8 and last
        while (nodes[i] != node && nodes[i] != 0) i = i + 1 and last
        return i
    }

    operator fun get(node: Int): Double = extras[slot(node)]

    operator fun set(node: Int, extra: Double) {
        val i = slot(node)
        extras[i] = extra
        if (nodes[i] == node) return
        nodes[i] = node
        if (++size * 2 > nodes.size) grow()
    }

    private fun grow() {
        val oldNodes = nodes
        val oldExtras = extras
        nodes = IntArray(2 * oldNodes.size)
        extras = DoubleArray(2 * oldNodes.size)
        for (i in oldNodes.indices) if (oldNodes[i] != 0) slot(oldNodes[i]).let { nodes[it] = oldNodes[i]; extras[it] = oldExtras[i] }
    }

    fun clear() { nodes.fill(0); extras.fill(0.0); size = 0 }
}
