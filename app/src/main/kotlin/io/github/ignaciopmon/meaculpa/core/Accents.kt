package io.github.ignaciopmon.meaculpa.core

import kotlin.math.log10

/**
 * Unas palabras seguidas tal como están escritas, separadas por un espacio, y lo que hay delante de la
 * primera. Las que no son de [open] ya están decididas: cuentan para las de al lado, pero no se tocan.
 */
class Written(val words: List<String>, val open: List<Boolean>, val before: Before)

/**
 * Qué tildes pide una frase escrita sin ellas. «que» y «qué», o «esta» y «está», existen las dos, y cuál
 * toca lo dicen las palabras de al lado, que también pueden estar sin su tilde: en «como estas» cada una
 * depende de la otra. Por eso se comparan todas las maneras de acentuar las últimas palabras a la vez y se
 * suma, para cada una, lo probables que son las que la llevan y las que no.
 */
internal class Accents(private val dictionary: Dictionary, private val context: ContextModel?) {
    private var size = 0
    /** Para cada palabra, sus formas (la escrita, la primera): nodo, número en el modelo, frecuencia y peso. */
    private val forms = IntArray(WINDOW)
    private val nodes = Array(WINDOW) { IntArray(FORMS) }
    private val ids = Array(WINDOW) { IntArray(FORMS) }
    private val alone = Array(WINDOW) { DoubleArray(FORMS) }
    private val weight = Array(WINDOW) { DoubleArray(FORMS) }
    private val path = IntArray(WINDOW)
    private val twins = IntArray(2 * FORMS)

    private val old = OLD.map(dictionary::node).filter { it > 0 }.toIntArray()
    private val starts = IntArray(3) { id(Before.SPECIAL[it]) }
    private var opening = UNMARKED
    /** Detrás de un saludo empieza otra frase, aunque nadie ponga la coma: «hola que tal». */
    private val hello = if (dictionary.node("hola") > 0) id("hola") else Int.MIN_VALUE

    private fun id(word: String?) = context?.id(word, dictionary) ?: -1

    /** Cuántas maneras hay de escribir [word], que va sin tildes, contando la que no lleva ninguna. */
    fun ways(word: String): Int { size = 0; add(word, true); return forms[0] }

    private fun add(word: String, open: Boolean) {
        val i = size++
        val node = dictionary.node(word)
        nodes[i][0] = node
        ids[i][0] = id(word)
        // Lo que no está en el diccionario no dice nada de sus vecinas.
        alone[i][0] = if (node > 0) dictionary.freq[node] / 100.0 - 9 else UNKNOWN
        forms[i] = 1
        if (!open || node <= 0 || word.any { Letters.base(it) != it }) return
        for (t in 0 until dictionary.twins(word, twins)) {
            val twin = twins[t]
            if (twin == node || twin in old || forms[i] == FORMS) continue
            val k = forms[i]++
            nodes[i][k] = twin
            ids[i][k] = dictionary.lineOf(twin)
            alone[i][k] = dictionary.freq[twin] / 100.0 - 9
        }
    }

    /**
     * Compara las maneras de acentuar [text], que se cierra con [end] (un espacio o un signo). Devuelve lo
     * probable que es el conjunto en este idioma, en potencias de diez; lo demás se pregunta después.
     */
    fun read(text: Written, end: Char): Double {
        size = 0
        for (i in text.words.indices) add(text.words[i].lowercase(), text.open[i])
        for (i in 0 until size) weight[i].fill(0.0)
        opening = if (end == '?') ASKED else if (end == '!') SHOUTED else UNMARKED
        walk(0, id(text.before.first), id(text.before.second), 0.0, asked = text.before.first.startsWith("<"))
        var total = 0.0
        for (k in 0 until forms[0]) total += weight[0][k]
        return log10(total)
    }

    /**
     * Recorre las formas de la palabra [i] detrás de [first] y [second], con [sum] acumulado hasta aquí. Casi
     * nadie abre las preguntas, así que puede haber una sin su signo en cualquier sitio, pero solo una ([asked]).
     */
    private fun walk(i: Int, first: Int, second: Int, sum: Double, asked: Boolean) {
        if (i == size) {
            val p = Math.pow(10.0, sum)
            for (k in 0 until size) weight[k][path[k]] += p
        } else if (first == starts[0] || first == hello) {
            for (s in starts.indices) if (opening[s] > -9) step(i, starts[s], -1, sum + opening[s], true)
        } else {
            step(i, first, second, sum, asked)
            if (!asked) step(i, starts[1], -1, sum + UNOPENED, true)
        }
    }

