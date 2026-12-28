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
 * nueva: si cayó a una distancia razonable, la culpa es del teclado y ese toque enseña
 * dónde pones el dedo para la letra buena. Al autocorregir pasa lo mismo.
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
    }

    private val slots = ArrayList<Slot>()
    private val ghosts = HashMap<Int, MutableList<Slot>>()

    /** Posición en el campo de texto de [slots]`[0]`. */
    private var base = 0
    private var cursor = 0

    val absoluteCursor get() = base + cursor

    fun reset(position: Int) {
        slots.clear()
        ghosts.clear()
        base = maxOf(0, position)
        cursor = 0
    }

    /** El cursor ha saltado: se conserva lo recordado si sigue dentro del texto conocido. */
    fun moveTo(position: Int) {
        ghosts.clear()
        if (position in base..base + slots.size) cursor = position - base else reset(position)
    }

    fun typed(char: Char, tap: Tap?) {
        val slot = Slot(char, tap)
        ghosts.remove(cursor)?.let { previous ->
            val meant = layout().keyFor(char)
            when {
                previous.all { same(it.char, char) } -> Unit
                meant != null && previous.any { it.tap != null && plausible(it.tap!!, meant) } -> slot.ghosts = previous
                // No encaja: se está escribiendo otra cosa, no corrigiendo un toque.
                else -> ghosts.clear()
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
        }
    }

    fun erased(count: Int) {
        repeat(count) {
            if (cursor == 0) {
                // Se borra texto anterior a lo que conocemos.
                if (base > 0) base--
                return@repeat
            }
            cursor--
            val slot = slots.removeAt(cursor)
            val list = ghosts.getOrPut(cursor) { ArrayList(2) }
            slot.ghosts?.let(list::addAll)
            slot.ghosts = null
            list += slot
        }
    }

    /** Las [length] letras anteriores al cursor pasan a ser [text] (autocorrección o sugerencia). */
    fun replaced(length: Int, text: String) {
        val n = minOf(length, cursor)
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

    fun tapsBefore(count: Int): List<Tap?> = List(count) { slots.getOrNull(cursor - count + it)?.tap }

    /**
     * Da por bueno el texto salvo las últimas [keep] letras y aprende de él.
     * Devuelve las erratas de las que el teclado se hace responsable.
     */
    fun settle(keep: Int = 0): List<Blame> {
        val blames = ArrayList<Blame>()
        val limit = if (keep > 0) cursor - keep else slots.size
        for (i in 0 until limit.coerceIn(0, slots.size)) {
            val slot = slots[i]
            val key = layout().keyFor(slot.char) ?: continue
            slot.ghosts?.let { list ->
                for (ghost in list) {
                    val tap = ghost.tap ?: continue
                    if (same(ghost.char, slot.char) || !plausible(tap, key)) continue
                    ghost.learnedAs?.let { model.unlearn(it, tap.x, tap.y, 1f) }
                    model.learn(key, tap.x, tap.y, BLAME_WEIGHT)
                    stats.blamed(ghost.char, slot.char)
                    blames += Blame(ghost.char, slot.char, tap)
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
        return blames
    }

    private var factoryCache: Geometry? = null
    private fun factory(): Geometry {
        val current = layout()
        return factoryCache?.takeIf { it.layout === current } ?: Geometry(current).also { factoryCache = it }
    }

    companion object {
        private const val MAX_SLOTS = 400
        const val BLAME_WEIGHT = 2f

        /** Más allá de esto no fue el dedo: fue otra letra (v por b, por ejemplo). */
        private const val MAX_MISS = 0.85f

        private fun same(a: Char, b: Char) = Letters.base(a) == Letters.base(b)

        fun plausible(tap: Tap, meant: Key): Boolean =
            meant.learnsY && tap.keyId != meant.id && hypot(meant.offsetX(tap.x), tap.y - meant.cy) <= MAX_MISS

        /** Para cada letra de [text], de qué letra tecleada viene, o null si es nueva. */
        private fun alignment(typed: List<Char>, text: String): Array<Int?> {
            val out = arrayOfNulls<Int>(text.length)
            if (typed.size == text.length) return Array(text.length) { it }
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

    fun clear() {
        taps = 0; blames = 0; rescued = 0
        confusions.clear()
    }
}
