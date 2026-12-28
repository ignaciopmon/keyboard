package io.github.ignaciopmon.meaculpa.core

/** Un diccionario activo, lo que se descuenta a sus palabras (Zipf × 100) y cómo se ve desde el cursor. */
class Source(val dictionary: Dictionary, val penalty: Int = 0, val personal: Boolean = false, val view: Expectation? = null) {
    internal val freq get() = view?.freq ?: dictionary.freq
    internal val best get() = view?.best ?: dictionary.best
    internal val mass get() = view?.mass ?: dictionary.mass
    fun frequency(word: String): Int = dictionary.node(word).let { if (it <= 0) -1 else freq[it].toInt() }
    /** Como [frequency], pero para cualquiera: sin las costumbres de esta persona. */
    fun common(word: String): Int = dictionary.node(word).let { if (it <= 0) -1 else view?.common(it) ?: dictionary.freq[it].toInt() }
}

/**
 * Qué idioma se está usando. Cada palabra terminada inclina un poco la balanza, así que al
 * cambiar de idioma las correcciones cambian con él en unas pocas palabras.
 */
class LanguageMix(private val views: List<Expectation>) {
    private val dictionaries = views.map { it.dictionary }
    private val share = DoubleArray(dictionaries.size) { if (it == 0) 1.0 else 0.25 }

    init { normalize() }

    fun penalty(index: Int): Int = (100 * Math.log10(share.max() / share[index])).toInt()