    private fun step(i: Int, first: Int, second: Int, sum: Double, asked: Boolean) {
        for (k in 0 until forms[i]) {
            path[i] = k
            val known = context != null && nodes[i][k] > 0
            walk(i + 1, ids[i][k], first, sum + if (known) context!!.log(first, second, ids[i][k], alone[i][k]) else alone[i][k], asked)
        }
    }

    /**
     * Qué parte de las veces la última palabra de [before], escrita sin tilde, sería en realidad cada una de
     * las que la llevan: lo que suele seguir a «cómo» también viene a cuento detrás de «como».
     */
    fun doubts(before: Before, each: (id: Int, share: Double) -> Unit) {
        if (before.first.startsWith("<") || ways(before.first) < 2) return
        read(Written(listOf(before.first), listOf(true), Before(before.second ?: Before.START)), ' ')
        val total = weight[0].sum()
        for (k in 1 until forms[0]) if (weight[0][k] > DOUBT * total) each(ids[0][k], weight[0][k] / total)
    }

    /** La forma con tilde más probable de la palabra [i], o 0 si no la tiene. */
    private fun best(i: Int): Int {
        var best = 0
        for (k in 1 until forms[i]) if (best == 0 || weight[i][k] > weight[i][best]) best = k
        return best
    }

    /** Nodo de la forma con tilde que pide la palabra [i] de lo último leído, si gana con holgura, o −1; [caution] se suma a la holgura. */
    fun wanted(text: Written, i: Int, end: Char, caution: Double): Int {
        val k = best(i)
        if (k == 0) return -1
        val plain = text.words[i].lowercase()
        val last = i == size - 1
        val open = last && end == ' '
        val next = if (last) "" else text.words[i + 1].lowercase()
        // «como te» no dice nada hasta que llega «llamas» o «dije», y una tilde puesta ya no se quita.
        if (i == size - 2 && end == ' ' && next in EMPTY) return -1
        // «Aun así» se ve tan a menudo mal escrito que el modelo no las distingue.
        if (plain == "aun" && Letters.fold(next) == "asi") return -1
        var gain = log10(weight[i][k] / weight[i][0])
        if (last && !open) {
            // Detrás de «mi» o de «tu» viene lo que es mío o tuyo: si ahí se acaba la frase, son «mí» y «tú».
            if (plain in ENDING) gain += FINAL
            if (end == '?' && plain in ASKING) gain += FINAL
        }
        val margin = when {
            plain.endsWith('o') && mine(text, i, nodes[i][k]) > 0 -> mine(text, i, nodes[i][k])
            // La palabra siguiente lo dirá mucho mejor, y mientras tanto no se marea a nadie. Detrás de una coma,
            // que el modelo no ve, se la espera siempre: «aquí no está», pero «aquí no, esta noche».
            open -> when {
                i == 0 -> if (text.before.first.startsWith("<")) FIRST else return -1
                // «Y que…» sigue lo de antes tantas veces como pregunta.
                plain == "que" && text.words[i - 1].equals("y", true) -> FIRST
                else -> ALONE
            }
            // Al hablar se empieza mucho por «que no…» y «que te lo…»; en lo escrito, casi nunca.
            plain == "que" && (next == "no" || next == "te" && text.words.getOrNull(i + 2)?.lowercase() in setOf("lo", "la")) -> SPOKEN
            !last && plain in OWNERS && !follows(i, 0) && !follows(i, k) -> UNSEEN
            !last && i == 0 && text.before.first == Before.START && plain in LEADING ->
                // Con un nombre que no se conoce detrás, o con una errata, es como no saber qué viene.
                if (nodes[1][0] > 0) LEADING.getValue(plain) else FIRST
            else -> FIRM[plain] ?: BOTH_SIDES
        }
        return if (gain > margin + caution) nodes[i][k] else -1
    }

