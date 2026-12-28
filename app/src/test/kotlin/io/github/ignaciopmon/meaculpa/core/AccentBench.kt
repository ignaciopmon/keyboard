package io.github.ignaciopmon.meaculpa.core

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CompletableFuture

/**
 * Frases bien escritas, tecleadas sin una sola tilde: cuántas pone el teclado, cuántas faltan y cuántas
 * pone donde no van. Por defecto, las de las pruebas; con -Dfrases=archivo [-Dlang=es] [-Dtope=N] y
 * [-Ddetalle=60], las que sean, tal cual y como en un chat (minúsculas y sin signos). Con -Dseguido=1 las
 * escribe todas la misma persona, con lo que se va aprendiendo de ella.
 */
class AccentBench {
    class Score {
        var words = 0; var needed = 0; var missing = 0; var extra = 0; var other = 0; var whole = 0; var lines = 0
        val which = HashMap<String, Int>()
        val sample = ArrayList<String>()

        operator fun plusAssign(o: Score) {
            words += o.words; needed += o.needed; missing += o.missing; extra += o.extra; other += o.other; whole += o.whole; lines += o.lines
            for ((k, n) in o.which) which.merge(k, n, Int::plus)
            sample += o.sample
        }

        val put get() = needed - missing
        override fun toString() = "%d palabras | con tilde %d | faltan %d | de más %d (1 por cada %.0f bien) | otra cosa %d | frases idénticas %.1f %%".format(
            words, needed, missing, extra, put.toDouble() / maxOf(1, extra), other, 100.0 * whole / lines)
    }

    companion object {
        /** Como quien no pone tildes, salvo la eñe, que tiene su tecla. */
        fun plain(text: String) = text.map { c -> if (!c.isLetter()) c else Letters.base(c).let { if (c.isUpperCase()) it.uppercaseChar() else it } }.joinToString("")

        fun chat(text: String) = text.lowercase().map { if (it.isLetterOrDigit() || it == '\'') it else ' ' }.joinToString("").trim().replace(Regex(" +"), " ")

        fun score(lang: String, lines: List<String>, langs: List<String> = listOf(lang)): Score {
            val chunks = lines.chunked(maxOf(1, lines.size / 3 + 1))
            for (l in langs) { dictionary(l); context(l) }
            return chunks.map { CompletableFuture.supplyAsync { part(it, langs) } }.map { it.get() }.fold(Score()) { a, b -> a.apply { plusAssign(b) } }
        }

        private fun part(lines: List<String>, langs: List<String>) = Score().apply {
            val always = if (Integer.getInteger("seguido", 0) > 0) Session(langs) else null
            for (line in lines) {
                val typed = plain(line)
                val s = always?.apply { logic.finish(); field.text = ""; field.cursor = 0; logic.start(FieldTraits(), 0) } ?: Session(langs)
                // El último toque es un espacio, o el signo con el que acaba la frase.
                s.type(if (typed.last().isLetterOrDigit()) "$typed " else typed)
                val got = s.field.text.trim().split(' ')
                val want = line.trim().split(' ')
                val raw = typed.trim().split(' ')
                this.lines++
                if (got.size != want.size) { other++; continue }
                var same = true
                for (i in want.indices) {
                    words++
                    val w = want[i].lowercase(); val g = got[i].lowercase(); val t = raw[i].lowercase()
                    if (w != t) needed++
                    if (w == g) continue
                    same = false
                    when {
                        g == t -> { missing++; which.merge("falta $w", 1, Int::plus) }
                        plain(g) == plain(t) -> { extra++; if (w != t) missing++; which.merge("SOBRA $w→$g", 1, Int::plus) }
                        else -> { other++; if (w != t) missing++; which.merge("OTRA $w→$g", 1, Int::plus) }
                    }
                }
                if (same) whole++ else sample += "$line ⟵ ${s.field.text}"
            }
        }
    }

    @Test fun bench() {
        val file = System.getProperty("frases")
        val only = System.getProperty("lang")
        val top = Integer.getInteger("tope", 100_000)
        val detail = Integer.getInteger("detalle", 0)
        for (lang in if (only != null) listOf(only) else listOf("es", "pt", "en")) {
            val lines = File(file ?: "src/test/resources/frases-$lang.txt").readLines().filter { it.isNotBlank() }.take(top)
            for (mode in listOf("con signos", "chat")) {
                if (file == null && mode == "con signos") continue
                val start = System.nanoTime()
                val score = score(lang, if (mode == "chat") lines.map(::chat).filter { it.isNotEmpty() } else lines)
                println("$lang | $mode | $score | ${(System.nanoTime() - start) / 1_000_000} ms")
                if (file == null) {
                    // En portugués, casi todas las que faltan son «é» y «à», que no están en el diccionario.
                    assertTrue("$lang $score", score.missing <= score.needed * 0.2)
                    assertTrue("$lang $score", score.extra <= score.put / 25 + 1)
                }
                if (detail > 0) {
                    println(score.which.entries.sortedByDescending { it.value }.take(detail).joinToString("  ·  ") { "${it.value} ${it.key}" })
                    score.sample.take(detail).forEach(::println)
                }
            }
        }
    }
}
