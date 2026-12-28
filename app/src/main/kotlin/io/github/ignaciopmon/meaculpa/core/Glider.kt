package io.github.ignaciopmon.meaculpa.core

/** Por dónde ha pasado un dedo sin levantarse: posición en unidades de tecla y milisegundos desde que bajó. */
class Trail(capacity: Int = 256) {
    var x = FloatArray(capacity)
        private set
    var y = FloatArray(capacity)
        private set
    var at = IntArray(capacity)
        private set
    var size = 0
        private set
    /** Lo recorrido, en unidades de tecla. */
    var length = 0f
        private set

    fun add(x: Float, y: Float, at: Int) {
        if (size == this.x.size) {
            this.x = this.x.copyOf(2 * size); this.y = this.y.copyOf(2 * size); this.at = this.at.copyOf(2 * size)
        }
        if (size > 0) length += kotlin.math.hypot(x - this.x[size - 1], y - this.y[size - 1])
        this.x[size] = x; this.y[size] = y; this.at[size] = at
        size++
    }

    fun clear() { size = 0; length = 0f }
}

/**
 * Lee palabras enteras en el recorrido de un dedo que no se levanta.
 *
 * Como [Decoder], no guarda nada entre palabras y se vuelve a crear cuando cambia lo aprendido; el
 * contexto le llega por las [Source], cuyas frecuencias ya miran lo que hay escrito antes.
 *
 * Es un modelo oculto de Markov sobre los árboles de los diccionarios: el trazo se anda a pasos iguales
 * y cada hipótesis es un nodo al que el dedo va de camino o en el que está. En cada paso [GlideCosts]
 * dice lo que cuesta cada cosa y solo siguen las mejores; las que llegan al final se repasan con calma.
 */