    fun sources() = views.mapIndexed { i, v -> Source(v.dictionary, penalty(i), view = v) }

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

class Suggestions(
    val typed: String,
    val words: List<String>,
    val correction: String?,
    /** Lo que cuesta creer que la siguiente tecla sea cada una (ver [Geometry.hitTest]). */
    val odds: FloatArray? = null,
    /** Lo improbable que es la mejor explicación de lo tecleado. */
    val score: Float = 0f,
) {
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
    private val habits: Habits? = null,
    /** Palabrotas y demás: no se proponen por las buenas ni se corrige nada hacia ellas. */
    private val rude: Set<String> = emptySet(),
    /** Abreviaturas de chat y siglas: no son faltas aunque no vengan en ningún diccionario. */
    private val chat: Set<String> = emptySet(),
) {
    private class Beam(val capacity: Int) {
        val node = IntArray(capacity)
        val cost = FloatArray(capacity)
        val rank = FloatArray(capacity)
        val edits = ByteArray(capacity)
        var size = 0
        private var worst = 0

        fun offer(n: Int, c: Float, e: Int, r: Float) {
            // Si es peor que el peor, tampoco mejora al mismo nodo si ya estaba: no hace falta buscarlo.
            if (size == capacity && r >= rank[worst]) return
            for (i in 0 until size) if (node[i] == n) {
                if (c < cost[i]) { cost[i] = c; rank[i] = r; edits[i] = e.toByte(); if (i == worst) findWorst() }
                return
            }
            if (size < capacity) {
                set(size++, n, c, e, r)
                if (size == capacity) findWorst()
            } else {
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
    private val spaceKey = geometry.layout.keys.indexOfFirst { it.kind == KeyKind.SPACE }
    private val missing = habits?.cost(Habits.Slip.MISSING) ?: MISSING
    private val extra = habits?.cost(Habits.Slip.EXTRA) ?: EXTRA
    private val doubled = habits?.cost(Habits.Slip.DOUBLED) ?: DOUBLE_LETTER
    private val swap = habits?.cost(Habits.Slip.SWAPPED) ?: SWAPPED
    private val caution = habits?.caution ?: 0f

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
        if (tap != null && (typed[i] == ' ' || tap.keyId == Letters.base(lower).toString())) {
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
            // "haver", "zapato" con s: no es el dedo, es la duda.
            else -> SOUNDS[base]?.let { twins ->
                twins.fold(own) { least, t -> minOf(least, (column(t).takeIf { it >= 0 }?.let { row[it] } ?: Geometry.MAX_COST) + SPELLING) }
            } ?: own
        }
    }

    fun suggest(typed: String, taps: List<Tap?>, before: Before = Before.NOTHING, max: Int = 3): Suggestions {
        if (typed.isEmpty() || typed.length > 24) return Suggestions.NONE
        val costs = costs(typed, taps)
        val found = HashMap<String, Candidate>()
        val lower = typed.lowercase()
        val known = sources.mapNotNull { s -> s.frequency(lower).takeIf { it >= 0 }?.minus(s.penalty) }.maxOrNull()
        val next = DoubleArray(alphabet.size + 1)
        for (source in sources) search(source, typed, taps, costs, found, next, split = known == null)
        val ranked = found.values.sortedBy { it.score }

        val spelled = spelling(lower)
        val accented = lower.any { Letters.base(it) != it }

        // Lo que costaría que la palabra fuera justo lo tecleado.
        val literal = typed.indices.sumOf { i -> literalCost(costs[i], typed[i]).toDouble() }.toFloat()
        val best = ranked.firstOrNull { !it.completion && habits?.refuses(lower, it.word) != true && !(isRude(it.word) && it.word != lower) }
        val fix = habits?.fix(lower, known != null)
        // La misma palabra con su tilde: "comio" es "comió" aunque "como" sea más corriente.
        val sameLetters = ranked.firstOrNull { !it.completion && Letters.fold(it.word) == Letters.fold(lower) }
        val shouting = typed.length > 1 && typed.all(Character::isUpperCase)
        // La mayúscula del principio de la frase la pone el teclado; en medio, es de un nombre.
        val name = !shouting && typed.length > 1 && Character.isUpperCase(typed[0]) && !before.first.startsWith("<")
        val correction = when {
            // Con solo las palabras propias, sin diccionario, todo lo demás parecería una errata.
            sources.all { it.personal } || lower in untouchable -> null
            // En portugués "é" y "à" son palabras aunque no vengan en la lista.
            accented && typed.length == 1 -> null
            // Lo que ya ha corregido a mano varias veces no hay que adivinarlo.
            fix != null -> fix.split(' ').joinToString(" ") { if (it.any(Character::isUpperCase)) it else spelling(it) ?: it }
            best == null -> null
            // Una palabra que existe solo se cambia por su versión con tilde o, si algún toque
            // cayó justo en la frontera entre dos teclas, por otra muchísimo más corriente.
            known != null -> best.word.takeIf {
                // Una tilde puesta a mano no se quita, y a una palabra que existe no se le comen letras.
                if (accented || letters(it) != letters(lower)) return@takeIf false
                // "Te confirmo" y "te confirmó", o "lo publico" y "público", dicen cosas distintas.
                // "Marta confirmo", en cambio, solo puede ser "confirmó".
                val mine = lower.endsWith('o') && (before.first.startsWith("<") || before.first in EITHER_PERSON)
                val margin = when {
                    Letters.fold(it) != Letters.fold(lower) -> KNOWN_MARGIN
                    lower.endsWith('o') && it.lowercase() == lower.dropLast(1) + 'ó' -> if (mine) return@takeIf false else PAST_MARGIN
                    else -> if (lower.endsWith('o') && before.first in CLITICS) KNOWN_MARGIN else ACCENT_MARGIN
                }
                // Que hoy haya escrito "él vino" no dice si ahora es "el coche" o "él", ni "caso" que no sea
                // "cazo": lo que suele poner sirve para dejar lo tecleado, no para cambiarlo por otra palabra.
                val score = best.score + rarity(likely(it, Source::common)) - rarity(likely(it, Source::frequency))
                it.lowercase() != lower && score + margin + caution < literal + rarity(known)
            } ?: spelled?.takeIf { it != lower }
            sameLetters != null -> best.takeIf { letters(it.word) == letters(lower) && it.score + KNOWN_MARGIN < sameLetters.score }?.word ?: sameLetters.word
            // En mayúsculas, lo que no está en el diccionario suele ser una sigla: "SEPE", "VOX".
            shouting && Letters.bare(best.word) != Letters.bare(lower) -> null
            // Mejor dejar en paz las abreviaturas ("ubi", "xq") y los alargamientos ("holaaa").
            // Tampoco las comillas simples ("'hola'") ni los posesivos.
            lower in chat || isStretched(lower) || '\'' in lower -> null
            // "He visto a Enzo" no es "a eso": un nombre solo se cambia por otro, y con más motivo.
            name && best.word.none(Character::isUpperCase) -> null
            best.score + MARGIN + caution + brevity(lower, best.word) + (if (name) NAME_MARGIN else 0f) <
                literal + rarity(unknownFrequency(typed.length)) -> best.word
            else -> null
        }?.let { Letters.matchCase(it, typed) }?.takeIf { it != typed }

        val words = LinkedHashSet<String>()
        correction?.let { words += it }
        for (candidate in ranked) {
            if (words.size >= max) break
            val shown = Letters.matchCase(candidate.word, typed)
            if (shown != typed && (!isRude(candidate.word) || Letters.fold(candidate.word) == Letters.fold(lower))) words += shown
        }
        return Suggestions(
            typed, words.toList(), correction, odds(next),
            minOf(best?.score ?: Float.MAX_VALUE, literal + rarity(known ?: unknownFrequency(typed.length))),
        )
    }

    /**
     * "ro o" → "robó": el dedo dio en la barra en vez de en una letra. [typed] trae el espacio y [apart]
     * es lo improbables que son las dos partes por separado; [first] y [second], lo que había antes de cada una.
     */
    fun join(typed: String, taps: List<Tap?>, apart: Float, first: Before, second: Before): String? {
        val at = typed.indexOf(' ')
        val tap = taps.getOrNull(at)
        if (tap == null || typed.length !in 4..24 || spaceKey < 0) return null
        val costs = costs(typed, taps)
        val space = geometry.cost(spaceKey, tap.x, tap.y) + WIDE
        // Un toque en plena barra no se discute.
        if (costs[at].min() > space + 5f) return null
        look(first)
        val found = HashMap<String, Candidate>()
        for (source in sources) if (!source.personal) search(source, typed, taps, costs, found, DoubleArray(alphabet.size + 1), split = false)
        look(second)
        // El espacio puede sobrar o ser una letra, pero lo demás no se tira: "salgo d trabajar" no es "salgo
        // trabajar". Y una abreviatura suelta es una palabra, no la letra que le falta a la de al lado.
        val least = if (typed.lowercase().split(' ').any { it in chat }) typed.length else typed.length - 1
        val best = found.values.filter { !it.completion && !isRude(it.word) && letters(it.word) >= least }.minByOrNull { it.score } ?: return null
        return Letters.matchCase(best.word, typed).takeIf { best.score + JOIN_MARGIN + caution < apart + space }
    }

    /** Lo corriente que es [word] en el idioma en el que más lo es, o −1. */
    private inline fun likely(word: String, read: Source.(String) -> Int) =
        sources.maxOf { s -> s.read(word).let { if (it < 0) -1 else it - s.penalty } }

    /**
     * [word] con sus mayúsculas. Con dos idiomas manda el que más la usa: "world" no es un apellido
     * por estar en español con mayúscula. Las palabras propias no cuentan: quizá se escribieron en mayúsculas.
     */
    private fun spelling(word: String) = sources.filter { !it.personal && it.dictionary.frequency(word) >= 0 }
        .maxByOrNull { it.dictionary.frequency(word) - it.penalty }?.dictionary?.spelling(word)

    private fun isRude(word: String) = word.lowercase().let { it in rude && (habits?.words?.get(it) ?: 0f) < 2f }

    /** El cursor está ahora detrás de [before]: lo que se busque a partir de aquí lo tiene en cuenta. */
    fun look(before: Before) = sources.forEach { it.view?.look(before) }

    /** Sin nada tecleado todavía: las palabras que mejor siguen a lo escrito y lo probable que es cada letra. */
    fun predict(max: Int = 3): Suggestions {
        val found = HashMap<String, Double>()
        val next = DoubleArray(alphabet.size + 1)
        for (source in sources) {
            val d = source.dictionary
            val share = Math.pow(10.0, -source.penalty / 100.0)
            source.view?.likely { node, p ->
                val word = d.style(d.wordAt(node), node)
                if (!isRude(word)) found[word] = maxOf(found[word] ?: 0.0, p * share)
            }
            follow(source, 0, share, next)
        }
        return Suggestions("", found.entries.sortedByDescending { it.value }.take(max).map { it.key }, null, odds(next))
    }

    /** Suma a [next] lo probable que es cada letra detrás de [node]; en la última casilla, que acabe la palabra. */
    private fun follow(source: Source, node: Int, weight: Double, next: DoubleArray) {
        val d = source.dictionary
        var c = d.child[node]
        while (c != 0) {
            val column = column(Letters.base(d.char[c]))
            if (column >= 0) next[column] += weight * source.mass[c]
            c = d.sibling[c]
        }
        if (source.freq[node] >= 0) next[alphabet.size] += weight * Math.pow(10.0, source.freq[node] / 100.0)
    }

    private fun odds(next: DoubleArray): FloatArray? {
        val total = next.sum()
        if (total <= 0) return null
        val out = FloatArray(geometry.layout.keys.size) { Float.NaN }
        // Siempre queda sitio para una palabra que no está en ningún diccionario.
        fun cost(mass: Double) = AIM * -Math.log(0.85 * mass / total + 0.15 / next.size).toFloat()
        for (i in alphabet.indices) out[keyIndex[i]] = cost(next[i])
        val end = next[alphabet.size]
        if (spaceKey >= 0) out[spaceKey] = cost(end)
        geometry.layout.keys.forEachIndexed { i, key -> if (key.id == "." || key.id == ",") out[i] = cost(0.08 * end) }
        return out
    }

    private fun letters(word: String) = word.count { it != '\'' }

    /** En dos o tres letras hay poco de lo que fiarse, y pueden ser una abreviatura. */
    private fun brevity(typed: String, word: String) = when {
        Letters.fold(word) == Letters.fold(typed) -> 0f
        typed.length < 3 -> 1.5f
        typed.length == 3 && word.length != 3 -> 0.7f
        else -> 0f
    }

    private fun isStretched(typed: String) =
        (2 until typed.length).any { typed[it] == typed[it - 1] && typed[it] == typed[it - 2] } ||
            // Con dos ya vale en las que se alargan aposta: "noo", "sii".
            typed.length == 3 && typed[2] == typed[1] && typed.dropLast(1) in EMPHATIC

    private fun literalCost(row: FloatArray, typed: Char): Float {
        val col = column(Letters.base(typed))
        return if (col >= 0) row[col] else 0f
    }

    private fun unknownFrequency(length: Int) = if (length <= 3) 150 else 60

    private fun rarity(freq: Int): Float = LANGUAGE * (780 - freq) / 100f

    private fun search(
        source: Source, typed: String, taps: List<Tap?>, costs: Array<FloatArray>,
        out: HashMap<String, Candidate>, next: DoubleArray, split: Boolean,
    ) {
        val d = source.dictionary
        val freq = source.freq
        val best = source.best
        val n = typed.length
        val maxEdits = if (n < 2) 0 else if (n <= 5) 1 else 2
        val beams = Array(n + 1) { Beam(BEAM) }
        fun rank(node: Int, cost: Float) = cost + rarity(best[node] - source.penalty)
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
                        val skipped = cost + if (ch == d.char[node]) DOUBLE_LETTER else if (ch == 'h') minOf(missing, SPELLING) else missing
                        var g = d.child[c]
                        while (g != 0) {
                            val total = skipped + letterCost(costs[i], typed[i], d.char[g])
                            beams[i + 1].offer(g, total, edits + 1, rank(g, total))
                            if (i + 1 < n) {
                                val swapped = cost + swap + letterCost(costs[i + 1], typed[i + 1], ch) +
                                    letterCost(costs[i], typed[i], d.char[g])
                                if (d.char[g] != ch) beams[i + 2].offer(g, swapped, edits + 1, rank(g, swapped))
                            }
                            g = d.sibling[g]
                        }
                    }
                    c = d.sibling[c]
                }
                // Sobra una letra; la primera solo si es una hache ("hechar").
                if (edits < maxEdits && (i > 0 || costs[0][column('h')] < 1f)) {
                    // Si repite la anterior, casi seguro que fue un doble toque.
                    val total = cost + if (i > 0 && typed[i] == typed[i - 1]) doubled else if (Character.toLowerCase(typed[i]) == 'h') minOf(extra, SPELLING) else extra
                    beams[i + 1].offer(node, total, edits + 1, rank(node, total))
                }
            }
        }

