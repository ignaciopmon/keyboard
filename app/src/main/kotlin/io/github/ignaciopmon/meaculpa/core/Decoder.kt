package io.github.ignaciopmon.meaculpa.core

/** Un diccionario activo y lo que se descuenta a sus palabras (Zipf × 100). */
class Source(val dictionary: Dictionary, val penalty: Int = 0, val personal: Boolean = false)

/**
 * Qué idioma se está usando. Cada palabra terminada inclina un poco la balanza, así que al
 * cambiar de idioma las correcciones cambian con él en unas pocas palabras.
 */
class LanguageMix(private val dictionaries: List<Dictionary>) {
    private val share = DoubleArray(dictionaries.size) { if (it == 0) 1.0 else 0.25 }

    init { normalize() }

    fun penalty(index: Int): Int = (100 * Math.log10(share.max() / share[index])).toInt()

    fun sources() = dictionaries.mapIndexed { i, d -> Source(d, penalty(i)) }

    /** Devuelve true si ha cambiado algo. */
    fun saw(word: String): Boolean {
        if (dictionaries.size < 2) return false
        val evidence = DoubleArray(share.size) { i ->
            val f = dictionaries[i].frequency(word)
            if (f < 0) 0.0 else share[i] * Math.pow(10.0, f / 100.0)
        }
        val total = evidence.sum()
        if (total == 0.0) return false
        for (i in share.indices) share[i] = maxOf(FLOOR, share[i] + RATE * (evidence[i] / total - share[i]))
        normalize()
        return true
    }

    private fun normalize() {
        val sum = share.sum()
        for (i in share.indices) share[i] /= sum
    }

    private companion object {
        const val RATE = 0.12
        const val FLOOR = 0.08
    }
}

class Suggestions(val typed: String, val words: List<String>, val correction: String?) {
    companion object {
        val NONE = Suggestions("", emptyList(), null)
    }
}

/**
 * Busca qué palabras explican mejor unos toques.
 *
 * Cada candidata paga por dos cosas: lo lejos que cayeron los toques de donde *tú*
 * pones el dedo para esas letras ([Geometry.cost]) y lo rara que es la palabra. El
 * resultado es la palabra más probable, no la más parecida.
 */
