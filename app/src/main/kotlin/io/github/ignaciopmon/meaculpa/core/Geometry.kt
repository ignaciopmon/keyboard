package io.github.ignaciopmon.meaculpa.core

import kotlin.math.abs

/**
 * Reparte la superficie del teclado entre las teclas.
 *
 * La frontera entre dos teclas pasa por el punto en el que un toque es igual de
 * probable para ambas. Lo que se dibuja y lo que se pulsa es exactamente lo mismo:
 * [hitTest] y los contornos salen de las mismas fronteras.
 *
 * Los topes ([MAX_SHIFT], [MAX_SLOPE]) garantizan que ninguna tecla desaparezca y
 * que la letra, que nunca se mueve de sitio, quede siempre dentro de su tecla.
 */
class Geometry(val layout: KeyLayout, val fits: Array<KeyFit>) {
    constructor(layout: KeyLayout) : this(layout, Array(layout.keys.size) { KeyFit.FACTORY })

    /** Altura a la que caen los toques de una fila según la columna, por tramos. */
    private class RowProfile(val x: FloatArray, val y: FloatArray, val s: FloatArray) {
        fun segment(at: Float): Int {
            var i = 0
            while (i < x.size - 2 && at > x[i + 1]) i++
            return i
        }

        inline fun read(at: Float, out: (Float, Float) -> Unit) {
            if (at <= x[0]) return out(y[0], s[0])
            if (at >= x[x.size - 1]) return out(y[y.size - 1], s[s.size - 1])
            val i = segment(at)
            val t = (at - x[i]) / (x[i + 1] - x[i])
            out(y[i] + (y[i + 1] - y[i]) * t, s[i] + (s[i + 1] - s[i]) * t)
        }
    }

    private val rowStart = IntArray(layout.rowCount + 1)
    private val profiles: List<RowProfile>
    private val edgeX: List<FloatArray>
    private val edgeSlope: List<FloatArray>

    init {
        layout.rows.forEachIndexed { r, row -> rowStart[r + 1] = rowStart[r] + row.size }
        profiles = layout.rows.mapIndexed { r, row ->
            val x = ArrayList<Float>(); val y = ArrayList<Float>(); val s = ArrayList<Float>()
            row.forEachIndexed { i, key ->
                // Mayúsculas, borrar o intro no aprenden: siguen la curva de sus vecinas.
                if (!key.learnsY) return@forEachIndexed
                val fit = fits[rowStart[r] + i]
                val half = (key.width - 1f) / 2f
                val points = if (half > 0f) floatArrayOf(key.cx - half, key.cx + half) else floatArrayOf(key.cx)
                for (p in points) { x += p; y += key.cy + fit.dy; s += fit.sy }
            }
            RowProfile(x.toFloatArray(), y.toFloatArray(), s.toFloatArray())
        }
        edgeX = layout.rows.map { FloatArray(it.size + 1) }
        edgeSlope = layout.rows.map { FloatArray(it.size + 1) }
        layout.rows.forEachIndexed { r, row ->
            edgeX[r][row.size] = KeyLayout.COLUMNS
            for (i in 1 until row.size) {
                val a = fits[rowStart[r] + i - 1]
                val b = fits[rowStart[r] + i]
                val edge = row[i].left
                val ax = edge - 0.5f + a.dx
                val bx = edge + 0.5f + b.dx
                val at = (ax * b.sx + bx * a.sx) / (a.sx + b.sx)
                edgeX[r][i] = at.coerceIn(edge - MAX_SHIFT, edge + MAX_SHIFT)
                // Frontera perpendicular a la línea que une los dos puntos de contacto.
                edgeSlope[r][i] = (-(b.dy - a.dy) / maxOf(0.4f, bx - ax)).coerceIn(-MAX_SLOPE, MAX_SLOPE)
            }
        }
    }

    /** Frontera superior de la fila [row] en la columna [x]; `row = rowCount` es el borde de abajo. */
    fun rowEdge(row: Int, x: Float): Float {
        if (row <= 0) return 0f
        if (row >= layout.rowCount) return layout.rowCount.toFloat()
        var ya = 0f; var sa = 1f; var yb = 0f; var sb = 1f
        profiles[row - 1].read(x) { y, s -> ya = y; sa = s }
        profiles[row].read(x) { y, s -> yb = y; sb = s }
        return ((ya * sb + yb * sa) / (sa + sb)).coerceIn(row - MAX_SHIFT, row + MAX_SHIFT)
    }

    /** Frontera izquierda de la tecla [index] de la fila [row] a la altura [y]. */
    fun keyEdge(row: Int, index: Int, y: Float): Float =
        edgeX[row][index] + edgeSlope[row][index] * (y - (row + 0.5f)).coerceIn(-0.8f, 0.8f)

    fun hitTest(x: Float, y: Float): Key {
        var row = layout.rowCount - 1
        while (row > 0 && y < rowEdge(row, x)) row--
        val keys = layout.rows[row]
        var i = keys.size - 1
        while (i > 0 && x < keyEdge(row, i, y)) i--
        return keys[i]
    }

