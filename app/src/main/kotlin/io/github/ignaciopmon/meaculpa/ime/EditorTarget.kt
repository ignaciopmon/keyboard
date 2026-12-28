package io.github.ignaciopmon.meaculpa.ime

import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import io.github.ignaciopmon.meaculpa.core.Graphemes
import io.github.ignaciopmon.meaculpa.core.TextTarget

/**
 * El campo de la app a través de su InputConnection.
 *
 * Android avisa de cada movimiento del cursor, también de los que provocamos nosotros y con
 * retraso. Para distinguir los ajenos se apunta dónde debería quedar el cursor tras cada cambio.
 */
class EditorTarget(
    private val connection: () -> InputConnection?,
    private val sendKey: (Int) -> Unit,
) : TextTarget {
    private var info: EditorInfo? = null
    private var cursor = -1
    private var selectionEnd = -1
    private var composeStart = -1
    private val expected = ArrayDeque<Int>()
    /** Principios de lo que se ha ido seleccionando hacia atrás desde [sweptEnd] y aún no ha avisado Android. */
    private val swept = ArrayDeque<Int>()
    private var sweptEnd = -1

    val position get() = cursor

    /**
     * Empieza a escribir en otro campo. Al esconder y volver a mostrar el teclado, o al girar el
     * móvil, Android repite el mismo [info] con la posición de cuando se abrió: ahí no se toca nada.
     */
    fun attach(info: EditorInfo) {
        if (info === this.info) return
        this.info = info
        cursor = info.initialSelStart
        selectionEnd = info.initialSelEnd
        composeStart = -1
        expected.clear()
        swept.clear()
    }

    /** Devuelve true si el cursor lo ha movido otro. */
    fun observe(oldStart: Int, oldEnd: Int, start: Int, end: Int): Boolean {
        // Solo ha cambiado qué palabra está en curso, y aún faltan avisos nuestros por llegar.
        if (oldStart == start && oldEnd == end && expected.isNotEmpty()) return false
        if (start == end) {
            val i = expected.indexOf(start)
            if (i >= 0) {
                repeat(i + 1) { expected.removeFirst() }
                return false
            }
            if (start == cursor && selectionEnd == cursor) return false
        } else if (end == sweptEnd && start in swept) {
            while (swept.removeFirst() != start) Unit
            return false
        } else if (start == cursor && end == selectionEnd) {
            return false
        }
        expected.clear()
        swept.clear()
        cursor = start
        selectionEnd = end
        composeStart = -1
        return true
    }

    private fun moved(to: Int) {
        // Con algo seleccionado de por medio, Android avisa otra vez aunque se vuelva al mismo sitio.
        val again = hasSelection()
        cursor = if (to < 0) -1 else to
        selectionEnd = cursor
        if (cursor < 0) return
        if (again || expected.lastOrNull() != cursor) expected += cursor
        if (expected.size > 24) expected.removeFirst()
    }

    private val start get() = if (composeStart >= 0) composeStart else cursor

    override fun commit(text: String) {
        val from = start
        connection()?.commitText(text, 1)
        composeStart = -1
        moved(if (from < 0) -1 else from + text.length)
    }

    override fun compose(text: String) {
        val from = start
        connection()?.setComposingText(text, 1)
        composeStart = from
        moved(if (from < 0) -1 else from + text.length)
    }

    override fun finishComposing() {
        connection()?.finishComposingText()
        composeStart = -1
    }

    override fun recompose(length: Int): Boolean {
        if (cursor < length) return false
        val done = connection()?.setComposingRegion(cursor - length, cursor) ?: false
        if (done) composeStart = cursor - length
        return done
    }

    override fun deleteBefore(length: Int) {
        connection()?.deleteSurroundingText(length, 0)
        moved(if (cursor < 0) -1 else maxOf(0, cursor - length))
    }

    override fun textBefore(length: Int): String = connection()?.getTextBeforeCursor(length, 0)?.toString().orEmpty()
    override fun textAfter(length: Int): String = connection()?.getTextAfterCursor(length, 0)?.toString().orEmpty()
    override fun hasSelection() = cursor != selectionEnd

    override fun select(length: Int): Boolean {
        val end = maxOf(cursor, selectionEnd)
        if (cursor < 0 || end < length || connection()?.setSelection(end - length, end) != true) return false
        composeStart = -1
        if (length == 0) {
            moved(end)
            return true
        }
        cursor = end - length
        selectionEnd = end
        if (sweptEnd != end) swept.clear()
        sweptEnd = end
        swept += cursor
        return true
    }

    override fun wantsCapital(): Boolean {
        val type = info?.inputType ?: return false
        if (type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        return (connection()?.getCursorCapsMode(type) ?: 0) != 0
    }

    override fun enter(): Boolean {
        val action = action(info)
        if (action == EnterAction.NEW_LINE) {
            if (info?.inputType == InputType.TYPE_NULL) sendKey(KeyEvent.KEYCODE_ENTER) else commit("\n")
            return true
        }
        val id = info?.takeIf { it.actionLabel != null }?.actionId
            ?: ((info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION)
        connection()?.performEditorAction(id)
        return false
    }

    override fun sendBackspace() = sendKey(KeyEvent.KEYCODE_DEL)

    override fun batch(block: () -> Unit) {
        val ic = connection()
        ic?.beginBatchEdit()
        try { block() } finally { ic?.endBatchEdit() }
    }

    /** Mueve el cursor [by] caracteres de los que se ven: un emoji se salta entero. */
    fun moveCursor(by: Int): Boolean {
        if (cursor < 0) return false
        var text = if (by < 0) textBefore(REACH) else textAfter(REACH)
        var room = 0
        repeat(kotlin.math.abs(by)) {
            val n = if (by < 0) Graphemes.last(text) else Graphemes.first(text)
            text = if (by < 0) text.dropLast(n) else text.drop(n)
            room += n
        }
        // Con texto seleccionado se sale por el lado hacia el que se mueve.
        if (room == 0 && !hasSelection()) return false
        val to = if (by < 0) minOf(cursor, selectionEnd) - room else maxOf(cursor, selectionEnd) + room
        connection()?.setSelection(to, to)
        moved(to)
        composeStart = -1
        return true
    }

    companion object {
        private const val REACH = 96

        fun action(info: EditorInfo?): EnterAction {
            val options = info?.imeOptions ?: return EnterAction.NEW_LINE
            if (options and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return EnterAction.NEW_LINE
            return when (options and EditorInfo.IME_MASK_ACTION) {
                EditorInfo.IME_ACTION_GO -> EnterAction.GO
                EditorInfo.IME_ACTION_NEXT -> EnterAction.NEXT
                EditorInfo.IME_ACTION_SEARCH -> EnterAction.SEARCH
                EditorInfo.IME_ACTION_SEND -> EnterAction.SEND
                EditorInfo.IME_ACTION_DONE -> EnterAction.DONE
                else -> if (info.actionLabel != null) EnterAction.GO else EnterAction.NEW_LINE
            }
        }

        fun isPassword(info: EditorInfo): Boolean {
            val variation = info.inputType and InputType.TYPE_MASK_VARIATION
            return when (info.inputType and InputType.TYPE_MASK_CLASS) {
                InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
                else -> false
            }
        }

        fun isIncognito(info: EditorInfo) =
            info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0
    }
}
