package io.github.ignaciopmon.meaculpa.ime

import android.text.TextUtils

/**
 * Lo que hay escrito alrededor del cursor, según lo último que se leyó de la app y lo que se ha escrito desde
 * entonces. Preguntárselo a la app en cada tecla es esperar a que acabe lo que tenga entre manos.
 */
internal class TextCopy {
    private val before = StringBuilder()
    private val after = StringBuilder()
    /** No hay más texto que ese por delante, o por detrás. */
    private var first = false
    private var last = false
    /** Cuánto de lo que hay delante es la palabra en curso. */
    var composing = 0
        private set
    var known = false
        private set

    /** Lo seleccionado, que no está ni delante ni detrás; null si no se sabe qué es. */
    private var chosen: String? = ""

    /** Lo que se sabía ya no vale. */
    fun forget() { known = false }

    /** Lo recién leído, habiendo pedido [AHEAD] y [BEHIND] letras; con [selected], entre medias hay algo seleccionado. */
    fun fill(ahead: String, behind: String, selected: Boolean) {
        val settled = (before.length - composing).coerceAtLeast(0)
        // Si la app ha cambiado la palabra en curso, sigue siendo todo lo que hay detrás de lo que ya había.
        if (known && !ahead.endsWith(before.substring(settled), ignoreCase = true)) composing = ahead.length - settled
        composing = composing.coerceIn(0, ahead.length)
        set(ahead, ahead.length < AHEAD, behind, selected)
    }

    /** Lo que la app cuenta al abrir el campo, que puede ser solo un trozo: [whole], si no falta nada por delante. */
    fun open(ahead: String, whole: Boolean, behind: String, selected: Boolean) {
        composing = 0
        set(ahead, whole, behind, selected)
    }

    private fun set(ahead: String, first: Boolean, behind: String, selected: Boolean) {
        before.setLength(0); before.append(ahead)
        after.setLength(0); after.append(behind)
        chosen = if (selected) null else ""
        this.first = first
        last = behind.length < BEHIND
        known = true
    }

    /** ¿Es [ahead] lo que se creía? Hay apps que solo enseñan un trozo, o el párrafo del cursor. */
    fun matches(ahead: String): Boolean {
        val n = minOf(ahead.length, before.length)
        for (i in 1..n) if (!same(ahead[ahead.length - i], before[before.length - i])) return false
        return if (ahead.length > n) !first else n > 0 || before.isEmpty() || before.last() == '\n'
    }

    /** En las webs, el espacio del final suele ser de los que no se parten. */
    private fun same(a: Char, b: Char) = a == b || (a == NBSP || a == ' ') && (b == NBSP || b == ' ')

    /** Las [length] letras de delante; null si no se saben. */
    fun ahead(length: Int): String? = if (known && (first || before.length >= length)) before.takeLast(length).toString() else null

    fun behind(length: Int): String? = if (known && (last || after.length >= length)) after.take(length).toString() else null

    /** Mayúsculas que tocan en el cursor, con las mismas cuentas que hacen las apps. */
    fun caps(type: Int) = TextUtils.getCapsMode(before, before.length, type)

    /** No hay nada delante del cursor. */
    val empty get() = known && first && before.isEmpty()

    // --- Lo que escribe el teclado ------------------------------------------------------------------

    /** Se escribe [text] en lugar de la palabra en curso o de lo seleccionado; con [open], pasa a ser la palabra en curso. */
    fun write(text: String, open: Boolean) {
        if (composing > before.length) forget()
        if (known) {
            before.setLength(before.length - composing)
            before.append(text)
            if (before.length > 2 * AHEAD) { before.delete(0, before.length - AHEAD); first = false }
        }
        chosen = ""
        composing = if (open) text.length else 0
    }

    fun settle() { composing = 0 }

    fun reopen(length: Int) {
        if (length > before.length) forget()
        composing = length
    }

    /** Pasan a estar seleccionadas las [length] últimas letras, contando las que ya lo estuvieran. */
    fun choose(length: Int) {
        composing = 0
        val all = before.append(chosen ?: return forget())
        if (length > all.length) return forget()
        chosen = all.substring(all.length - length)
        all.setLength(all.length - length)
    }

    fun erase(length: Int) {
        // Con una palabra en curso, Android borra lo que hay delante de ella.
        if (composing > 0) return forget()
        if (length > before.length && !first) return forget()
        before.setLength((before.length - length).coerceAtLeast(0))
    }

    /** El cursor avanza [by] letras, o retrocede si es negativo. */
    fun move(by: Int) {
        composing = 0
        if (chosen != "") { chosen = ""; return forget() }
        if (by < 0) {
            if (-by > before.length) return forget()
            after.insert(0, before.substring(before.length + by))
            before.setLength(before.length + by)
            if (after.length > 2 * AHEAD) { after.setLength(AHEAD); last = false }
        } else {
            if (by > after.length) return forget()
            before.append(after, 0, by)
            after.delete(0, by)
        }
    }

    companion object {
        /** Lo que se lee de una vez: de sobra para las 400 letras que se pueden borrar de una pasada. */
        const val AHEAD = 1024
        /** Android, al abrir un campo con mucho texto, no da más de 204 letras de detrás. */
        const val BEHIND = 200
        private const val NBSP = '\u00A0'
    }
}
