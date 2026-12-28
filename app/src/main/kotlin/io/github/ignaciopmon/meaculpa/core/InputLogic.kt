package io.github.ignaciopmon.meaculpa.core

/** El campo de texto de la app en la que se escribe. */
interface TextTarget {
    /** Escribe [text] sustituyendo la palabra en curso, si la hay. */
    fun commit(text: String)
    fun compose(text: String)
    fun finishComposing()
    /** Convierte las [length] letras anteriores al cursor en la palabra en curso. */
    fun recompose(length: Int): Boolean
    fun deleteBefore(length: Int)
    fun textBefore(length: Int): String
    fun textAfter(length: Int): String
    fun hasSelection(): Boolean
    /** ¿Toca mayúscula en el cursor? */
    fun wantsCapital(): Boolean
    /** Pulsa Intro o la acción del campo (enviar, buscar…). */
    fun enter(): Boolean
    fun sendBackspace()
    fun batch(block: () -> Unit)
}

/** Qué se puede hacer en el campo actual. */
class FieldTraits(
    val suggest: Boolean = true,
    val correct: Boolean = true,
    val learn: Boolean = true,
    val spaceAfterPunctuation: Boolean = true,
)

interface InputListener {
    fun onSuggestions(suggestions: Suggestions)
    /** El modelo ha aprendido; [blames] son las erratas que el teclado asume. */
    fun onLearned(blames: List<Blame>)
    /** El usuario ha insistido en una palabra que no está en el diccionario. */
    fun onWordKept(word: String)
    /** Ha deshecho una corrección y ha dejado [word] como estaba. */
    fun onCorrectionRejected(word: String)
}