class Decoder(
    private val geometry: Geometry,
    private val sources: List<Source>,
    /** Palabras que el usuario no quiere que se le corrijan. */
    private val untouchable: Set<String> = emptySet(),
) {
    private class Beam(val capacity: Int) {
        val node = IntArray(capacity)
        val cost = FloatArray(capacity)
        val rank = FloatArray(capacity)
        val edits = ByteArray(capacity)
        var size = 0
        private var worst = 0

        fun offer(n: Int, c: Float, e: Int, r: Float) {
            for (i in 0 until size) if (node[i] == n) {
                if (c < cost[i]) { cost[i] = c; rank[i] = r; edits[i] = e.toByte(); if (i == worst) findWorst() }
                return
            }
            if (size < capacity) {
                set(size++, n, c, e, r)
                if (size == capacity) findWorst()
            } else if (r < rank[worst]) {
                set(worst, n, c, e, r)
                findWorst()
            }
        }

        private fun set(i: Int, n: Int, c: Float, e: Int, r: Float) {
            node[i] = n; cost[i] = c; edits[i] = e.toByte(); rank[i] = r
        }

        private fun findWorst() {
            worst = 0
            for (i in 1 until size) if (rank[i] > rank[worst]) worst = i
        }
    }

    private class Candidate(val word: String, val score: Float, val completion: Boolean)

    private val alphabet: CharArray
    private val keyIndex: IntArray

    init {
        val letters = geometry.layout.keys.withIndex().filter { it.value.char?.let(Character::isLetter) == true }
        alphabet = CharArray(letters.size) { letters[it].value.char!! }
        keyIndex = IntArray(letters.size) { letters[it].index }
    }

    private fun column(c: Char): Int = alphabet.indexOf(c)

    /** Coste de cada letra en cada posición. */
    private fun costs(typed: String, taps: List<Tap?>): Array<FloatArray> = Array(typed.length) { i ->
        val tap = taps.getOrNull(i)
        val lower = Character.toLowerCase(typed[i])
        if (tap != null && tap.keyId == Letters.base(lower).toString()) {
            FloatArray(alphabet.size) { geometry.cost(keyIndex[it], tap.x, tap.y) }
        } else {
            // Letra sin toque (tilde elegida a mano, texto que ya estaba): se toma casi al pie de la letra.
            val base = Letters.base(lower)
            FloatArray(alphabet.size) { if (alphabet[it] == base) 0f else 7f }
        }
    }

    private fun letterCost(row: FloatArray, typed: Char, c: Char): Float {
        val base = Letters.base(c)
        val col = column(base)
        val own = if (col >= 0) row[col] else Geometry.MAX_COST
        return when {
            c == base && Letters.base(typed) != Character.toLowerCase(typed) -> own + EXPLICIT_ACCENT
            c != base && Character.toLowerCase(typed) != c -> own + ACCENT
            // "manana": quien no encuentra la ñ escribe n.
            c == 'ñ' -> minOf(own, (column('n').takeIf { it >= 0 }?.let { row[it] } ?: Geometry.MAX_COST) + TILDE)
            else -> own
        }
    }

    fun suggest(typed: String, taps: List<Tap?>, max: Int = 3): Suggestions {
        if (typed.isEmpty() || typed.length > 24) return Suggestions.NONE
        val costs = costs(typed, taps)
        val found = HashMap<String, Candidate>()
        for (source in sources) search(source, typed, costs, found)
        val ranked = found.values.sortedBy { it.score }

        val lower = typed.lowercase()
        val known = sources.mapNotNull { s ->
            s.dictionary.frequency(lower).takeIf { it >= 0 }?.minus(s.penalty)
        }.maxOrNull()
        // Con dos idiomas manda el que más la usa: "world" no es un apellido por estar en español
        // con mayúscula. Las palabras propias no cuentan: quizá se escribieron en mayúsculas.
        val spelled = sources.filter { !it.personal && it.dictionary.frequency(lower) >= 0 }
            .maxByOrNull { it.dictionary.frequency(lower) - it.penalty }?.dictionary?.spelling(lower)
        val accented = lower.any { Letters.base(it) != it }

        // Lo que costaría que la palabra fuera justo lo tecleado.
        val literal = typed.indices.sumOf { i -> literalCost(costs[i], typed[i]).toDouble() }.toFloat()
        val best = ranked.firstOrNull { !it.completion }
        // La misma palabra con su tilde: "comio" es "comió" aunque "como" sea más corriente.
        val sameLetters = ranked.firstOrNull { !it.completion && Letters.fold(it.word) == Letters.fold(lower) }
        val shouting = typed.length > 1 && typed.all(Character::isUpperCase)
        val correction = when {
            // Con solo las palabras propias, sin diccionario, todo lo demás parecería una errata.
            best == null || lower in untouchable || sources.all { it.personal } -> null
            // Una palabra que existe solo se cambia por su versión con tilde o, si algún toque
            // cayó justo en la frontera entre dos teclas, por otra muchísimo más corriente.
            known != null -> best.word.takeIf {
                // Una tilde puesta a mano no se quita, y a una palabra que existe no se le comen letras.
                if (accented || letters(it) != letters(lower)) return@takeIf false
                // "Te confirmo" y "te confirmó" existen las dos y dicen cosas distintas.
                if (lower.endsWith('o') && it.lowercase() == lower.dropLast(1) + 'ó') return@takeIf false
                val margin = if (Letters.fold(it) == Letters.fold(lower)) ACCENT_MARGIN else KNOWN_MARGIN
                it.lowercase() != lower && best.score + margin < literal + rarity(known)
            } ?: spelled?.takeIf { it != lower }
            sameLetters != null -> best.takeIf { letters(it.word) == letters(lower) && it.score + KNOWN_MARGIN < sameLetters.score }?.word ?: sameLetters.word
            // En mayúsculas, lo que no está en el diccionario suele ser una sigla: "SEPE", "VOX".
            shouting && Letters.bare(best.word) != Letters.bare(lower) -> null
            // Mejor dejar en paz las abreviaturas ("ubi", "xq") y los alargamientos ("holaaa").
            // Tampoco las comillas simples ("'hola'") ni los posesivos.
            isShorthand(lower, best.word) || isStretched(lower) || '\'' in lower -> null
            best.score + MARGIN < literal + rarity(unknownFrequency(typed.length)) -> best.word
            else -> null
        }?.let { Letters.matchCase(it, typed) }?.takeIf { it != typed }

        val words = LinkedHashSet<String>()
        correction?.let { words += it }
        for (candidate in ranked) {
            if (words.size >= max) break
            val shown = Letters.matchCase(candidate.word, typed)
            if (shown != typed) words += shown
        }
        return Suggestions(typed, words.toList(), correction)
    }

    private fun letters(word: String) = word.count { it != '\'' }

    private fun isShorthand(typed: String, word: String) =
        typed.length < 3 && Letters.fold(word) != Letters.fold(typed) || typed.length == 3 && word.length != 3

    private fun isStretched(typed: String) =
        (2 until typed.length).any { typed[it] == typed[it - 1] && typed[it] == typed[it - 2] }

    private fun literalCost(row: FloatArray, typed: Char): Float {
        val col = column(Letters.base(typed))
        return if (col >= 0) row[col] else 0f
    }

    private fun unknownFrequency(length: Int) = if (length <= 3) 150 else 60

    private fun rarity(freq: Int): Float = LANGUAGE * (780 - freq) / 100f

    private fun search(source: Source, typed: String, costs: Array<FloatArray>, out: HashMap<String, Candidate>) {
        val d = source.dictionary
        val n = typed.length
        val maxEdits = if (n <= 2) 0 else if (n <= 5) 1 else 2
        val beams = Array(n + 1) { Beam(BEAM) }
        fun rank(node: Int, cost: Float) = cost + rarity(d.best[node] - source.penalty)
        beams[0].offer(0, 0f, 0, 0f)

        for (i in 0 until n) {
            val beam = beams[i]
            for (s in 0 until beam.size) {
                val node = beam.node[s]
                val cost = beam.cost[s]
                val edits = beam.edits[s].toInt()
                var c = d.child[node]
                while (c != 0) {
                    val ch = d.char[c]
                    val hit = cost + letterCost(costs[i], typed[i], ch)
                    if (ch == '\'') {
                        // El apóstrofo no se teclea: "dont" → "don't".
                        var g = d.child[c]
                        while (g != 0) {
                            val total = cost + ACCENT + letterCost(costs[i], typed[i], d.char[g])
                            beams[i + 1].offer(g, total, edits, rank(g, total))
                            g = d.sibling[g]
                        }
                    } else if (hit - cost < Geometry.MAX_COST) {
                        beams[i + 1].offer(c, hit, edits, rank(c, hit))
                    }
                    if (edits < maxEdits) {
                        // Falta una letra, o dos están cambiadas de orden.
                        val skipped = cost + if (ch == d.char[node]) DOUBLE_LETTER else MISSING
                        var g = d.child[c]
                        while (g != 0) {
                            val total = skipped + letterCost(costs[i], typed[i], d.char[g])
                            beams[i + 1].offer(g, total, edits + 1, rank(g, total))
                            if (i + 1 < n) {
                                val swapped = cost + SWAPPED + letterCost(costs[i + 1], typed[i + 1], ch) +
                                    letterCost(costs[i], typed[i], d.char[g])
                                if (d.char[g] != ch) beams[i + 2].offer(g, swapped, edits + 1, rank(g, swapped))
                            }
                            g = d.sibling[g]
                        }
                    }
                    c = d.sibling[c]
                }
                if (edits < maxEdits && i > 0) {
                    // Sobra una letra; si repite la anterior, casi seguro que fue un doble toque.
                    val total = cost + if (typed[i] == typed[i - 1]) DOUBLE_LETTER else EXTRA
                    beams[i + 1].offer(node, total, edits + 1, rank(node, total))
                }
            }
        }

        val end = beams[n]
        for (s in 0 until end.size) {
            val node = end.node[s]
            val f = d.freq[node].toInt()
            if (f >= 0) add(out, d, node, end.cost[s] + rarity(f - source.penalty), false)
        }
        if (n >= 2) complete(d, source, end, out)
    }

    private fun complete(d: Dictionary, source: Source, end: Beam, out: HashMap<String, Candidate>) {
        class Open(val node: Int, val cost: Float, val rank: Float)
        val open = java.util.PriorityQueue<Open>(64) { a, b -> a.rank.compareTo(b.rank) }
        fun push(node: Int, cost: Float) {
            var c = d.child[node]
            while (c != 0) {
                val total = cost + PER_LETTER
                open += Open(c, total, total + rarity(d.best[c] - source.penalty))
                c = d.sibling[c]
            }
        }
        val order = (0 until end.size).sortedBy { end.rank[it] }.take(12)
        for (s in order) push(end.node[s], end.cost[s] + COMPLETION)
        var steps = 0
        var results = 0
        while (open.isNotEmpty() && steps++ < 160 && results < 4) {
            val state = open.poll()!!
            val f = d.freq[state.node].toInt()
            if (f >= 0 && f == d.best[state.node].toInt()) {
                add(out, d, state.node, state.cost + rarity(f - source.penalty), true)
                results++
            } else if (f >= 0) {
                add(out, d, state.node, state.cost + rarity(f - source.penalty), true)
            }
            push(state.node, state.cost)
        }
    }

    private fun add(out: HashMap<String, Candidate>, d: Dictionary, node: Int, score: Float, completion: Boolean) {
        val lower = d.wordAt(node)
        val old = out[lower]
        if (old == null || score < old.score) out[lower] = Candidate(d.style(lower, node), score, completion)
    }

    companion object {
        private const val BEAM = 90
        private const val LANGUAGE = 1.9f
        private const val ACCENT = 0.25f
        private const val EXPLICIT_ACCENT = 3f
        private const val TILDE = 1.2f
        private const val MISSING = 5f
        private const val EXTRA = 5f
        private const val DOUBLE_LETTER = 3f
        private const val SWAPPED = 4f
        private const val COMPLETION = 1.2f
        private const val PER_LETTER = 0.15f
        private const val MARGIN = 0.6f
        private const val ACCENT_MARGIN = 1.1f
        private const val KNOWN_MARGIN = 3.5f
    }
}
