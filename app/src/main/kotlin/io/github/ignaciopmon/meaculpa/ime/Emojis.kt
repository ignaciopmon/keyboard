package io.github.ignaciopmon.meaculpa.ime

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import io.github.ignaciopmon.meaculpa.core.EmojiIndex
import kotlin.concurrent.thread

/** Los emojis y emoticonos que este Android sabe dibujar. */
class Emojis private constructor(
    val groups: List<List<String>>,
    /** Variantes en filas de seis: sin tono y los cinco tonos de piel. Con "" donde no hay nada. */
    private val variants: Map<String, List<String>>,
    val kaomojis: List<List<String>>,
    private val index: EmojiIndex,
) {
    private val bases = variants.flatMap { (base, all) -> all.filter { it.isNotEmpty() }.map { it to base } }.toMap()

    /** El emoji sin tono del que sale [emoji]. */
    fun baseOf(emoji: String) = bases[emoji] ?: emoji

    fun hasVariants(emoji: String) = emoji in bases

    /** Filas de variantes de [emoji]; vacío si no hay dónde elegir. */
    fun variantsOf(emoji: String): List<List<String>> {
        val paint = Paint()
        val all = variants[baseOf(emoji)].orEmpty().map { if (it.isNotEmpty() && paint.hasGlyph(it)) it else "" }
        val rows = all.chunked(TONES).filter { row -> row.any { it.isNotEmpty() } }
        return if (all.count { it.isNotEmpty() } < 2) emptyList() else rows
    }

    fun find(query: String) = index.find(query)

    companion object {
        /** Sin tono y cinco tonos. */
        const val TONES = 6
        private var cached: Emojis? = null

        /** Llama a [ready] en el hilo principal; al momento si ya se habían leído. */
        fun load(context: Context, ready: (Emojis) -> Unit) {
            cached?.let { ready(it); return }
            val app = context.applicationContext
            val main = Handler(Looper.getMainLooper())
            thread(name = "emoji") {
                val read = read(app)
                main.post { ready(read) }
            }
        }

        @Synchronized
        private fun read(context: Context): Emojis = cached ?: run {
            val paint = Paint()
            fun lines(name: String) = context.assets.open(name).bufferedReader().use { it.readLines() }
            val variants = HashMap<String, List<String>>()
            val groups = lines("emoji.txt").map { line ->
                line.split(' ').map { it.split('|') }.filter { paint.hasGlyph(it[0]) }.map { all ->
                    if (all.size > 1) variants[all[0]] = all
                    all[0]
                }.distinct()
            }
            val kaomojis = lines("kaomoji.txt").map { line ->
                line.split('\t').filter { text -> text.codePoints().allMatch { it == ' '.code || paint.hasGlyph(String(Character.toChars(it))) } }
            }
            val index = EmojiIndex(lines("emoji_es.txt").filter { paint.hasGlyph(it.substringBefore(' ')) })
            Emojis(groups, variants, kaomojis, index).also { cached = it }
        }
    }
}

/** Lo que se recuerda de los emojis: los últimos usados y el tono elegido para cada uno. */
class EmojiHabits(private val prefs: SharedPreferences) {
    val recents get() = saved(Settings.EMOJI, ' ')
    val recentKaomojis get() = saved(Settings.KAOMOJI, '\n')

    /** Variante preferida de cada emoji, como en Gboard: se queda la última que se eligió. */
    val chosen: Map<String, String> get() = saved(Settings.EMOJI_CHOSEN, ' ').chunked(2).filter { it.size == 2 }.associate { it[0] to it[1] }

    fun used(emoji: String) = push(Settings.EMOJI, ' ', emoji)
    fun usedKaomoji(text: String) = push(Settings.KAOMOJI, '\n', text)

    fun choose(base: String, variant: String) {
        val all = if (variant == base) chosen - base else chosen + (base to variant)
        prefs.edit().putString(Settings.EMOJI_CHOSEN, all.entries.joinToString(" ") { "${it.key} ${it.value}" }).apply()
    }

    private fun saved(key: String, separator: Char) = prefs.getString(key, "")!!.split(separator).filter { it.isNotEmpty() }

    private fun push(key: String, separator: Char, text: String) =
        prefs.edit().putString(key, (listOf(text) + (saved(key, separator) - text)).take(RECENTS).joinToString(separator.toString())).apply()

    private companion object {
        /** Cuatro filas de nueve. */
        const val RECENTS = 36
    }
}