    /**
     * "Te confirmo" y "te confirmó", o "lo publico" y "lo público", dicen cosas distintas y las dos están bien;
     * y uno habla de sí mismo mucho más que los textos de los que ha salido el modelo. "Marta confirmo", en
     * cambio, solo puede ser "confirmó". Devuelve la holgura que hace falta para dejar de ser yo, o 0.
     */
    private fun mine(text: Written, i: Int, accented: Int): Double {
        val previous = if (i > 0) text.words[i - 1].lowercase() else text.before.first
        val older = if (i > 1) text.words[i - 2].lowercase() else if (i == 1) text.before.first else text.before.second
        val past = dictionary.char[accented] == 'ó'
        return when {
            previous == "yo" -> NEVER
            // «Te mando una foto»: para que haya sido otro, antes suele decirse quién.
            previous in TO_YOU -> if (older?.startsWith("<") != false) 3.0 else 2.2
            // «Mañana llego a las dos» es un plan; «esa mañana llegó a las dos», no.
            past && (previous.startsWith("<") || previous == "mañana" && older !in MORNING) -> 2.2
            previous in CLITICS -> if (past) 1.3 else 2.2
            past && previous in EITHER_PERSON -> 1.0
            else -> 0.0
        }
    }

    /** ¿Conoce el modelo la palabra que sigue a la [i] detrás de su forma [k]? */
    private fun follows(i: Int, k: Int) = context?.probability(ids[i][k], ids[i + 1][0]) != null

    companion object {
        /** Más atrás de dos palabras ya casi nada cambia. */
        const val WINDOW = 3
        private const val FORMS = 6
        private const val UNKNOWN = -7.0
        /** Con menos que esto no merece la pena mirar qué le sigue. */
        private const val DOUBT = 0.02

        /** Logaritmo del reparto entre [Before.START], [Before.QUESTION] y [Before.SHOUT] de lo que empieza sin signo. */
        private val UNMARKED = doubleArrayOf(log10(0.7), log10(0.25), log10(0.05))
        private val ASKED = doubleArrayOf(-10.0, 0.0, -10.0)
        private val SHOUTED = doubleArrayOf(log10(0.5), -10.0, log10(0.5))
        /** De que en mitad de una frase empiece una pregunta sin su signo. */
        private val UNOPENED = log10(0.005)

        // Cuántas veces más probable (en potencias de diez) tiene que ser la tilde, medido con frases que no
        // son las de las pruebas: al empezar la frase, sin saber aún qué viene detrás y sabiéndolo.
        private const val FIRST = 1.2
        private const val ALONE = 0.7
        private const val BOTH_SIDES = 0.2
        private const val NEVER = 9.0
        /** Detrás de estas, un verbo acabado en -o soy casi siempre yo, y detrás de las demás puede ser yo ahora o alguien antes. */
        private val TO_YOU = setOf("te", "os")
        private val CLITICS = setOf("me", "le", "lo", "la", "nos", "les", "los", "las", "no")
        private val EITHER_PERSON = ("ya y o que si como cuando donde porque pero también siempre nunca hoy así aquí " +
            "luego pues vale ok bueno entonces después ahora mientras todavía aún casi apenas solo aunque igual " +
            "normalmente final rato hora minutos nada mucho lunes martes miércoles jueves viernes sábado domingo tarde noche").split(' ').toSet()
        private val MORNING = setOf("la", "esta", "esa", "una", "cada")
        /** En estas equivocarse se nota más, o el modelo se fía demasiado. */
        private val FIRM = mapOf("esta" to 0.5, "estas" to 0.45, "mi" to 0.8, "tu" to 0.35, "si" to 0.6, "se" to 0.5)
        /**
         * Sin signos, «como no contestas me preocupo» y «cómo no contestas» empiezan igual, y lo mismo «donde vivo»
         * o «cuando vuelves»: abriendo la frase hace falta más que en medio para tomarlas por preguntas.
         */
        private val LEADING = mapOf("como" to 0.9, "donde" to 0.7, "cuando" to 0.7)
        /** Delante de un nombre que el modelo no conoce («tu Marga») son posesivos. */
        private val OWNERS = setOf("mi", "tu")
        private const val UNSEEN = 1.3

        private const val SPOKEN = 1.0
        /** Las que no dicen nada de la palabra de delante hasta que llega la siguiente. */
        private val EMPTY = "me te se le les nos os no es hay ha he voy estoy".split(' ').toSet()

        /** Palabras que sin tilde casi nunca acaban una frase, y las que con tilde pueden ser toda la pregunta. */
        private val ENDING = setOf("el", "mi", "tu", "si", "se", "te")
        private val ASKING = setOf("que", "como", "cuando")
        private const val FINAL = 1.2

        /** Tildes que ya no se ponen, en español y en portugués: quien las quiere, las escribe. */
        private val OLD = ("sólo éste ésta éstos éstas ése ésa ésos ésas aquél aquélla aquéllos aquéllas éso ésto guión " +
            "pára pêlo pêlos pêra pólo pólos idéia idéias")
            .split(' ')
    }
}
