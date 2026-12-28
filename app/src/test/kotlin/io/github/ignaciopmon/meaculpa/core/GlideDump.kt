package io.github.ignaciopmon.meaculpa.core

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Vuelca para `tools/glide` los trazos de ajuste de [GlideBench] y los diccionarios, con las frecuencias que
 * tenía cada palabra al trazarla. Se lanza a mano: -Dvolcar=carpeta. Lo de examen no se vuelca nunca.
 */
class GlideDump {
    private class Out(size: Int) {
        private var bytes = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

        private fun room(n: Int): ByteBuffer {
            if (bytes.remaining() < n) bytes = ByteBuffer.allocate(2 * bytes.capacity()).order(ByteOrder.LITTLE_ENDIAN).put(bytes.array(), 0, bytes.position())
            return bytes
        }

        fun int(v: Int) { room(4).putInt(v) }
        fun short(v: Int) { room(2).putShort(v.toShort()) }
        fun float(v: Float) { room(4).putFloat(v) }
        fun save(file: File) = file.outputStream().use { it.write(bytes.array(), 0, bytes.position()) }
    }

    @Test fun dump() {
        val folder = System.getProperty("volcar")
        assumeTrue(folder != null)
        for (lang in listOf("es", "en")) {
            val dictionary = dictionary(lang)
            tree(dictionary, if (lang == "en") GlideBench.english() else LETTERS).save(File(folder, "$lang.dict"))
            strokes(dictionary, context(lang), File(folder, "$lang-ajuste.tsv")).save(File(folder, "$lang.bin"))
        }
    }

    private fun tree(d: Dictionary, layout: KeyLayout) = Out(1 shl 22).apply {
        int(d.char.size)
        for (c in d.char) short(Letters.base(c).code)
        for (part in listOf(d.child, d.sibling, d.parent)) part.forEach(::int)
        for (part in listOf(d.freq, d.best)) for (v in part) short(v.toInt())
        for (k in 0 until GlideCosts.KEYS) {
            val key = layout.keyFor(GlideCosts.letterOf(k))
            float(key?.cx ?: -99f); float(key?.cy ?: -99f)
        }
        for (n in d.char.indices) short(if (d.freq[n] >= 0 && d.wordAt(n) in RUDE) 1 else 0)
    }

    private fun strokes(d: Dictionary, context: ContextModel, file: File) = Out(1 shl 22).apply {
        val view = Expectation(d, context, null)
        val people = HashMap<String, Int>()
        for (line in file.readLines()) {
            val stroke = GlideBench.parse(line)
            val word = stroke.word.trim { !it.isLetter() }.lowercase()
            if (word.isEmpty() || word.any { !it.isLetter() } || d.frequency(word) < 0) continue
            view.look(Before.of(if (stroke.before.isEmpty()) "" else stroke.before + " "))
            int(people.getOrPut(stroke.person) { people.size }); int(d.node(word))
            val changed = d.freq.indices.filter { view.freq[it] != d.freq[it] }
            int(changed.size)
            for (n in changed) { int(n); int(view.freq[n].toInt()) }
            val trail = stroke.trail
            int(trail.size)
            for (i in 0 until trail.size) { float(trail.x[i]); float(trail.y[i]); int(trail.at[i]) }
        }
    }
}