/** Traduce pulsaciones en texto: palabra en curso, autocorrección, espacios y borrado. */
class InputLogic(
    private val target: TextTarget,
    private val memory: TypingMemory,
    private val listener: InputListener,
    private val decoder: () -> Decoder?,
) {
    private class Correction(val typed: String, val applied: String, val separator: String)

    var traits = FieldTraits()
        private set
    private val composing = StringBuilder()
    private var suggestions = Suggestions.NONE
    private var lastCorrection: Correction? = null
    /** Palabra que el usuario ha rescatado de la autocorrección: no se vuelve a tocar. */
    private var protectedWord: String? = null
    private var undoneWord: String? = null
    private var autoSpace = false
    private var lastSpaceAt = 0L

    fun start(traits: FieldTraits, cursor: Int) {
        this.traits = traits
        forget()
        memory.reset(cursor)
        publish(Suggestions.NONE)
    }

    fun finish() {
        if (composing.isNotEmpty()) target.finishComposing()
        learn()
        forget()
        memory.reset(0)
    }

    /** La app ha reiniciado el campo sin despedirse: se aprende de lo que hubiera. */
    fun abandon() = learn()

    private fun forget() {
        composing.setLength(0)
        lastCorrection = null
        protectedWord = null
        undoneWord = null
        autoSpace = false
        lastSpaceAt = 0
    }

    /** El cursor se ha movido por algo ajeno al teclado. */
    fun cursorMoved(position: Int, selection: Boolean) {
        if (composing.isNotEmpty()) target.finishComposing()
        learn()
        forget()
        memory.moveTo(position)
        if (!selection) resume()
        refresh()
    }

    fun type(text: String, tap: Tap?, now: Long) {
        if (target.hasSelection()) {
            learn()
            forget()
            target.commit(text)
            memory.reset(memory.absoluteCursor + text.length)
            refresh()
            return
        }
        val c = text.singleOrNull()
        val inWord = composing.isNotEmpty()
        if (c != null && (Letters.isWordChar(c) || c == '\'' && inWord)) letter(c, tap) else separator(text, tap, now)
        refresh()
    }

    private fun letter(c: Char, tap: Tap?) {
        // Al empezar palabra nueva, la anterior se da por buena.
        if (composing.isEmpty()) learn()
        lastCorrection = null
        autoSpace = false
        if (composing.isEmpty() && insideWord()) {
            target.commit(c.toString())
        } else {
            composing.append(c)
            target.compose(composing.toString())
        }
        memory.typed(c, tap)
    }

    /** Con el cursor en mitad de una palabra se escribe letra a letra, sin adivinar nada. */
    private fun insideWord(): Boolean = !traits.suggest ||
        target.textAfter(1).firstOrNull()?.let(Letters::isWordChar) == true ||
        target.textBefore(1).firstOrNull()?.let(Letters::isWordChar) == true

    private fun separator(text: String, tap: Tap?, now: Long) = target.batch {
        val hadWord = composing.isNotEmpty()
        val swallowSpace = autoSpace && text.length == 1 && text[0] in CLOSING
        if (hadWord) closeWord(text) else lastCorrection = null

        when {
            text == " " && autoSpace -> {
                // El espacio ya lo puso la sugerencia.
                autoSpace = false
                lastSpaceAt = now
                return@batch
            }
            text == " " && !hadWord && traits.spaceAfterPunctuation && now - lastSpaceAt < DOUBLE_SPACE_MS && afterWordSpace() -> {
                target.deleteBefore(1)
                memory.erased(1)
                put(". ", null)
                lastSpaceAt = 0
                return@batch
            }
            swallowSpace -> {
                target.deleteBefore(1)
                memory.erased(1)
                put(text, null)
                put(" ", null)
                // Sigue siendo un espacio automático: "hola?!" no debe quedar "hola? !".
                autoSpace = true
                return@batch
            }
        }
        autoSpace = false
        lastSpaceAt = if (text == " ") now else 0
        put(text, tap)
    }

    private fun afterWordSpace(): Boolean {
        val before = target.textBefore(2)
        return before.length == 2 && before[1] == ' ' && Character.isLetterOrDigit(before[0])
    }

    private fun put(text: String, tap: Tap?) {
        target.commit(text)
        text.forEach { memory.typed(it, tap) }
    }

    private fun closeWord(separator: String) {
        val typed = composing.toString()
        // Solo se corrige al terminar de verdad la palabra: "wifi2" o "yo@" se dejan como están.
        val ends = separator == " " || separator in CLOSING || separator == "…"
        val fix = if (ends) suggestions.takeIf { it.typed == typed }?.correction else null
        if (fix != null) {
            target.commit(fix)
            memory.replaced(typed.length, fix)
            lastCorrection = Correction(typed, fix, separator)
        } else {
            target.finishComposing()
            lastCorrection = null
            if (traits.learn && typed.length > 1) {
                if (typed == undoneWord) listener.onCorrectionRejected(typed)
                listener.onWordKept(typed)
            }
        }
        protectedWord = null
        undoneWord = null
        composing.setLength(0)
    }

    fun pick(word: String) {
        if (composing.isEmpty()) return
        target.batch {
            val typed = composing.toString()
            target.commit(word)
            if (word == typed) {
                if (traits.learn) listener.onWordKept(word)
            } else {
                memory.replaced(typed.length, word)
            }
            composing.setLength(0)
            lastCorrection = null
            protectedWord = null
            put(" ", null)
            autoSpace = true
        }
        refresh()
    }

    fun backspace(repeating: Boolean = false) {
        autoSpace = false
        lastSpaceAt = 0
        val fixed = lastCorrection
        lastCorrection = null
        when {
            target.hasSelection() -> {
                learn()
                forget()
                target.commit("")
                memory.reset(memory.absoluteCursor)
            }
            fixed != null && target.textBefore(fixed.applied.length + fixed.separator.length) == fixed.applied + fixed.separator ->
                undo(fixed)
            composing.isNotEmpty() -> {
                composing.setLength(composing.length - 1)
                if (composing.isEmpty()) target.commit("") else target.compose(composing.toString())
                memory.erased(1)
            }
            else -> {
                val n = lastGrapheme(target.textBefore(32))
                if (n == 0) {
                    target.sendBackspace()
                } else {
                    target.deleteBefore(n)
                    memory.erased(n)
                    if (!repeating) resume()
                }
            }
        }
        refresh()
    }

    /** Borra la última palabra entera (al mantener pulsado). */
    fun deleteWord() {
        if (composing.isNotEmpty()) {
            target.finishComposing()
            composing.setLength(0)
        }
        lastCorrection = null
        val before = target.textBefore(64)
        val end = before.trimEnd().length
        var start = end
        while (start > 0 && !before[start - 1].isWhitespace()) start--
        val n = before.length - start
        if (n == 0) return backspace(true)
        target.deleteBefore(n)
        memory.erased(n)
        refresh()
    }

    private fun undo(fixed: Correction) = target.batch {
        val length = fixed.applied.length + fixed.separator.length
        target.deleteBefore(length)
        // Lo corregido no era errata: se olvida sin culpar a nadie.
        memory.reset(memory.absoluteCursor - length)
        composing.append(fixed.typed)
        target.compose(fixed.typed)
        fixed.typed.forEach { memory.typed(it, null) }
        protectedWord = fixed.typed
        undoneWord = fixed.typed
    }

    fun enter() {
        if (composing.isNotEmpty()) {
            target.finishComposing()
            composing.setLength(0)
        }
        learn()
        forget()
        if (target.enter()) memory.typed('\n', null)
        refresh()
    }

    /** Vuelve a abrir la palabra que toca el cursor, para seguir corrigiéndola. */
    private fun resume() {
        if (!traits.suggest || composing.isNotEmpty()) return
        if (target.textAfter(1).firstOrNull()?.let(Letters::isWordChar) == true) return
        val word = target.textBefore(48).takeLastWhile(Letters::isWordChar)
        if (word.isEmpty() || word.length > 24 || !target.recompose(word.length)) return
        composing.append(word)
        protectedWord = word
        if (!memory.endsWith(word)) {
            memory.reset(memory.absoluteCursor - word.length)
            word.forEach { memory.typed(it, null) }
        }
    }

    private fun learn() {
        if (!traits.learn) return
        listener.onLearned(memory.settle())
    }

    private fun refresh() {
        val word = composing.toString()
        publish(
            if (word.isEmpty() || !traits.suggest) Suggestions.NONE
            else decoder()?.suggest(word, memory.tapsBefore(word.length)) ?: Suggestions.NONE,
        )
    }

    private fun publish(value: Suggestions) {
        // Una palabra protegida se sigue pudiendo cambiar a mano, pero no sola.
        suggestions = if (value.typed == protectedWord || !traits.correct) Suggestions(value.typed, value.words, null) else value
        listener.onSuggestions(suggestions)
    }

    companion object {
        private const val CLOSING = ".,;:!?)"
        private const val DOUBLE_SPACE_MS = 700L

        /** Longitud del último carácter visible: un emoji compuesto ocupa muchos. */
        fun lastGrapheme(text: String): Int {
            if (text.isEmpty()) return 0
            var i = text.length
            fun previous(): Int {
                val cp = Character.codePointBefore(text, i)
                i -= Character.charCount(cp)
                return cp
            }
            var cp = previous()
            var flags = if (cp in 0x1F1E6..0x1F1FF) 1 else 0
            while (i > 0) {
                val before = Character.codePointBefore(text, i)
                val joined = when {
                    before == 0x200D || cp == 0x200D -> true
                    cp == 0xFE0F || cp == 0x20E3 || cp in 0x1F3FB..0x1F3FF || cp in 0xE0020..0xE007F -> true
                    Character.getType(cp) == Character.NON_SPACING_MARK.toInt() -> true
                    cp in 0x1F1E6..0x1F1FF && before in 0x1F1E6..0x1F1FF && flags == 1 -> { flags++; true }
                    else -> false
                }
                if (!joined) break
                cp = previous()
            }
            return text.length - i
        }
    }
}
