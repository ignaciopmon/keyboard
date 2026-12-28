package io.github.ignaciopmon.meaculpa.core

import kotlin.math.hypot

/** Un toque sobre el teclado de letras, en unidades de tecla. */
class Tap(val x: Float, val y: Float, val keyId: String)

/** El teclado leyó [typed] cuando querías [meant]. */
class Blame(val typed: Char, val meant: Char, val tap: Tap)

/**
 * Recuerda los últimos toques el tiempo justo para saber qué se quería pulsar.
 *
 * Es una copia del texto reciente en la que cada letra conserva su toque. Cuando se borra
 * una letra y se escribe otra en su lugar, el toque borrado queda como "fantasma" de la
 * nueva: si cuadra con tu manera de buscar esa letra, la culpa es del teclado y ese toque
 * enseña dónde pones el dedo para la letra buena. Al autocorregir pasa lo mismo.
 *
 * Nada de esto se guarda: solo salen de aquí las sumas anónimas de [TouchModel].
 */
class TypingMemory(
    private val layout: () -> KeyLayout,
    private val model: TouchModel,
    private val stats: LearningStats,
) {
    private class Slot(val char: Char, var tap: Tap?) {
        var learnedAs: Key? = null
        var ghosts: MutableList<Slot>? = null
        /** Culpas ya asumidas por esta letra, por si resulta que no era la buena. */
        var debts: List<Debt>? = null
    }

    /** El toque [tap], leído como [typed], se aprendió como [meant]. */
    private class Debt(val typed: Char, val meant: Key, val tap: Tap, val unlearned: Key?)

    private val slots = ArrayList<Slot>()
    private val ghosts = HashMap<Int, MutableList<Slot>>()

    /** Posición en el campo de texto de [slots]`[0]`. */
    private var base = 0
    private var cursor = 0
    /** Desde dónde se está reescribiendo tras el último borrado. */
    private var rewriteStart = 0

    val absoluteCursor get() = base + cursor

    fun reset(position: Int) {
        slots.clear()
        ghosts.clear()
        base = maxOf(0, position)
        cursor = 0
        rewriteStart = 0
    }

    /** El cursor ha saltado: se conserva lo recordado si sigue dentro del texto conocido. */
    fun moveTo(position: Int) {
        ghosts.clear()
        if (position in base..base + slots.size) cursor = position - base else reset(position)
        rewriteStart = cursor
    }

    fun typed(char: Char, tap: Tap?) {
        val slot = Slot(char, tap)
        ghosts.remove(cursor)?.let { previous ->
            previous.forEach { if (!same(it.char, char)) settleDebts(it, char) }
            val meant = layout().keyFor(char)
            when {
                previous.all { same(it.char, char) } -> Unit
                meant != null && previous.any { it.tap?.let { tap -> misread(tap, meant) } == true } -> slot.ghosts = previous
                // No encaja: se está escribiendo otra cosa, no corrigiendo toques. Tampoco lo eran
                // los de las letras anteriores de esta misma reescritura.
                else -> {
                    ghosts.clear()
                    for (i in rewriteStart until cursor) slots[i].ghosts = null
                }
            }
        }
        slots.add(cursor, slot)
        cursor++
        if (slots.size > MAX_SLOTS && cursor > MAX_SLOTS / 2) {
            val drop = MAX_SLOTS / 4
            slots.subList(0, drop).clear()
            ghosts.clear()
            base += drop
            cursor -= drop
            rewriteStart = maxOf(0, rewriteStart - drop)
        }
    }

    /** Borra hacia atrás. Con [forget], el cambio es automático y no dice nada de los toques. */
    fun erased(count: Int, forget: Boolean = false) {
        repeat(count) {
            if (cursor == 0) {
                // Se borra texto anterior a lo que conocemos.
                if (base > 0) base--
                return@repeat
            }
            cursor--
            rewriteStart = cursor
            val slot = slots.removeAt(cursor)
            if (forget) {
                ghosts.remove(cursor)
                return@repeat
            }
            val list = ghosts.getOrPut(cursor) { ArrayList(2) }
            slot.ghosts?.let(list::addAll)
            slot.ghosts = null
            list += slot
        }
    }

    /** Las [length] letras anteriores al cursor pasan a ser [text] (autocorrección o sugerencia). */
    fun replaced(length: Int, text: String) {
        val n = minOf(length, cursor)
        // Las que no se recordaban están antes de [base]: ahora sí se saben.
        base = maxOf(0, base - (length - n))
        val old = ArrayList(slots.subList(cursor - n, cursor))
        slots.subList(cursor - n, cursor).clear()
        cursor -= n
        val aligned = alignment(old.map { it.char }, text)
        text.forEachIndexed { i, c ->
            val source = aligned[i]?.let(old::get)
            val slot = when {
                source == null -> Slot(c, null)
                same(source.char, c) -> Slot(c, source.tap).also {
                    it.learnedAs = source.learnedAs
                    it.ghosts = source.ghosts
                    it.debts = source.debts
                }
                else -> Slot(c, null).also { it.ghosts = (source.ghosts.orEmpty() + source).toMutableList() }
            }
            slots.add(cursor++, slot)
        }
    }

    /** ¿Son estas letras las que hay justo antes del cursor? */
    fun endsWith(text: String): Boolean {
        if (cursor < text.length) return false
        return text.indices.all { slots[cursor - text.length + it].char == text[it] }
    }

    /** El toque que hay [back] letras antes del cursor. */
    fun tapAt(back: Int): Tap? = slots.getOrNull(cursor - back)?.tap

    fun tapsBefore(count: Int): List<Tap?> = List(count) { slots.getOrNull(cursor - count + it)?.tap }

    /**
     * Da por bueno el texto salvo las últimas [keep] letras y aprende de él.
     * Devuelve las erratas de las que el teclado se hace responsable.
     */
    fun settle(keep: Int = 0): List<Blame> {
        val blames = ArrayList<Blame>()
        val limit = if (keep > 0) cursor - keep else slots.size
        fitted = null
        for (i in 0 until limit.coerceIn(0, slots.size)) {
            val slot = slots[i]
            val key = layout().keyFor(slot.char) ?: continue
            slot.ghosts?.let { list ->
                for (ghost in list) {
                    val tap = ghost.tap ?: continue
                    if (same(ghost.char, slot.char) || !misread(tap, key)) continue
                    ghost.learnedAs?.let { model.unlearn(it, tap.x, tap.y, 1f) }
                    model.learn(key, tap.x, tap.y, BLAME_WEIGHT)
                    stats.blamed(ghost.char, slot.char)
                    blames += Blame(ghost.char, slot.char, tap)
                    slot.debts = slot.debts.orEmpty() + Debt(ghost.char, key, tap, ghost.learnedAs)
                }
                slot.ghosts = null
            }
            val tap = slot.tap ?: continue
            if (slot.learnedAs == null && tap.keyId == key.id) {
                model.learn(key, tap.x, tap.y, 1f)
                slot.learnedAs = key
                stats.learned(rescued = factory().hitTest(tap.x, tap.y).id != key.id)
            }
        }
        fitted = null
        return blames
    }

    /**
     * La letra por la que se pidió perdón se cambia por [now]: la culpa no era esa. Pasa cuando
     * la autocorrección se equivoca de palabra y se descubre más tarde.
     */
    private fun settleDebts(slot: Slot, now: Char) {
        for (debt in slot.debts ?: return) {
            model.unlearn(debt.meant, debt.tap.x, debt.tap.y, BLAME_WEIGHT)
            if (debt.unlearned != null && same(debt.typed, now)) model.learn(debt.unlearned, debt.tap.x, debt.tap.y, 1f)
            stats.forgiven(debt.typed, slot.char)
        }
        slot.debts = null
        fitted = null
    }

    /** Cómo están ahora las teclas según lo aprendido; se calcula solo si hay una errata que juzgar. */
    private var fitted: Geometry? = null

    /**
     * ¿Fue [tap] un intento de pulsar [meant] que el teclado leyó mal? Tiene que haber caído cerca
     * y, sobre todo, no ser un toque típico *tuyo* de la tecla que se leyó: quien cambia de idea
     * borra una letra bien pulsada.
     */
    private fun misread(tap: Tap, meant: Key): Boolean {
        if (!meant.learnsY || tap.keyId == meant.id) return false
        val keys = layout().keys
        val read = keys.indexOfFirst { it.id == tap.keyId }
        val wanted = keys.indexOf(meant)
        if (read < 0 || wanted < 0) return false
        val reach = if (setOf(tap.keyId, meant.id) in SPELLING) SPELLING_MISS else MAX_MISS
        if (hypot(meant.offsetX(tap.x), tap.y - meant.cy) > reach) return false
        val g = fitted ?: Geometry(layout(), model.fit(layout())).also { fitted = it }
        return g.cost(wanted, tap.x, tap.y) - g.cost(read, tap.x, tap.y) <= MAX_DOUBT
    }

    private var factoryCache: Geometry? = null
    private fun factory(): Geometry {
        val current = layout()
        return factoryCache?.takeIf { it.layout === current } ?: Geometry(current).also { factoryCache = it }
    }

    companion object {
        private const val MAX_SLOTS = 400
        const val BLAME_WEIGHT = 2f

        /** Más lejos que esto del centro de la letra buena, no fue el dedo. */
        private const val MAX_MISS = 0.85f

        /** Cuánto más raro puede ser el toque para la letra buena que para la que se leyó. */
        private const val MAX_DOUBT = 2f

        /** Vecinas que además se confunden al escribir: solo cuentan los toques casi en la frontera. */
        private val SPELLING = setOf(setOf("b", "v"), setOf("s", "z"))
        private const val SPELLING_MISS = 0.62f

        private fun same(a: Char, b: Char) = Letters.base(a) == Letters.base(b)

        /** Para cada letra de [text], de qué letra tecleada viene, o null si es nueva. */
        private fun alignment(typed: List<Char>, text: String): Array<Int?> {
            val out = arrayOfNulls<Int>(text.length)
            if (typed.size == text.length) {
                for (k in out.indices) out[k] = k
                // "preo" → "pero": los dedos acertaron y solo cambió el orden.
                var k = 0
                while (k < text.length - 1) {
                    if (!same(typed[k], text[k]) && same(typed[k], text[k + 1]) && same(typed[k + 1], text[k])) {
                        out[k] = k + 1; out[k + 1] = k
                        k++
                    }
                    k++
                }
                return out
            }
            var i = 0
            while (i < typed.size && i < text.length && same(typed[i], text[i])) { out[i] = i; i++ }
            var a = typed.size - 1
            var b = text.length - 1
            while (a >= i && b >= i && same(typed[a], text[b])) { out[b] = a; a--; b-- }
            // Sugerencia que completa la palabra: lo tecleado es un prefijo, quizá con un fallo.
            if (text.length > typed.size && b == text.length - 1) while (i < typed.size) { out[i] = i; i++ }
            return out
        }
    }
}

/** Contadores que se enseñan en la app. */
class LearningStats {
    var taps = 0
    var blames = 0
    /** Toques acertados que habrían fallado con las teclas de fábrica. */
    var rescued = 0
    val confusions = HashMap<String, Int>()

    fun learned(rescued: Boolean) {
        taps++
        if (rescued) this.rescued++
    }

    fun blamed(typed: Char, meant: Char) {
        blames++
        val pair = "${Letters.base(typed)}${Letters.base(meant)}"
        confusions[pair] = (confusions[pair] ?: 0) + 1
    }

    /** Al final no era una errata del teclado. */
    fun forgiven(typed: Char, meant: Char) {
        blames = maxOf(0, blames - 1)
        val pair = "${Letters.base(typed)}${Letters.base(meant)}"
        val left = (confusions[pair] ?: 1) - 1
        if (left > 0) confusions[pair] = left else confusions.remove(pair)
    }

    fun clear() {
        taps = 0; blames = 0; rescued = 0
        confusions.clear()
    }
}