    /**
     * Qué tecla se quería pulsar. En el centro de cada una manda siempre el dedo; cerca de una
     * frontera decide también [odds], lo que cuesta creer en cada tecla por lo que se va escribiendo.
     */
    fun hitTest(x: Float, y: Float, odds: FloatArray?): Key {
        val key = hitTest(x, y)
        // Hablan de las letras: la primera página de símbolos tiene otras tantas teclas, pero no son esas.
        if (odds == null || odds.size != fits.size || layout.keyFor('q') == null) return key
        val own = layout.keys.indexOf(key)
        if (odds[own].isNaN() || abs(key.offsetX(x)) < CORE_X && abs(y - key.cy) < CORE_Y) return key
        var best = own
        var least = cost(own, x, y) + odds[own]
        for (i in fits.indices) {
            if (i == own || odds[i].isNaN()) continue
            val other = layout.keys[i]
            if (abs(other.offsetX(x)) > REACH || abs(y - other.cy) > REACH) continue
            val total = cost(i, x, y) + odds[i]
            if (total < least) { least = total; best = i }
        }
        return layout.keys[best]
    }

    /**
     * Como el de arriba, pero un toque dudoso nunca es Intro: lo que cae junto a su borde es de la tecla de al
     * lado. Una letra borrada o un punto de más se arreglan; un mensaje enviado a medias, no.
     */
    fun hitTestWary(x: Float, y: Float, odds: FloatArray?): Key {
        val key = hitTest(x, y, odds)
        if (key.kind != KeyKind.ENTER) return key
        return sequenceOf(hitTest(x - WARY_X, y), hitTest(x, y - WARY_Y)).firstOrNull { it.kind != KeyKind.ENTER } ?: key
    }

    /**
     * Contorno de una tecla en unidades de teclado, en el sentido de las agujas del reloj.
     * [top] y [bottom] van de izquierda a derecha y comparten las esquinas con las vecinas.
     */
    class Outline(val top: FloatArray, val bottom: FloatArray)

    fun outline(row: Int, index: Int) = Outline(border(row, index, row), border(row, index, row + 1))

    private fun border(row: Int, index: Int, edge: Int): FloatArray {
        val x0 = corner(row, index, edge)
        val x1 = corner(row, index + 1, edge)
        val straight = edge == 0 || edge == layout.rowCount
        val steps = if (straight) 1 else Math.ceil(((x1 - x0) / 0.08f).toDouble()).toInt().coerceAtLeast(1)
        val at = (0..steps).map { x0 + (x1 - x0) * it / steps }
        // Donde la curva de una fila se quiebra hace falta un punto, o lo dibujado no sería lo que se pulsa.
        val bends = if (straight) emptyList() else (profiles[edge - 1].x + profiles[edge].x).filter { it > x0 + 0.01f && it < x1 - 0.01f }
        val xs = (at + bends).sorted()
        val out = FloatArray(2 * xs.size)
        xs.forEachIndexed { i, x ->
            out[2 * i] = x
            out[2 * i + 1] = rowEdge(edge, x)
        }
        return out
    }

    /** Punto donde se cruzan la frontera vertical [index] y la horizontal [edge]. */
    private fun corner(row: Int, index: Int, edge: Int): Float {
        var x = keyEdge(row, index, edge.toFloat())
        repeat(3) { x = keyEdge(row, index, rowEdge(edge, x)) }
        return x
    }

    /** Lo improbable que es que un toque en ([x], [y]) buscara la tecla [keyIndex] (−log verosimilitud). */
    fun cost(keyIndex: Int, x: Float, y: Float): Float {
        val key = layout.keys[keyIndex]
        val fit = fits[keyIndex]
        val zx = (key.offsetX(x) - fit.dx) / (fit.sx * DECODER_SPREAD)
        val zy = (y - key.cy - fit.dy) / (fit.sy * DECODER_SPREAD)
        return minOf(0.5f * (zx * zx + zy * zy), MAX_COST)
    }

    fun lerp(to: Geometry, t: Float): Geometry =
        Geometry(layout, Array(fits.size) { fits[it].lerp(to.fits[it], t) })

    fun distanceTo(other: Geometry): Float = fits.indices.maxOfOrNull {
        maxOf(abs(fits[it].dx - other.fits[it].dx), abs(fits[it].dy - other.fits[it].dy))
    } ?: 0f

    companion object {
        const val MAX_SHIFT = 0.23f
        const val MAX_SLOPE = 0.22f
        private const val DECODER_SPREAD = 1.2f
        const val MAX_COST = 12f
        /** Dentro de esto (desde la letra) una tecla no se discute. */
        private const val CORE_X = 0.2f
        private const val CORE_Y = 0.22f
        private const val REACH = 0.95f
        /** Lo que cede Intro por la izquierda, donde es más ancha que el punto, y por arriba. */
        private const val WARY_X = 0.15f
        private const val WARY_Y = 0.1f
    }
}
