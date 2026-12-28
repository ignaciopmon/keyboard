package io.github.ignaciopmon.meaculpa.core

/** Un diccionario activo, lo que se descuenta a sus palabras (Zipf × 100) y cómo se ve desde el cursor. */
class Source(val dictionary: Dictionary, val penalty: Int = 0, val personal: Boolean = false, val view: Expectation? = null) {
    internal val freq get() = view?.freq ?: dictionary.freq
    internal val best get() = view?.best ?: dictionary.best
    internal val mass get() = view?.mass ?: dictionary.mass
    internal val accents by lazy(LazyThreadSafetyMode.NONE) { view?.accents ?: Accents(dictionary, null) }
    /**
     * [lower] con sus mayúsculas: las que le pone esta persona o, si no se sabe, las del diccionario. A una palabra
     * corriente no le basta con una vez, que suele ser un título, y al deslizar saldría así sin preguntar.
     */
    internal fun style(lower: String, node: Int): String =
        view?.habits?.form(lower, if (personal || dictionary.freq[node] < EVERYDAY) 1f else 2f) ?: dictionary.style(lower, node)
    fun frequency(word: String): Int = dictionary.node(word).let { if (it <= 0) -1 else freq[it].toInt() }
    /** Como [frequency], pero para cualquiera: sin las costumbres de esta persona. */
    fun common(word: String): Int = dictionary.node(word).let { if (it <= 0) -1 else view?.common(it) ?: dictionary.freq[it].toInt() }

    private companion object {
        /** De las que van una vez con mayúscula, vuelven a ir con ella nueve de cada diez por debajo de esto, y siete por encima. */
        const val EVERYDAY = 450
    }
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

        fun clear() { size = 0; worst = 0 }

        /** Ya no puede entrar nada peor que [r]. */
        fun closedTo(r: Float) = size == capacity && r >= rank[worst]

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

    /** Una letra tecleada y lo que cuesta que fuera cada tecla ([keys]) y cada letra del diccionario ([letters]). */
    private class Row(val typed: Char, val tap: Tap?, val keys: FloatArray) {
        /** NaN hasta que hace falta: en cada pulsación se consulta miles de veces, casi siempre las mismas. */
        val letters = FloatArray(LATIN) { Float.NaN }
    }

    /** Las de la última búsqueda: al añadir una letra, las demás siguen valiendo. */
    private var rows = emptyArray<Row>()

    /** Coste de cada letra en cada posición. */
    private fun costs(typed: String, taps: List<Tap?>): Array<FloatArray> {
        val old = rows
        rows = Array(typed.length) { i ->
            val tap = taps.getOrNull(i)
            old.getOrNull(i)?.takeIf { it.typed == typed[i] && it.tap === tap } ?: Row(typed[i], tap, keyCosts(typed, i, tap))
        }
        return Array(typed.length) { rows[it].keys }
    }

    private fun keyCosts(typed: String, i: Int, tap: Tap?): FloatArray {
        val lower = Character.toLowerCase(typed[i])
        if (tap != null && (typed[i] == ' ' || tap.keyId == Letters.base(lower).toString())) {
            return FloatArray(alphabet.size) { geometry.cost(keyIndex[it], tap.x, tap.y) }
        }
        // Letra sin toque (tilde elegida a mano, texto que ya estaba): se toma casi al pie de la letra.
        val base = Letters.base(lower)
        return FloatArray(alphabet.size) { if (alphabet[it] == base) 0f else 7f }
    }

