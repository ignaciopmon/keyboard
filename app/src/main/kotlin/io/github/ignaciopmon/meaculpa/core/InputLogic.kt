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
    /** Ha terminado una palabra y la ha dejado tal como la escribió. */
    fun onWordKept(word: String)
    /** Palabra terminada, corregida o no: sirve para saber en qué idioma se está escribiendo. */
    fun onWordDone(word: String)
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
    /** La corrección que se acaba de deshacer con borrar. */
    private var undone: Correction? = null
    /** Corrección cerrada con un punto: puede resultar que era el principio de una dirección. */
    private var dotted: Correction? = null
    /** La palabra va pegada a una arroba, un punto, una cifra…: es una dirección o un usuario. */
    private var glued = false
    private var autoSpace = false
    private var lastSpaceAt = 0L

    fun start(traits: FieldTraits, cursor: Int) {
        this.traits = traits
        // Al girar el móvil el campo sigue siendo el mismo, con su palabra a medias: si no se da
        // por escrita, la siguiente letra la sustituiría.
        target.finishComposing()
        forget()
        memory.reset(cursor)
        publish(Suggestions.NONE)
    }

    fun finish() {
        if (composing.isNotEmpty() || dictating) target.finishComposing()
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
        undone = null
        dotted = null
        glued = false
        autoSpace = false
        lastSpaceAt = 0
        dictating = false
    }

    /** Se ha borrado lo aprendido: los toques recientes ya no deben enseñar nada. */
    fun forgetTouches() = memory.reset(memory.absoluteCursor)

    /** El cursor se ha movido por algo ajeno al teclado. */
    fun cursorMoved(position: Int, selection: Boolean) {
        if (composing.isNotEmpty() || dictating) target.finishComposing()
        learn()
        forget()
        memory.moveTo(position)
        if (!selection) resume()
        refresh()
    }

    fun type(text: String, tap: Tap?, now: Long) {
        val c = text.singleOrNull()
        if (target.hasSelection()) {
            learn()
            forget()
            memory.reset(memory.absoluteCursor)
            // Lo primero que se escribe sustituye a la selección; si es una letra, abre palabra.
            if (c != null && Letters.isWordChar(c)) letter(c, tap) else put(text, null)
            refresh()
            return
        }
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
            if (composing.isEmpty()) glued = isGlue(target.textBefore(2))
            composing.append(c)
            target.compose(composing.toString())
        }
        memory.typed(c, tap)
    }

    /** Con el cursor en mitad de una palabra se escribe letra a letra, sin adivinar nada. */
    private fun insideWord(): Boolean = !traits.suggest ||
        target.textAfter(1).firstOrNull()?.let(Letters::isWordChar) == true ||
        target.textBefore(1).firstOrNull()?.let(Letters::isWordChar) == true

    /** ¿Lo que se escriba detrás de [before] forma parte de una dirección o un usuario? */
    private fun isGlue(before: String): Boolean {
        val c = before.lastOrNull() ?: return false
        if (c != '.') return c in "@_/#\\" || Character.isDigit(c)
        // "bueno...mañana" son puntos suspensivos, no una dirección.
        val previous = before.getOrNull(before.length - 2) ?: return false
        return Character.isLetterOrDigit(previous) || previous in "@_/#\\-"
    }

    private fun separator(text: String, tap: Tap?, now: Long) = target.batch {
        val hadWord = composing.isNotEmpty()
        val swallowSpace = autoSpace && text.length == 1 && text[0] in CLOSING
        val segment = composing.toString()
        val start = dotted
        if (hadWord) closeWord(text) else lastCorrection = null
        if (start != null) keepAddress(start, segment, text)

        when {
            text == " " && autoSpace -> {
                // El espacio ya lo puso la sugerencia.
                autoSpace = false
                lastSpaceAt = now
                return@batch
            }
            text == " " && !hadWord && traits.spaceAfterPunctuation && now - lastSpaceAt < DOUBLE_SPACE_MS && afterWordSpace() -> {
                target.deleteBefore(1)
                memory.erased(1, forget = true)
                put(". ", null)
                lastSpaceAt = 0
                return@batch
            }
            swallowSpace -> {
                target.deleteBefore(1)
                memory.erased(1, forget = true)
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

    /** "mariag.lopez@": lo de antes del punto no era el final de una frase, así que vuelve como se tecleó. */
    private fun keepAddress(start: Correction, segment: String, separator: String) {
        val ending = segment.lowercase()
        val isAddress = separator == "@" ||
            // "También.es que…" sin espacio es más corriente que un dominio con la tilde quitada.
            ending in DOMAINS && (ending != "es" || Letters.bare(start.typed) != Letters.bare(start.applied))
        if (isAddress) {
            val token = target.textBefore(96).takeLastWhile { !it.isWhitespace() }
            val at = token.lastIndexOf(start.applied + ".")
            if (at >= 0) {
                target.deleteBefore(token.length - at)
                memory.reset(memory.absoluteCursor - (token.length - at))
                put(start.typed + token.substring(at + start.applied.length), null)
            }
        }
        if (isAddress || separator.isBlank()) dotted = null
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
        val rejected = undone?.takeIf { it.typed == typed }
        val fix = when {
            !ends -> null
            // "mañana " + borrar + ",": se quería quitar el espacio, no la tilde.
            rejected != null && separator != " " && Letters.bare(rejected.applied) == Letters.bare(typed) -> rejected.applied
            else -> suggestions.takeIf { it.typed == typed }?.correction
        }
        if (fix != null) {
            target.commit(fix)
            memory.replaced(typed.length, fix)
            lastCorrection = Correction(typed, fix, separator)
            if (separator == ".") dotted = lastCorrection
        } else {
            target.finishComposing()
            lastCorrection = null
            if (traits.learn && ends && !glued) {
                if (rejected != null && separator == " ") listener.onCorrectionRejected(typed)
                val word = typed.trimEnd('\'')
                // Volver a cerrar una palabra que ya estaba escrita no es repetirla.
                if (word.length > 1 && (typed != protectedWord || rejected != null)) listener.onWordKept(word)
            }
        }
        if (traits.learn && !glued) listener.onWordDone(fix ?: typed)
        protectedWord = null
        undone = null
        glued = false
        composing.setLength(0)
    }

    /** Texto que no sale de las teclas: algo pegado, un emoji del panel… No enseña nada de los toques. */
    fun insert(text: String) {
        settleHere()
        put(text, null)
        refresh()
    }

    /**
     * Lo que se va oyendo al dictar: cada aviso sustituye al anterior hasta que, con [done], queda
     * escrito. Se separa de lo que ya haya y empieza en mayúscula donde tocaría al teclear. Sin nada
     * oído aún, solo da por escrita la palabra a medias.
     */
    fun dictate(text: String, done: Boolean) {
        val heard = text.trim()
        if (heard.isEmpty()) {
            if (!dictating) { settleHere(); refresh() }
            return
        }
        target.batch {
            if (!dictating) {
                settleHere()
                dictating = true
                if (heard[0] !in CLOSING && target.textBefore(1).any { !it.isWhitespace() && it !in OPENING }) put(" ", null)
                dictatedCapital = target.wantsCapital()
            }
            // En «¿qué tal?» la mayúscula es para la letra, no para el signo.
            val first = heard.indexOfFirst { it !in OPENING }
            val shown = if (dictatedCapital && first >= 0) heard.replaceRange(first, first + 1, heard[first].uppercase()) else heard
            if (!done) {
                target.compose(shown)
                return@batch
            }
            dictating = false
            put(shown, null)
            // Detrás, un espacio para seguir; como el de las sugerencias, un signo se lo come.
            autoSpace = traits.spaceAfterPunctuation && target.textAfter(1).none { it.isWhitespace() || it in CLOSING }
            if (autoSpace) put(" ", null)
        }
        refresh()
    }

    private var dictating = false
    private var dictatedCapital = false

    /** Cierra lo que haya a medias sin tocarlo. */
    private fun settleHere() {
        if (composing.isNotEmpty()) target.finishComposing()
        learn()
        forget()
        if (target.hasSelection()) memory.reset(memory.absoluteCursor)
    }

    fun pick(word: String) {
        if (composing.isEmpty()) {
            // Predicción: la palabra siguiente, sin haber tecleado nada.
            target.batch { put("$word ", null) }
            autoSpace = true
            if (traits.learn) listener.onWordDone(word)
            refresh()
            return
        }
        target.batch {
            val typed = composing.toString()
            target.commit(word)
            if (word != typed) memory.replaced(typed.length, word)
            if (traits.learn && !glued) {
                if (word == typed && (typed != protectedWord || undone != null)) listener.onWordKept(word)
                listener.onWordDone(word)
            }
            // El espacio, solo si detrás no hay nada: al arreglar una palabra anterior ya está puesto,
            // y en una dirección ("yo@gmail" + ".com") estorba.
            val next = target.textAfter(1)
            val open = !glued && (next.isEmpty() || next[0] == '\n')
            composing.setLength(0)
            lastCorrection = null
            protectedWord = null
            undone = null
            glued = false
            if (open) put(" ", null)
            autoSpace = open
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
                val n = Graphemes.last(target.textBefore(32))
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
        protectedWord = null
        undone = null
        glued = false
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
        undone = fixed
        dotted = null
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
        val before = target.textBefore(48)
        val word = before.takeLastWhile(Letters::isWordChar)
        if (word.isEmpty() || word.length > 24 || !target.recompose(word.length)) return
        composing.append(word)
        protectedWord = word
        glued = isGlue(before.dropLast(word.length))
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
        suggestions = if (value.typed == protectedWord || glued || !traits.correct) Suggestions(value.typed, value.words, null) else value
        listener.onSuggestions(suggestions)
    }

    companion object {
        private const val CLOSING = ".,;:!?)"
        private const val OPENING = "([{¿¡«“‘\"'/@#-_"
        private const val DOUBLE_SPACE_MS = 700L
        private val DOMAINS = "com es org net eu info gob edu io app cat gal eus pt br uk mx ar co cl pe tv".split(' ').toSet()
    }
}