        val end = beams[n]
        for (s in 0 until end.size) {
            val node = end.node[s]
            val f = freq[node].toInt()
            if (f >= 0) add(out, d, node, end.cost[s] + rarity(f - source.penalty), false)
            if (end.edits[s] < maxEdits) {
                // Se ha quedado sin poner la última letra.
                var c = d.child[node]
                while (c != 0) {
                    if (freq[c] >= 0) add(out, d, c, end.cost[s] + (if (d.char[c] == d.char[node]) doubled else missing) + rarity(freq[c] - source.penalty), false)
                    c = d.sibling[c]
                }
            }
            follow(source, node, Math.exp(-end.cost[s].toDouble()) * Math.pow(10.0, -source.penalty / 100.0), next)
        }
        if (n >= 2) complete(d, source, end, out)
        if (split && n >= 4 && !source.personal) splits(source, typed, taps, costs, beams, out)
    }

    /**
     * Dos palabras pegadas: faltó el espacio ("ala casa") o el dedo dio en la tecla de encima ("holanque").
     * La segunda se busca tal cual, sin más despistes: con ellos, cualquier cosa sería dos palabras.
     */
    private fun splits(
        source: Source, typed: String, taps: List<Tap?>, costs: Array<FloatArray>, beams: Array<Beam>, out: HashMap<String, Candidate>,
    ) {
        class Tail(val head: Int, val node: Int, val cost: Float, val rank: Float)
        val d = source.dictionary
        val freq = source.freq
        val n = typed.length
        val tails = Array(n + 1) { ArrayList<Tail>() }
        for (i in 1 until n) {
            val beam = beams[i]
            var head = -1
            var least = Float.MAX_VALUE
            for (s in 0 until beam.size) {
                val f = freq[beam.node[s]].toInt()
                if (f < 0 || beam.edits[s] > 0) continue
                val total = beam.cost[s] + rarity(f - source.penalty)
                if (total < least) { least = total; head = beam.node[s] }
            }
            if (head < 0) continue
            tails[i] += Tail(head, 0, least + MISSING_SPACE, 0f)
            val tap = taps.getOrNull(i)
            if (tap != null && spaceKey >= 0 && i < n - 1) {
                val cost = geometry.cost(spaceKey, tap.x, tap.y)
                if (cost < 5f) tails[i + 1] += Tail(head, 0, least + cost + WIDE, 0f)
            }
        }
        for (i in 1 until n) {
            val states = tails[i].apply { sortBy { it.rank } }
            for (t in states.take(TAILS)) {
                var c = d.child[t.node]
                while (c != 0) {
                    val hit = letterCost(costs[i], typed[i], d.char[c])
                    if (hit < 6f) {
                        val cost = t.cost + hit
                        tails[i + 1] += Tail(t.head, c, cost, cost + rarity(d.best[c] - source.penalty))
                    }
                    c = d.sibling[c]
                }
            }
        }
        for (t in tails[n].sortedBy { it.rank }.take(TAILS)) {
            if (d.freq[t.node] < 0) continue
            val f = source.view?.after(t.head, t.node) ?: d.freq[t.node].toInt()
            val word = d.style(d.wordAt(t.head), t.head) + " " + d.style(d.wordAt(t.node), t.node)
            val score = t.cost + rarity(f - source.penalty) + TWO_WORDS
            if (score < (out[word]?.score ?: Float.MAX_VALUE)) out[word] = Candidate(word, score, false)
        }
    }

    private fun complete(d: Dictionary, source: Source, end: Beam, out: HashMap<String, Candidate>) {
        class Open(val node: Int, val cost: Float, val rank: Float)
        val freq = source.freq
        val best = source.best
        val open = java.util.PriorityQueue<Open>(64) { a, b -> a.rank.compareTo(b.rank) }
        fun push(node: Int, cost: Float) {
            var c = d.child[node]
            while (c != 0) {
                val total = cost + PER_LETTER
                open += Open(c, total, total + rarity(best[c] - source.penalty))
                c = d.sibling[c]
            }
        }
        val order = (0 until end.size).sortedBy { end.rank[it] }.take(12)
        for (s in order) push(end.node[s], end.cost[s] + COMPLETION)
        var steps = 0
        var results = 0
        while (open.isNotEmpty() && steps++ < 160 && results < 4) {
            val state = open.poll()!!
            val f = freq[state.node].toInt()
            if (f >= 0) {
                add(out, d, state.node, state.cost + rarity(f - source.penalty), true)
                if (f == best[state.node].toInt()) results++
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
        private const val LANGUAGE = 1.6f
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
        private const val ACCENT_MARGIN = 0.5f
        private const val PAST_MARGIN = 1.2f
        private const val KNOWN_MARGIN = 2.5f
        private const val NAME_MARGIN = 2.5f
        private const val TWO_WORDS = 3f
        private const val JOIN_MARGIN = 2f
        private const val MISSING_SPACE = 4.5f
        /** En la barra espaciadora se pulsa en cualquier sitio: cada punto es menos probable que en una letra. */
        private const val WIDE = 1.4f
        private const val TAILS = 40
        private const val SPELLING = 3.4f
        /** Cuánto pesa lo que se va escribiendo al decidir qué tecla se quería. */
        private const val AIM = 0.9f
        private val EMPHATIC = "no si sí ya ay uy oy eh ah oh uf ja je va".split(' ').toSet()
        /** Detrás de estas, un verbo acabado en -o puede ser yo ahora o alguien antes. */
        private val EITHER_PERSON = "yo ya no me te le lo la os nos les los las y o que si como cuando donde porque pero también siempre nunca hoy así aquí".split(' ').toSet()
        private val CLITICS = "yo me te le lo la os nos les los las no".split(' ').toSet()
        /** Letras que suenan igual o casi, y que no son vecinas en el teclado o se confunden igualmente. */
        private val SOUNDS = mapOf('b' to "v", 'v' to "b", 'g' to "j", 'j' to "g", 's' to "zc", 'z' to "sc", 'c' to "zsk", 'k' to "c")
    }
}