    private fun letterCost(row: Row, c: Char): Float {
        if (c.code >= LATIN) return letterCost(row.keys, row.typed, c)
        val known = row.letters[c.code]
        return if (known.isNaN()) letterCost(row.keys, row.typed, c).also { row.letters[c.code] = it } else known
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

    /** [behind] son las palabras que ya hay escritas delante, por si a la vez que esta les falta una tilde. */
    fun suggest(typed: String, taps: List<Tap?>, before: Before = Before.NOTHING, max: Int = 3, behind: Written? = null): Suggestions {
        if (typed.isEmpty() || typed.length > 24) return Suggestions.NONE
        val costs = costs(typed, taps)
        val found = HashMap<String, Candidate>()
        val lower = typed.lowercase()
        val everyone = sources.mapNotNull { s -> (if (s.personal) s.frequency(lower) else s.common(lower)).takeIf { it >= 0 }?.minus(s.penalty) }.maxOrNull()
        // Haberla dejado escrita una vez no basta para defenderla.
        val usual = (habits?.words?.get(lower) ?: 0f) >= USUAL
        val known = if (usual && everyone != null) sources.mapNotNull { s -> s.frequency(lower).takeIf { it >= 0 }?.minus(s.penalty) }.max() else everyone
        val next = DoubleArray(alphabet.size + 1)
        for (source in sources) search(source, typed, taps, costs, found, next, split = known == null)
        // Con la sexta letra se admite un despiste más y hay que volver a andarlo todo desde la primera: era una tecla
        // ocho veces más lenta que las de al lado. Las dos de antes le dejan hecha la mitad.
        if (typed.length in LONG - 1..LONG) for (source in sources) walk(source, 2).follow(typed.length - 2)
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
            // Una palabra que existe solo se cambia si algún toque cayó justo en la frontera entre dos teclas y
            // hay otra muchísimo más corriente, o por ella misma con tilde si lo pide la frase.
            known != null -> (if (best.word == lower) tilded(ranked, lower) ?: best else best).let { other ->
                other.word.takeIf {
                    // Una tilde puesta a mano no se quita, y a una palabra que existe no se le comen letras.
                    if (accented || letters(it) != letters(lower) || Letters.fold(it) == Letters.fold(lower)) return@takeIf false
                    // «Hola, Nina»: la mayúscula dice que es un nombre, y no una niña.
                    if (name && spelled?.any(Character::isUpperCase) == true && it.none(Character::isUpperCase)) return@takeIf false
                    // Que hoy haya escrito mucho "caso" no dice que ahora no sea "cazo": lo que suele poner sirve
                    // para dejar lo tecleado, no para cambiarlo por otra palabra.
                    val score = other.score + rarity(likely(it, Source::common)) - rarity(likely(it, Source::frequency))
                    // Con «manana» y «mañana» no se duda del dedo, sino de la eñe: si suele ponerla, las veces que se
                    // coló sin ella no cuentan, y las erratas que ha deshecho, poco. Las que ha dejado, como siempre,
                    // menos para una palabrota: «mi cono de helado» no lo es por mucho que se fíe del teclado.
                    if (Letters.bare(it) == Letters.bare(lower) && !prefers(lower, it)) {
                        val prudence = if (it in rude) maxOf(0f, caution) * SLIGHT else minOf(caution, caution * SLIGHT)
                        score + KNOWN_MARGIN + prudence < literal + rarity(everyone!!)
                    } else score + KNOWN_MARGIN + caution < literal + rarity(known)
                }
            } ?: accent(typed, before, behind) ?: spelled?.takeIf { it != lower }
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

    /** Entre lo encontrado, [word] con su eñe, salvo que ya haya dicho que no la quería. */
    private fun tilded(ranked: List<Candidate>, word: String) = ranked.firstOrNull {
        !it.completion && Letters.bare(it.word) == Letters.bare(word) && Letters.fold(it.word) != Letters.fold(word) &&
            habits?.refuses(word, it.word) != true && !isRude(it.word)
    }

    /** ¿Suele escribir [word] así más que como [other]? */
    private fun prefers(word: String, other: String): Boolean {
        val words = habits?.words ?: return false
        val times = words[word] ?: 0f
        return times >= USUAL && times > (words[other.lowercase()] ?: 0f)
    }

    /** [typed] con la tilde que le falta detrás de [behind], sin saber aún qué vendrá después. */
    private fun accent(typed: String, before: Before, behind: Written?): String? {
        if (sources.none { !it.personal && it.accents.ways(typed.lowercase()) > 1 }) return null
        val text = if (behind == null) Written(listOf(typed), listOf(true), before)
            else Written(behind.words + typed, behind.open + true, behind.before)
        return accents(text, ' ')?.last()?.takeIf { it != typed }
    }

    /**
     * [text] con las tildes que le faltan, ahora que se cierra con [end] (un espacio o un signo), o null si
     * está bien. Manda el idioma en el que la frase es más corriente.
     */
    fun accents(text: Written, end: Char): List<String>? {
        var chosen: Source? = null
        var most = 0.0
        var read: Source? = null
        for (source in sources) {
            if (source.personal) continue
            val likely = source.accents.read(text, end) - source.penalty / 100.0 * text.words.size
            read = source
            if (chosen == null || likely > most) { chosen = source; most = likely }
        }
        val source = chosen ?: return null
        if (read !== source) source.accents.read(text, end)
        // Quien deshace erratas mal corregidas no está diciendo que no quiera tildes: esas las recuerda una a una.
        val prudence = maxOf(0f, caution) * SLIGHT / LANGUAGE.toDouble()
        var out: MutableList<String>? = null
        for (i in text.words.indices) {
            val node = source.accents.wanted(text, i, end, prudence)
            if (node <= 0) continue
            val word = source.dictionary.wordAt(node)
            if (!welcome(text, i, word)) continue
            (out ?: text.words.toMutableList().also { out = it })[i] = Letters.matchCase(source.style(word, node), text.words[i])
        }
        return out?.takeIf { it != text.words }
    }

    /** ¿Le parecerá bien a esta persona que la palabra [i] de [text] pase a ser [accented]? */
    private fun welcome(text: Written, i: Int, accented: String): Boolean {
        val words = text.words.map(String::lowercase)
        val plain = words[i]
        if (isRude(accented) || plain in untouchable || habits?.refuses(plain, accented) == true) return false
        // Lo que ha dejado sin tilde alguna vez se queda así en esa frase, y si ya van varias, en todas.
        for (from in 0..i) for (to in i + 1..words.size) if (to - from > 1 && words.subList(from, to).joinToString(" ") in untouchable) return false
        if (untouchable.count { ' ' in it && plain in it.split(' ') } >= ALWAYS) return false
        // Y lo que suele dejar sin ella justo ahí: detrás de las mismas dos palabras, o entre las mismas dos.
        val pairs = habits?.pairs ?: return true
        val first = if (i > 0) words[i - 1] else text.before.first
        val second = if (i > 1) words[i - 2] else if (i == 1) text.before.first else text.before.second
        val next = words.getOrNull(i + 1)
        fun usual(here: Float?, accented: Float?) = here != null && here >= USUAL && here > 2 * (accented ?: 0f)
        return !(second != null && pairs["$second $first"].let { usual(it?.get(plain), it?.get(accented)) }) &&
            !(next != null && usual(pairs["$first $plain"]?.get(next), pairs["$first $accented"]?.get(next)))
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
        // Ni con la palabra más corriente saldría a cuenta. Mirar lo de delante, buscar y volver a mirar es lo más
        // caro que se hace con un espacio, y así solo se hace cuando puede servir de algo.
        if (least(costs) + JOIN_MARGIN + caution >= apart + space) { look(second); return null }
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

    /** Ninguna palabra puede costar menos que esto para lo tecleado; con un pelo de margen, por los redondeos. */
    private fun least(costs: Array<FloatArray>): Float {
        var sum = rarity(Expectation.HIGHEST) - 0.01f
        for (i in costs.indices) sum += minOf(costs[i].min(), surplus(i))
        return sum
    }

    /** Lo que cuesta que la letra [i] sobre. */
    private fun surplus(i: Int): Float {
        val typed = rows[i].typed
        // Si repite la anterior, casi seguro que fue un doble toque.
        return if (i > 0 && typed == rows[i - 1].typed) doubled else if (Character.toLowerCase(typed) == 'h') minOf(extra, SPELLING) else extra
    }

    /** Lo corriente que es [word] en el idioma en el que más lo es, o −1. */
    private inline fun likely(word: String, read: Source.(String) -> Int) =
        sources.maxOf { s -> s.read(word).let { if (it < 0) -1 else it - s.penalty } }

    /**
     * [word] con sus mayúsculas. Con dos idiomas manda el que más la usa: "world" no es un apellido
     * por estar en español con mayúscula. Si esta persona la escribe a su manera, vale la suya, y si lo hace
     * de varias ("Mercedes" y "mercedes"), la que haya puesto.
     */
    private fun spelling(word: String): String? {
        if (habits != null && word in habits.cases) return habits.always(word) ?: word
        return sources.filter { !it.personal && it.dictionary.frequency(word) >= 0 }
            .maxByOrNull { it.dictionary.frequency(word) - it.penalty }?.dictionary?.spelling(word)
    }

    private fun isRude(word: String) = word.lowercase().let { it in rude && (habits?.words?.get(it) ?: 0f) < 2f }

    /** El cursor está ahora detrás de [before]: lo que se busque a partir de aquí lo tiene en cuenta. */
    fun look(before: Before) {
        for (kind in walks) kind.values.forEach { it.forget() }
        var rest = 1.0
        var least = Int.MAX_VALUE
        for (source in sources) {
            val view = source.view ?: continue
            if (source.personal) { view.look(before, rest); continue }
            view.look(before)
            if (source.penalty < least) { least = source.penalty; rest = view.rest }
        }
    }

    /** Sin nada tecleado todavía: las palabras que mejor siguen a lo escrito y lo probable que es cada letra. */
    fun predict(max: Int = 3): Suggestions {
        val found = HashMap<String, Double>()
        val next = DoubleArray(alphabet.size + 1)
        for (source in sources) {
            val d = source.dictionary
            val share = Math.pow(10.0, -source.penalty / 100.0)
            source.view?.likely { node, p ->
                val word = source.style(d.wordAt(node), node)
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

    /**
     * Las palabras de [source] que pueden empezar por lo tecleado con [maxEdits] despistes como mucho, letra a letra.
     * Se guarda lo andado: una letra más es un paso más, no volver a empezar.
     */
    private inner class Walk(private val source: Source, private val maxEdits: Int) {
        private val d = source.dictionary
        private val best = source.best
        private var walked = emptyArray<Row>()
        /** Hasta dónde se ha llegado de [walked]. */
        private var done = 0
        /** Lo que queda en pie tras cada letra. */
        private val beams = ArrayList<Beam>()

        /** Las palabras ya no son igual de probables que antes. */
        fun forget() { walked = emptyArray(); done = 0 }

        /** Llega hasta la letra [to] de lo tecleado. */
        fun follow(to: Int): List<Beam> {
            var from = 0
            while (from < done && from < rows.size && walked[from] === rows[from]) from++
            walked = rows
            done = maxOf(from, to)
            while (beams.size <= to) beams += Beam(BEAM)
            for (i in from until to) beams[i + 1].clear()
            if (from == 0) { beams[0].clear(); beams[0].offer(0, 0f, 0, 0f) }
            for (i in from until to) {
                if (i > 0 && maxEdits > 0) swapped(i - 1)
                step(i)
            }
            return beams
        }

        private fun rank(node: Int, cost: Float) = cost + rarity(best[node] - source.penalty)

        private fun step(i: Int) {
            val beam = beams[i]
            val next = beams[i + 1]
            val row = rows[i]
            val surplus = surplus(i)
            for (s in 0 until beam.size) {
                val node = beam.node[s]
                val cost = beam.cost[s]
                val edits = beam.edits[s].toInt()
                var c = d.child[node]
                while (c != 0) {
                    val ch = d.char[c]
                    val hit = cost + letterCost(row, ch)
                    if (ch == '\'') {
                        // El apóstrofo no se teclea: "dont" → "don't".
                        var g = d.child[c]
                        while (g != 0) {
                            val total = cost + ACCENT + letterCost(row, d.char[g])
                            next.offer(g, total, edits, rank(g, total))
                            g = d.sibling[g]
                        }
                    } else if (hit - cost < Geometry.MAX_COST) {
                        next.offer(c, hit, edits, rank(c, hit))
                    }
                    if (edits < maxEdits) {
                        // Falta una letra. Lo que cuelga de [c] es como mucho igual de corriente que lo mejor de ahí.
                        val skipped = cost + if (ch == d.char[node]) DOUBLE_LETTER else if (ch == 'h') minOf(missing, SPELLING) else missing
                        if (!next.closedTo(rank(c, skipped))) {
                            var g = d.child[c]
                            while (g != 0) {
                                val total = skipped + letterCost(row, d.char[g])
                                next.offer(g, total, edits + 1, rank(g, total))
                                g = d.sibling[g]
                            }
                        }
                    }
                    c = d.sibling[c]
                }
                // Sobra una letra; la primera solo si es una hache ("hechar").
                if (edits < maxEdits && (i > 0 || row.keys[column('h')] < 1f)) {
                    val total = cost + surplus
                    next.offer(node, total, edits + 1, rank(node, total))
                }
            }
        }

        /** La letra [i] y la siguiente están cambiadas de orden. */
        private fun swapped(i: Int) {
            val beam = beams[i]
            val next = beams[i + 2]
            for (s in 0 until beam.size) {
                val edits = beam.edits[s].toInt()
                if (edits >= maxEdits) continue
                var c = d.child[beam.node[s]]
                while (c != 0) {
                    val ch = d.char[c]
                    val second = beam.cost[s] + swap + letterCost(rows[i + 1], ch)
                    if (!next.closedTo(rank(c, second))) {
                        var g = d.child[c]
                        while (g != 0) {
                            if (d.char[g] != ch) {
                                val total = second + letterCost(rows[i], d.char[g])
                                next.offer(g, total, edits + 1, rank(g, total))
                            }
                            g = d.sibling[g]
                        }
                    }
                    c = d.sibling[c]
                }
            }
        }
    }

    /** Por número de despistes. */
    private val walks = Array(3) { HashMap<Source, Walk>() }

    private fun walk(source: Source, edits: Int) = walks[edits].getOrPut(source) { Walk(source, edits) }

    private fun search(
        source: Source, typed: String, taps: List<Tap?>, costs: Array<FloatArray>,
        out: HashMap<String, Candidate>, next: DoubleArray, split: Boolean,
    ) {
        val d = source.dictionary
        val freq = source.freq
        val n = typed.length
        val maxEdits = if (n < 2) 0 else if (n <= LONG) 1 else 2
        val beams = walk(source, maxEdits).follow(n)

        val end = beams[n]
        for (s in 0 until end.size) {
            val node = end.node[s]
            val f = freq[node].toInt()
            if (f >= 0) add(out, source, node, end.cost[s] + rarity(f - source.penalty), false)
            if (end.edits[s] < maxEdits) {
                // Se ha quedado sin poner la última letra.
                var c = d.child[node]
                while (c != 0) {
                    if (freq[c] >= 0) add(out, source, c, end.cost[s] + (if (d.char[c] == d.char[node]) doubled else missing) + rarity(freq[c] - source.penalty), false)
                    c = d.sibling[c]
                }
            }
            follow(source, node, Math.exp(-end.cost[s].toDouble()) * Math.pow(10.0, -source.penalty / 100.0), next)
        }
        if (n >= 2) complete(d, source, end, out)
        if (split && n >= 4 && !source.personal) splits(source, typed, taps, beams, out)
    }

    /**
     * Dos palabras pegadas: faltó el espacio ("ala casa") o el dedo dio en la tecla de encima ("holanque").
     * La segunda se busca tal cual, sin más despistes: con ellos, cualquier cosa sería dos palabras.
     */
    private fun splits(
        source: Source, typed: String, taps: List<Tap?>, beams: List<Beam>, out: HashMap<String, Candidate>,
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
                    val hit = letterCost(rows[i], d.char[c])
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
            val word = source.style(d.wordAt(t.head), t.head) + " " + source.style(d.wordAt(t.node), t.node)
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
                add(out, source, state.node, state.cost + rarity(f - source.penalty), true)
                if (f == best[state.node].toInt()) results++
            }
            push(state.node, state.cost)
        }
    }

    private fun add(out: HashMap<String, Candidate>, source: Source, node: Int, score: Float, completion: Boolean) {
        val lower = source.dictionary.wordAt(node)
        val old = out[lower]
        if (old == null || score < old.score) out[lower] = Candidate(source.style(lower, node), score, completion)
    }

    companion object {
        private const val BEAM = 90
        /** Hasta tantas letras se admite un solo despiste; desde ahí, dos. */
        private const val LONG = 5
        /** Hasta aquí llegan las letras de los diccionarios. */
        private const val LATIN = 0x180
        private const val LANGUAGE = 1.6f
        /** Lo que cuenta para las tildes la prudencia que piden las demás correcciones. */
        private const val SLIGHT = 0.2f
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
        private const val KNOWN_MARGIN = 2.5f
        private const val NAME_MARGIN = 2.5f
        private const val TWO_WORDS = 3f
        private const val JOIN_MARGIN = 2f
        private const val MISSING_SPACE = 4.5f
        /** En la barra espaciadora se pulsa en cualquier sitio: cada punto es menos probable que en una letra. */
        private const val WIDE = 1.4f
        private const val TAILS = 40
        private const val SPELLING = 3.4f
        /** Veces que hay que dejar una palabra sin su tilde en un sitio para que sea una costumbre. */
        private const val USUAL = 2f
        /** Frases en las que hay que rechazar la tilde de una palabra para que no se le vuelva a poner. */
        private const val ALWAYS = 3
        /** Cuánto pesa lo que se va escribiendo al decidir qué tecla se quería. */
        private const val AIM = 0.9f
        private val EMPHATIC = "no si sí ya ay uy oy eh ah oh uf ja je va".split(' ').toSet()
        /** Letras que suenan igual o casi, y que no son vecinas en el teclado o se confunden igualmente. */
        private val SOUNDS = mapOf('b' to "v", 'v' to "b", 'g' to "j", 'j' to "g", 's' to "zc", 'z' to "sc", 'c' to "zsk", 'k' to "c")
    }
}
