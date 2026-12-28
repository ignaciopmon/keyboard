package io.github.ignaciopmon.meaculpa.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class GeometryTest {
    private val layouts = listOf(false, true).flatMap { n -> Page.entries.map { Layouts.of(it, n) } }

    private fun randomFits(layout: KeyLayout, random: Random) = Array(layout.keys.size) {
        KeyFit(
            random.nextFloat() * 2.4f - 1.2f, random.nextFloat() * 2.4f - 1.2f,
            0.16f + random.nextFloat() * 0.3f, 0.13f + random.nextFloat() * 0.22f,
        )
    }

    @Test fun `todas las filas llenan el ancho sin huecos`() {
        for (layout in layouts) for (row in layout.rows) {
            var x = 0f
            for (key in row) { assertEquals(x, key.left, 1e-4f); x += key.width }
            assertEquals(KeyLayout.COLUMNS, x, 1e-4f)
        }
    }

    @Test fun `las teclas de una pagina no se repiten`() {
        for (layout in layouts) {
            val ids = layout.keys.map { it.id }
            assertEquals(ids.toSet().size, ids.size)
        }
    }

    @Test fun `sin aprender, cada tecla es su rectangulo`() {
        for (layout in layouts) {
            val g = Geometry(layout)
            for (key in layout.keys) for (fx in listOf(0.02f, 0.5f, 0.98f)) for (fy in listOf(0.02f, 0.5f, 0.98f)) {
                assertEquals(key, g.hitTest(key.left + key.width * fx, key.row + fy))
            }
        }
    }

    @Test fun `pase lo que pase, la letra queda dentro de su tecla`() {
        val random = Random(1)
        repeat(300) {
            for (layout in layouts) {
                val g = Geometry(layout, randomFits(layout, random))
                for (key in layout.keys) for (dx in listOf(-0.17f, 0f, 0.17f)) for (dy in listOf(-0.15f, 0f, 0.15f)) {
                    assertEquals(key, g.hitTest(key.cx + dx, key.cy + dy))
                }
            }
        }
    }

    @Test fun `lo que se dibuja es lo que se pulsa`() {
        val random = Random(2)
        var checked = 0
        repeat(60) {
            val layout = layouts[it % layouts.size]
            val g = Geometry(layout, randomFits(layout, random))
            val outlines = layout.rows.mapIndexed { r, row -> row.indices.map { i -> row[i] to g.outline(r, i) } }.flatten()
            repeat(400) {
                val x = random.nextFloat() * 10f
                val y = random.nextFloat() * layout.rowCount
                val hit = g.hitTest(x, y)
                val drawn = outlines.filter { (_, o) -> inside(o, x, y) }.map { it.first }
                if (drawn.size != 1) return@repeat
                checked++
                // Junto a los quiebros se admite una diferencia de un par de píxeles.
                val near = listOf(0f, -E, E).flatMap { dx -> listOf(0f, -E, E).map { dy -> g.hitTest(x + dx, y + dy) } }
                assertTrue("en ($x, $y) se ve ${drawn[0]} y se pulsa $hit", drawn[0] in near)
            }
        }
        assertTrue("casi todos los puntos deben caer en una sola tecla dibujada: $checked", checked > 60 * 400 * 0.985)
    }

    /** Dedos que apuntan al centro y se van lo que se van los de verdad ([KeyFit]), y otros que caen bajo. */
    @Test fun `un toque dudoso no envia`() {
        for (low in listOf(0f, 0.17f)) {
            val g = Geometry(LETTERS)
            fun share(id: String, wary: Boolean): Double {
                val random = java.util.Random(3)
                val key = LETTERS.keys.first { it.id == id }
                return List(20_000) {
                    val x = (key.cx + random.nextGaussian() * KeyFit.SIGMA_X).toFloat()
                    val y = (key.cy + low + random.nextGaussian() * KeyFit.SIGMA_Y).toFloat()
                    if ((if (wary) g.hitTestWary(x, y, null) else g.hitTest(x, y)).kind == KeyKind.ENTER) 1 else 0
                }.average() * 100
            }
            val rows = listOf(".", "backspace", "enter").associateWith { share(it, false) to share(it, true) }
            println("bajo $low, % que acaban en Intro (antes → ahora): " + rows.entries.joinToString { (id, v) -> "$id %.1f → %.1f".format(v.first, v.second) })
            assertTrue("$rows", rows.getValue(".").let { it.second < it.first / 2 })
            assertTrue("$rows", rows.getValue("backspace").let { it.second < it.first / 1.5 })
            assertTrue("intro se sigue pulsando sin apuntar: $rows", rows.getValue("enter").let { it.second > 94 })
        }
    }

    private val E = 0.03f

    private fun inside(o: Geometry.Outline, x: Float, y: Float): Boolean {
        val points = ArrayList<Pair<Float, Float>>()
        for (i in 0 until o.top.size / 2) points += o.top[2 * i] to o.top[2 * i + 1]
        for (i in o.bottom.size / 2 - 1 downTo 0) points += o.bottom[2 * i] to o.bottom[2 * i + 1]
        var odd = false
        var j = points.size - 1
        for (i in points.indices) {
            val (xi, yi) = points[i]; val (xj, yj) = points[j]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) odd = !odd
            j = i
        }
        return odd
    }
}
