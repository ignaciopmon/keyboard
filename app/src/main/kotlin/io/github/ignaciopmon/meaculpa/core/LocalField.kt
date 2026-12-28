package io.github.ignaciopmon.meaculpa.core

/**
 * Un campo de texto del propio teclado (la frase por traducir, buscar un emoji…), con las mismas
 * reglas que el de cualquier app.
 */
class LocalField(private val changed: (LocalField) -> Unit = {}) : TextTarget {
    var text = ""; private set
    var cursor = 0; private set
    private var composeStart = -1
    private var composeEnd = -1
    private var depth = 0

    /** Mayúscula sola al empezar y después de punto. */
    var capitals = true

    /** Qué hacer con Intro, y si es [held], mantenida; devuelve true si ha escrito un salto de línea. */
    var onEnter: (held: Boolean) -> Boolean = { false }

    fun set(text: String, cursor: Int = text.length) {
        this.text = text
        this.cursor = cursor.coerceIn(0, text.length)
        composeStart = -1
        notifyChange()
    }

    private fun notifyChange() { if (depth == 0) changed(this) }

    private fun replace(new: String): Int {
        val start = if (composeStart >= 0) composeStart else cursor
        val end = if (composeStart >= 0) composeEnd else cursor
        text = text.replaceRange(start, end, new)
        cursor = start + new.length
        return start
    }

    override fun commit(text: String) { replace(text); composeStart = -1; notifyChange() }
    override fun compose(text: String) { composeStart = replace(text); composeEnd = cursor; notifyChange() }
    override fun finishComposing() { composeStart = -1 }

    override fun recompose(length: Int): Boolean {
        if (cursor < length) return false
        composeStart = cursor - length
        composeEnd = cursor
        return true
    }

    override fun deleteBefore(length: Int) {
        val from = maxOf(0, cursor - length)
        text = text.removeRange(from, cursor)
        cursor = from
        composeStart = -1
        notifyChange()
    }

    override fun textBefore(length: Int) = text.substring(0, cursor).takeLast(length)
    override fun textAfter(length: Int) = text.substring(cursor).take(length)
    override fun hasSelection() = false

    override fun wantsCapital(): Boolean {
        if (!capitals) return false
        val before = text.substring(0, cursor)
        val last = before.trimEnd()
        return last.isEmpty() || (last.length < before.length && last.last() in ".!?…")
    }

    override fun enter() = onEnter(false)
    override fun holdEnter() = onEnter(true)
    override fun sendBackspace() = Unit

    override fun batch(block: () -> Unit) {
        depth++
        try { block() } finally { depth--; notifyChange() }
    }

    /** Mueve el cursor [by] caracteres visibles; false si no hay a dónde ir. */
    fun moveCursor(by: Int): Boolean {
        val from = cursor
        repeat(kotlin.math.abs(by)) {
            cursor += if (by < 0) -Graphemes.last(text.substring(0, cursor)) else Graphemes.first(text.substring(cursor))
        }
        // Quien escribe no se entera de que no se ha movido: su palabra sigue en curso.
        if (cursor == from) return false
        composeStart = -1
        notifyChange()
        return true
    }
}

/** Desvía lo que se escribe a otro campo sin que quien escribe se entere. */
class Route(var to: TextTarget) : TextTarget {
    override fun commit(text: String) = to.commit(text)
    override fun compose(text: String) = to.compose(text)
    override fun finishComposing() = to.finishComposing()
    override fun recompose(length: Int) = to.recompose(length)
    override fun deleteBefore(length: Int) = to.deleteBefore(length)
    override fun textBefore(length: Int) = to.textBefore(length)
    override fun textAfter(length: Int) = to.textAfter(length)
    override fun reread(length: Int) = to.reread(length)
    override fun ready() = to.ready()
    override fun hasSelection() = to.hasSelection()
    override fun select(length: Int) = to.select(length)
    override fun wantsCapital() = to.wantsCapital()
    override fun enter() = to.enter()
    override fun holdEnter() = to.holdEnter()
    override fun sendBackspace() = to.sendBackspace()
    override fun batch(block: () -> Unit) = to.batch(block)
}