class Glider(
    private val layout: KeyLayout,
    private val sources: List<Source>,
    /** Por dónde pasa *esta* persona al ir a cada letra. */
    private val strokes: TouchModel? = null,
    /** Lo que no se propone si no es lo único que encaja. */
    private val unwanted: Set<String> = emptySet(),
) {
    /** Las hipótesis vivas después de un paso. */
    private class Front {
        var size = 0
        val node = IntArray(ROOM + 1)
        val source = ByteArray(ROOM + 1)
        val key = ByteArray(ROOM + 1)
        /** Lo rara que es la palabra más corriente a la que se puede llegar. */
        val rank = FloatArray(ROOM + 1)
        /** Coste si el dedo va de camino a la letra del nodo, y desde dónde (una [Marks]). */
        val going = FloatArray(ROOM + 1)
        val from = IntArray(ROOM + 1)
        /** Coste si está en ella, y su marca. */
        val here = FloatArray(ROOM + 1)
        val mark = IntArray(ROOM + 1)
        var least = 0f
        val exit = GlideCosts.Exit()

        fun clear() { size = 0; least = 0f }
        fun cost(t: Int) = minOf(going[t], here[t]) + rank[t]

        fun move(t: Int, to: Int) {
            node[to] = node[t]; source[to] = source[t]; key[to] = key[t]; rank[to] = rank[t]
            going[to] = going[t]; from[to] = from[t]; here[to] = here[t]; mark[to] = mark[t]
        }

        fun set(o: Front) {
            size = o.size; least = o.least
            o.node.copyInto(node, 0, 0, size); o.source.copyInto(source, 0, 0, size)
            o.key.copyInto(key, 0, 0, size); o.rank.copyInto(rank, 0, 0, size)
            o.going.copyInto(going, 0, 0, size); o.from.copyInto(from, 0, 0, size)
            o.here.copyInto(here, 0, 0, size); o.mark.copyInto(mark, 0, 0, size)
            exit.set(o.exit)
        }
    }

    /** Las letras por las que ha pasado cada hipótesis: tecla, paso del trazo y la marca de la anterior. */
    private class Marks {
        var size = 0
        var key = ByteArray(1 shl 14)
        var step = ShortArray(1 shl 14)
        var previous = IntArray(1 shl 14)

        fun add(k: Int, i: Int, before: Int): Int {
            if (size == key.size) { key = key.copyOf(2 * size); step = step.copyOf(2 * size); previous = previous.copyOf(2 * size) }
            key[size] = k.toByte(); step[size] = i.toShort(); previous[size] = before
            return size++
        }

        /** De qué otra tecla se vino a la de la marca [m], o −1 si es la primera. */
        fun before(m: Int): Int {
            var p = previous[m]
            while (p >= 0 && key[p] == key[m]) p = previous[p]
            return if (p < 0) -1 else key[p].toInt()
        }
    }

    /** Las mejores palabras, sin ordenar. */
    private class Found {
        var size = 0
        val node = IntArray(KEEP)
        val source = ByteArray(KEEP)
        val cost = FloatArray(KEEP)
        val mark = IntArray(KEEP)
        private var worst = 0
        /** A partir de aquí ya no interesa ninguna. */
        val limit get() = if (size == KEEP) cost[worst] else NEVER

        fun clear() { size = 0; worst = 0 }

        /** La casilla en la que se queda, o −1 si no interesa. */
        fun offer(n: Int, s: Int, c: Float): Int {
            if (c >= limit) return -1
            var i = 0
            while (i < size && (node[i] != n || source[i].toInt() != s)) i++
            if (i == size) { if (size < KEEP) size++ else i = worst } else if (c >= cost[i]) return -1
            node[i] = n; source[i] = s.toByte(); cost[i] = c; mark[i] = -1
            worst = 0
            for (k in 1 until size) if (cost[k] > cost[worst]) worst = k
            return i
        }

        fun best(): Int {
            var best = -1
            for (i in 0 until size) if (cost[i] < NEVER && (best < 0 || cost[i] < cost[best])) best = i
            return best
        }
    }

    /** La memoria de trabajo es la misma para todos los lectores: así crear uno no cuesta nada. */
    private class Desk {
        var owner: Glider? = null
        val path = GlidePath()
        val costs = GlideCosts()
        var now = Front()
        var next = Front()
        val marks = Marks()
        val found = Found()
        /** Dónde está cada nodo en [next]. */
        val slot = IntArray(SLOTS)
        val slotAt = IntArray(SLOTS)
        var turn = 0
        val shares = IntArray(SHARES)
        val letters = IntArray(GlidePath.MAX)
        val steps = IntArray(GlidePath.MAX)

        /** En vivo: las hipótesis tras los [done] primeros pasos de [trail], que ya no van a cambiar. */
        val settled = Front()
        var settledMarks = 0
        var done = 0
        var trail: Trail? = null
        var points = 0
        var lastX = 0f
        var lastY = 0f
        var step = 0f

        /** Si [t] es el trazo de la última vez con más puntos detrás. */
        fun follows(t: Trail) = trail === t && t.size >= points && t.x[points - 1] == lastX && t.y[points - 1] == lastY && path.step == step

        fun remember(t: Trail) {
            trail = t; points = t.size; lastX = t.x[points - 1]; lastY = t.y[points - 1]; step = path.step
        }

        /** Deshace el camino que lleva a la marca [m] en [letters] y [steps]; devuelve cuántas letras tiene. */
        fun retrace(m: Int): Int {
            var n = 0
            var p = m
            while (p >= 0) { n++; p = marks.previous[p] }
            p = m
            for (j in n - 1 downTo 0) { letters[j] = marks.key[p].toInt(); steps[j] = marks.step[p].toInt(); p = marks.previous[p] }
            return n
        }
    }

    private val trees = Array(sources.size) { sources[it].dictionary }
    private val freq = Array(sources.size) { sources[it].freq }
    private val best = Array(sources.size) { sources[it].best }
    private val penalty = IntArray(sources.size) { sources[it].penalty }
    private val rarity = GlideCosts.rarity / 100
    private val keyX = FloatArray(GlideCosts.KEYS) { GlideCosts.NOWHERE }
    private val keyY = FloatArray(GlideCosts.KEYS) { GlideCosts.NOWHERE }

    init {
        // Sin la postura del momento: aquí la tuerce el último trazo y estorba más que ayuda.
        val fits = strokes?.fit(layout, now = false)
        for (k in 0 until GlideCosts.KEYS) {
            val key = layout.keyFor(GlideCosts.letterOf(k)) ?: continue
            val fit = fits?.get(layout.keys.indexOf(key)) ?: KeyFit.FACTORY
            keyX[k] = key.cx + fit.dx
            keyY[k] = key.cy + fit.dy
        }
    }

    /**
     * Las palabras que mejor explican [trail], la mejor primero y escritas como en el diccionario; ninguna
     * si no se parece a nada. Con [live] el dedo sigue abajo: la palabra puede estar a medias.
     */
    fun read(trail: Trail, max: Int = 4, live: Boolean = false): List<String> {
        val d = DESK.get()!!
        search(d, trail, live)
        if (live) guess(d) else review(d)
        return words(d.found, max)
    }

    private fun search(d: Desk, trail: Trail, live: Boolean) {
        val path = d.path
        path.load(trail, live)
        d.found.clear()
        if (path.size == 0) {
            d.now.clear()
            return
        }
        if (d.owner !== this) {
            d.owner = this
            d.trail = null
            d.costs.aim(keyX, keyY, layout)
        }
        d.costs.start(path)
        var i = 0
        if (live) {
            if (!d.follows(trail)) { d.done = 0; d.settled.clear(); d.settledMarks = 0 }
            d.now.set(d.settled)
            d.marks.size = d.settledMarks
            i = d.done
            val sure = path.size - 1 - GlidePath.AHEAD
            if (i < sure) {
                while (i < sure) step(d, i++, false)
                d.settled.set(d.now); d.settledMarks = d.marks.size
                d.done = i
            }
            d.remember(trail)
        } else {
            d.now.clear()
            d.marks.size = 0
            d.trail = null
        }
        while (i < path.size) step(d, i++, true)
    }

    /** Explica un paso más: cada hipótesis sigue de camino, llega a su letra o sale hacia las siguientes. */
    private fun step(d: Desk, i: Int, ending: Boolean) {
        val costs = d.costs
        val now = d.now
        val next = d.next
        costs.look(i)
        next.clear()
        d.turn++
        val rest = d.path.size - 1 - i
        val end = if (ending && rest <= GlideCosts.EDGE) rest else -1
        val limit = now.least + WIDTH
        for (t in 0 until now.size) {
            val s = now.source[t].toInt()
            val node = now.node[t]
            val rank = now.rank[t]
            val going = now.going[t]
            if (going < HOPE) {
                val key = now.key[t].toInt()
                val from = now.from[t]
                val j = slot(d, s, node, key, rank)
                go(next, j, going + costs.way(i, d.marks.key[from].toInt(), key), from)
                stop(d, j, going + costs.letter[key], key, i, from)
                if (end >= 0) finish(d, s, node, going + costs.last[key] + costs.after(key, end), key, i, from)
            }
            if (now.here[t] + rank < limit) leave(d, i, s, node, now.here[t], now.mark[t], d.marks.before(now.mark[t]), end, false)
        }
        if (i <= GlideCosts.EDGE) for (s in trees.indices) begin(d, s, 0, i, end)
        prune(d)
        costs.leave(next.exit)
        d.now = next
        d.next = now
    }

    /** Sale de la letra de [parent], donde estaba en el paso anterior, hacia cada una de las que pueden seguirla. */
    private fun leave(d: Desk, i: Int, s: Int, parent: Int, cost: Float, mark: Int, before: Int, end: Int, skipped: Boolean) {
        val tree = trees[s]
        val costs = d.costs
        val key = d.marks.key[mark].toInt()
        var c = tree.child[parent]
        while (c != 0) {
            val rank = rank(s, best[s][c].toInt())
            val k = GlideCosts.keyOf(tree.char[c])
            if (cost + rank < d.now.least + WIDTH && k != GlideCosts.NONE) {
                if (k == GlideCosts.SILENT) leave(d, i, s, c, cost, mark, before, end, skipped)
                else if (keyX[k] != GlideCosts.NOWHERE) {
                    // Una letra doble no se nota, o casi: también se puede salir ya de la segunda. Y alguna se olvida.
                    if (k == key) leave(d, i, s, c, cost + d.now.exit.double, mark, before, end, skipped)
                    else if (!skipped && cost + SKIPPED + rank < d.now.least + WIDTH) leave(d, i, s, c, cost + SKIPPED, mark, before, end, true)
                    val out = if (before < 0 || k == key) cost else cost + costs.turn(before, key, k, d.now.exit)
                    val j = slot(d, s, c, k, rank)
                    go(d.next, j, out + costs.way(i, key, k), mark)
                    stop(d, j, out + costs.letter[k], k, i, mark)
                    if (end >= 0) finish(d, s, c, out + costs.last[k] + costs.after(k, end), k, i, mark)
                }
            }
            c = tree.sibling[c]
        }
    }

    /** Las palabras que empiezan en este paso. */
    private fun begin(d: Desk, s: Int, parent: Int, i: Int, end: Int) {
        val tree = trees[s]
        val costs = d.costs
        var c = tree.child[parent]
        while (c != 0) {
            val k = GlideCosts.keyOf(tree.char[c])
            if (k == GlideCosts.SILENT) begin(d, s, c, i, end)
            else if (k >= 0 && costs.first[k] < HOPE) {
                val cost = costs.before(k, i) + costs.first[k]
                stop(d, slot(d, s, c, k, rank(s, best[s][c].toInt())), cost, k, i, -1)
                if (end >= 0) finish(d, s, c, cost + costs.last[k] + costs.after(k, end) + GlideCosts.alone, k, i, -1)
            }
            c = tree.sibling[c]
        }
    }

    private fun go(next: Front, j: Int, cost: Float, from: Int) {
        if (cost < next.going[j]) { next.going[j] = cost; next.from[j] = from }
    }

    private fun stop(d: Desk, j: Int, cost: Float, key: Int, i: Int, from: Int) {
        if (cost < d.next.here[j] && cost < HOPE) { d.next.here[j] = cost; d.next.mark[j] = d.marks.add(key, i, from) }
    }

    /** El trazo puede acabar en [node], o en la siguiente si es la misma letra: «leer», «all». */
    private fun finish(d: Desk, s: Int, node: Int, cost: Float, key: Int, i: Int, from: Int) {
        if (cost >= HOPE) return
        val f = freq[s][node].toInt()
        if (f >= 0) {
            val j = d.found.offer(node, s, cost + rank(s, f))
            if (j >= 0) d.found.mark[j] = d.marks.add(key, i, from)
        }
        finishDouble(d, s, node, cost + d.costs.doubleEnd, key, i, from)
    }

    private fun finishDouble(d: Desk, s: Int, parent: Int, cost: Float, key: Int, i: Int, from: Int) {
        val tree = trees[s]
        var c = tree.child[parent]
        while (c != 0) {
            val k = GlideCosts.keyOf(tree.char[c])
            if (k == key) finish(d, s, c, cost, key, i, from) else if (k == GlideCosts.SILENT) finishDouble(d, s, c, cost, key, i, from)
            c = tree.sibling[c]
        }
    }

    private fun rank(s: Int, f: Int) = rarity * (800 - f + penalty[s])

    private fun slot(d: Desk, s: Int, node: Int, key: Int, rank: Float): Int {
        val next = d.next
        var h = (node * 4 + s) * -0x61c88647 ushr SLOT_SHIFT
        while (d.slotAt[h] == d.turn) {
            val j = d.slot[h]
            if (next.node[j] == node && next.source[j].toInt() == s) return j
            h = h + 1 and SLOTS - 1
        }
        // Si no caben más, a la última casilla, que nadie mira.
        val j = if (next.size < ROOM) next.size++ else ROOM
        if (j < ROOM) { d.slotAt[h] = d.turn; d.slot[h] = j }
        next.node[j] = node; next.source[j] = s.toByte(); next.key[j] = key.toByte(); next.rank[j] = rank
        next.going[j] = NEVER; next.here[j] = NEVER
        return j
    }

    /** Se queda con las mejores hipótesis, contando con la palabra más corriente a la que pueden llegar. */
    private fun prune(d: Desk) {
        val next = d.next
        val shares = d.shares
        var least = NEVER
        for (t in 0 until next.size) least = minOf(least, next.cost(t))
        shares.fill(0)
        for (t in 0 until next.size) {
            val over = next.cost(t) - least
            if (over < WIDTH) shares[(over / WIDTH * SHARES).toInt()]++
        }
        var limit = least + WIDTH
        var total = 0
        for (b in 0 until SHARES) {
            total += shares[b]
            if (total > BEAM) { limit = least + WIDTH * b / SHARES; break }
        }
        var n = 0
        for (t in 0 until next.size) if (next.cost(t) <= limit) next.move(t, n++)
        next.size = n
        next.least = if (n == 0) 0f else least
    }

    /** Segunda vuelta: con la palabra entera a la vista se juzga mejor cada letra. */
    private fun review(d: Desk) {
        val found = d.found
        for (i in 0 until found.size) {
            val language = rank(found.source[i].toInt(), freq[found.source[i].toInt()][found.node[i]].toInt())
            val n = d.retrace(found.mark[i])
            found.cost[i] = d.costs.review(found.cost[i] - language, language, d.letters, d.steps, n)
        }
    }

    /** Apunta por dónde ha pasado el dedo en cada letra de la única palabra que se conoce. */
    private fun learn(trail: Trail, strokes: TouchModel) {
        val d = DESK.get()!!
        search(d, trail, false)
        val found = d.found.best()
        if (found < 0) return
        val path = d.path
        val n = d.retrace(d.found.mark[found])
        var stray = 0f
        for (j in 0 until n) stray += span(path.x[d.steps[j]] - keyX[d.letters[j]], path.y[d.steps[j]] - keyY[d.letters[j]])
        // Lejos de sus letras, seguramente el trazo era de otra palabra.
        if (stray > STRAY * n) return
        for (j in 0 until n) {
            val x = path.x[d.steps[j]]
            val y = path.y[d.steps[j]]
            if (span(x - keyX[d.letters[j]], y - keyY[d.letters[j]]) < ASTRAY) strokes.learn(layout.keyFor(GlideCosts.letterOf(d.letters[j]))!!, x, y, PASSING)
        }
    }

    /** Con el dedo abajo, lo que lleva puede ser el principio de una palabra más larga. */
    private fun guess(d: Desk) {
        val now = d.now
        for (t in 0 until now.size) {
            val s = now.source[t].toInt()
            var cost = now.cost(t)
            if (cost >= d.found.limit) continue
            // La más corriente de las que empiezan así.
            var node = now.node[t]
            val f = best[s][node]
            while (node != 0 && freq[s][node] != f) {
                node = trees[s].child[node]
                while (node != 0 && best[s][node] != f) node = trees[s].sibling[node]
                cost += PER_LETTER
            }
            if (node != 0) d.found.offer(node, s, cost)
        }
    }

    private fun words(found: Found, max: Int): List<String> {
        val out = ArrayList<String>(max)
        var rude: String? = null
        val least = found.best().let { if (it < 0) 0f else found.cost[it] }
        while (out.size < max) {
            val i = found.best()
            if (i < 0 || found.cost[i] > least + WIDTH) break
            found.cost[i] = NEVER
            val tree = trees[found.source[i].toInt()]
            val lower = tree.wordAt(found.node[i])
            val word = sources[found.source[i].toInt()].style(lower, found.node[i])
            if (lower in unwanted) rude = rude ?: word
            else if (out.none { it.equals(lower, true) }) out += word
        }
        if (out.isEmpty() && rude != null) out += rude
        return out
    }

    companion object {
        private val DESK = ThreadLocal.withInitial { Desk() }
        private const val NEVER = GlideCosts.NEVER
        /** Por debajo, algo posible. */
        private const val HOPE = NEVER / 2
        /** Hipótesis que siguen en cada paso, como mucho, y cuánto peores que la mejor pueden ser. */
        private const val BEAM = 300
        private const val WIDTH = 14f
        /** Olvidarse de una letra. */
        private const val SKIPPED = 8f
        private const val ROOM = 4096
        private const val SLOTS = 2 * ROOM
        private const val SLOT_SHIFT = 19
        private const val SHARES = 64
        private const val KEEP = 12

        /** [trail] resultó ser [word]: enseña a [strokes] por dónde pasa el dedo en cada letra. */
        fun teach(trail: Trail, word: String, layout: KeyLayout, strokes: TouchModel) {
            val only = Dictionary.of(mapOf(word to 500))
            Glider(layout, listOf(Source(only)), strokes).learn(trail, strokes)
        }

        /** Mientras se traza, lo que cuesta cada letra que aún falta. */
        private const val PER_LETTER = 0.5f
        /** Lo que se aparta el dedo de las teclas, de media, en un trazo que sí es de esa palabra; y en una letra. */
        private const val STRAY = 0.7f
        private const val ASTRAY = 1f
        /** Al pasar deslizando se apunta peor que al pulsar: cada letra enseña menos que un toque. */
        private const val PASSING = 0.4f
    }
}
