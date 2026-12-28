package io.github.ignaciopmon.meaculpa.core

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CompletableFuture
import kotlin.math.hypot

/** Un trazo real de una persona, con lo que tenía que escribir. */
class RealStroke(val person: String, val word: String, val before: String, val trail: Trail)

/**
 * Lee trazos de personas de verdad (swipe.futo.org, licencia MIT; no van en el repositorio) y cuenta
 * cuántas palabras acierta. Se lanza a mano: -Dtrazos=carpeta [-Dparte=ajuste|examen] [-Dlang=es] [-Dtope=N].
 */
class GlideBench {
    private val folder = System.getProperty("trazos")
    private val lang = System.getProperty("lang", "es")
    private val part = System.getProperty("parte", "ajuste")

    @Test fun real() {
        assumeTrue(folder != null)
        val strokes = File(folder, "$lang-$part.tsv").readLines().map(::parse).take(Integer.getInteger("tope", 100_000))
        // En inglés la distribución de los datos no lleva Ñ y la segunda fila va centrada.
        val layout = if (lang == "en") english() else LETTERS
        dictionary(lang); context(lang)
        println("$lang/$part: ${strokes.size} trazos de ${strokes.distinctBy { it.person }.size} personas")
        println("modo | trazos | a la primera | sin mirar tildes | entre las 4 primeras || limpios | a la primera | sin tildes | entre 4 || ms media | ms p95")
        for ((name, context, learn) in listOf(Triple("sin contexto", false, false), Triple("con contexto", true, false), Triple("+ aprendiendo", true, true))) {
            val people = strokes.groupBy { it.person }.values.toList()
            val out = (0..1).map { half -> CompletableFuture.supplyAsync { people.filterIndexed { i, _ -> i % 2 == half }.flatMap { play(it, layout, context, learn) } } }.flatMap { it.get() }
            println("$name | ${line(out)} || ${line(out.filter { it.clean })} || ${ms(out)}")
            if (learn || context) {
                val long = out.groupBy { it.person }.values.filter { it.size >= 60 }
                println("   quien tiene ≥60 (${long.size}): primer tercio ${rate(long.flatMap { it.take(it.size / 3) })}, último ${rate(long.flatMap { it.takeLast(it.size / 3) })}")
            }
            if (context && !learn) {
                for (n in listOf(2..3, 4..5, 6..8, 9..30)) println("   de $n letras: ${line(out.filter { it.word.length in n })}")
                System.getProperty("fallos")?.toInt()?.let { n -> out.filter { it.clean && it.at != 0 }.take(n).forEach { println("   ✗ ${it.before.takeLast(24)}[${it.word}] → ${it.got}") } }
            }
        }
    }

    private class Result(val person: String, val word: String, val before: String, val got: List<String>, val at: Int, val atFolded: Int, val clean: Boolean, val ms: Double)

    private fun play(strokes: List<RealStroke>, layout: KeyLayout, context: Boolean, learn: Boolean): List<Result> {
        val view = Expectation(dictionary(lang), if (context) context(lang) else null, null)
        val sources = listOf(Source(view.dictionary, view = view))
        val model = TouchModel()
        val out = ArrayList<Result>()
        for (s in strokes) {
            val word = s.word.trim { !it.isLetter() }.lowercase()
            // Una letra suelta se pulsa, y lo que no está en el diccionario no se puede acertar.
            if (word.length < 2 || word.any { !it.isLetter() } || view.dictionary.frequency(word) < 0) continue
            view.look(if (context) Before.of(if (s.before.isEmpty()) "" else s.before + " ") else Before.NOTHING)
            val glider = Glider(layout, sources, model.takeIf { learn }, RUDE)
            val t0 = System.nanoTime()
            val got = glider.read(s.trail)
            val ms = (System.nanoTime() - t0) / 1e6
            val at = got.indexOfFirst { it.equals(word, true) }
            out += Result(s.person, word, s.before, got, at, got.indexOfFirst { Letters.fold(it.lowercase()) == Letters.fold(word) }, clean(s.trail, word, layout), ms)
            // Como en la vida real: enseña si acertó o si la buena estaba en la tira para elegirla.
            if (learn && at >= 0) Glider.teach(s.trail, word, layout, model)
        }
        return out
    }

    /** Pasa cerca de todas las letras y por orden: los demás son trazos abandonados o de otra palabra. */
    private fun clean(t: Trail, word: String, layout: KeyLayout): Boolean {
        var i = 0
        for ((n, c) in word.withIndex()) {
            val key = layout.keyFor(c) ?: return false
            while (i < t.size && hypot(t.x[i] - key.cx, t.y[i] - key.cy) > 1.2f) i++
            if (i == t.size) return false
            if (n == 0 && i > 0 && hypot(t.x[0] - key.cx, t.y[0] - key.cy) > 1.6f) return false
        }
        val end = layout.keyFor(word.last())!!
        return hypot(t.x[t.size - 1] - end.cx, t.y[t.size - 1] - end.cy) < 1.6f
    }

    private fun line(r: List<Result>) = "${r.size} | ${rate(r)} | ${pc(r.count { it.atFolded == 0 }, r.size)} | ${pc(r.count { it.at in 0..3 }, r.size)}"
    private fun rate(r: List<Result>) = pc(r.count { it.at == 0 }, r.size)
    private fun pc(n: Int, of: Int) = "%.1f %%".format(100.0 * n / maxOf(1, of))
    private fun ms(r: List<Result>) = r.map { it.ms }.sorted().let { "%.2f | %.2f".format(it.average(), it[it.size * 95 / 100]) }

    companion object {
        fun parse(line: String): RealStroke {
            val part = line.split('\t', limit = 6)
            val trail = Trail()
            for (p in part[5].split(' ')) p.split(',').let { trail.add(it[0].toFloat(), it[1].toFloat(), it[2].toInt()) }
            return RealStroke(part[0], part[1], part[2], trail)
        }

        /** La QWERTY de los datos en inglés: nueve letras centradas en la segunda fila. */
        fun english(): KeyLayout {
            fun row(chars: String, r: Int, left: Float) = chars.mapIndexed { i, c -> Key(c.toString(), KeyKind.CHAR, c.toString(), r, left + i, 1f) }
            return KeyLayout(listOf(row("qwertyuiop", 0, 0f), row("asdfghjkl", 1, 0.5f), row("zxcvbnm", 2, 1.5f), LETTERS.rows[3]))
        }
    }
}
