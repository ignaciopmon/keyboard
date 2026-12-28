package io.github.ignaciopmon.meaculpa.ime

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Trace
import android.text.InputType
import android.text.TextUtils
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import io.github.ignaciopmon.meaculpa.core.Graphemes
import io.github.ignaciopmon.meaculpa.core.TextTarget
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * El campo de la app a través de su InputConnection.
 *
 * Android avisa de cada movimiento del cursor, también de los que provocamos nosotros y con
 * retraso. Para distinguir los ajenos se apunta dónde debería quedar el cursor tras cada cambio.
 *
 * Escribir en la app es dejarle un recado; leer de ella, esperar a que conteste, y puede estar ocupada. Por
 * eso se lee de una copia, que se comprueba después, sin prisa y desde otro hilo. Si la app cambia lo que se
 * escribe (lo recorta, lo pone en mayúsculas…) se corrige la copia, y si insiste, se le pregunta siempre.
 */
class EditorTarget(
    private val connection: () -> InputConnection?,
    private val sendKey: (Int) -> Unit,
    private val enterMode: () -> EnterMode = { EnterMode.APP },
) : TextTarget {
    private var info: EditorInfo? = null
    private var cursor = -1
    private var selectionEnd = -1
    private var composeStart = -1
    /** Un sitio donde se ha dejado el cursor: principio y final de lo seleccionado (iguales si es solo el cursor), cuándo y en qué [batch], o 0. */
    private class Spot(val start: Int, val end: Int, val time: Long, val batch: Int) {
        fun at(start: Int, end: Int) = this.start == start && this.end == end
    }

    /**
     * Los avisos que faltan por llegar. Una app parada unos segundos los suelta luego todos de golpe, y uno que no
     * se reconociera parecería un toque en otro sitio: se guardan todos, no solo los últimos.
     */
    private val expected = ArrayDeque<Spot>()
    private var batches = 0
    private var depth = 0

    val position get() = cursor

    private val copy = TextCopy()
    private val main = Handler(Looper.getMainLooper())
    /** Dónde se comprueba la copia: leer del campo se puede desde cualquier hilo. */
    internal var background: Executor = CHECKER
    /** Cambia con cada cosa que se escribe o se mueve: una lectura de antes ya no dice nada. */
    private var edits = 0
    /** La copia se ha leído a [readAt] y desde entonces no se ha tocado nada. */
    private var sure = false
    private var readAt = 0L
    /** Se ha preguntado sin esperar: hasta que conteste no se sabe qué hay escrito. */
    private var awaiting = false
    /** Lo último que se supo de si toca mayúscula. */
    private var capital = false
    /** Veces que la app ha cambiado por su cuenta lo que se acababa de escribir. */
    private var surprises = 0
    private val honest get() = surprises < SURPRISES
    /** Se ha visto que la app deja lo escrito como se escribe. Hasta entonces se mira tras cada letra, sin esperar a la pausa. */
    private var proven = false
    private var written = false

    /** Ya se sabe qué hay escrito, sin que nadie lo haya preguntado; con true, no era lo que se creía. */
    var onNews: (Boolean) -> Unit = {}

    private val check = Runnable {
        val app = connection() ?: return@Runnable
        if (!honest) return@Runnable
        val now = edits
        background.execute {
            val read = runCatching { read(app) }.getOrNull()
            main.post {
                if (now != edits) return@post
                awaiting = false
                val known = copy.known
                if (read == null) return@post
                val wrong = learn(read)
                if (wrong || !known) onNews(wrong)
            }
        }
    }

    /** Algo ha cambiado: lo que hay se comprueba cuando se deje de escribir. */
    private fun touched(later: Long = PAUSE) {
        edits++
        sure = false
        awaiting = false
        main.removeCallbacks(check)
        if (honest) main.postDelayed(check, later)
    }

    /** La app va a cambiar el texto a su manera: hasta que se vea cómo queda, lo que se sabía no vale. */
    fun doubt() {
        copy.forget()
        touched(0)
        awaiting = honest
    }

    private fun read(app: InputConnection): Pair<String, String>? {
        val ahead = app.getTextBeforeCursor(TextCopy.AHEAD, 0) ?: return null
        val behind = app.getTextAfterCursor(TextCopy.BEHIND, 0) ?: return null
        return ahead.toString() to behind.toString()
    }

    /** Devuelve true si la app había cambiado lo escrito. */
    private fun learn(read: Pair<String, String>): Boolean {
        val wrong = copy.known && !copy.matches(read.first)
        // Si desde la última lectura no se ha escrito nada, el cambio es otra cosa: un envío, un borrador que se carga…
        if (wrong && !sure) surprises++
        if (copy.known && written) proven = !wrong
        written = false
        copy.fill(read.first, read.second, hasSelection())
        sure = true
        readAt = SystemClock.uptimeMillis()
        return wrong
    }

    /** Pregunta a la app y espera a que conteste. */
    private fun ask(): Boolean {
        Trace.beginSection("MC esperar a la app")
        val read = connection()?.let(::read)
        Trace.endSection()
        // Si había una lectura en camino, es más vieja que esta.
        edits++
        awaiting = false
        if (read != null) learn(read) else copy.forget()
        return read != null
    }

    /**
     * Empieza a escribir en otro campo. Al esconder y volver a mostrar el teclado, o al girar el
     * móvil, Android repite el mismo [info] con la posición de cuando se abrió: ahí no se toca nada.
     */
    fun attach(info: EditorInfo) {
        if (info === this.info) return touched(0)
        this.info = info
        cursor = info.initialSelStart
        selectionEnd = info.initialSelEnd
        composeStart = -1
        expected.clear()
        // Quien se declara así (un terminal, un juego) se lleva lo que se escribe y no guarda nada que copiar.
        surprises = if (info.inputType == InputType.TYPE_NULL) SURPRISES else 0
        proven = false
        written = false
        val told = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) info.getInitialTextBeforeCursor(TextCopy.AHEAD, 0) else null
        if (told != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val whole = told.length < TextCopy.AHEAD && told.length == minOf(cursor, selectionEnd)
            copy.open(told.toString(), whole, info.getInitialTextAfterCursor(TextCopy.BEHIND, 0)?.toString().orEmpty(), hasSelection())
            touched()
        } else {
            copy.settle()
            doubt()
            capital = info.initialCapsMode != 0
        }
    }

    /** Devuelve true si el cursor lo ha movido otro. */
    fun observe(oldStart: Int, oldEnd: Int, start: Int, end: Int): Boolean {
        // Solo ha cambiado qué palabra está en curso, y aún faltan avisos nuestros por llegar.
        if (oldStart == start && oldEnd == end && expected.isNotEmpty()) {
            // O el cursor ha ido y vuelto de una vez, al cambiar «cassa» por «casa» y poner el espacio. Por donde ha
            // pasado entre medias no avisará nadie: si luego está ahí, es que lo han tocado.
            val batch = expected.takeWhile { it.batch > 0 && it.batch == expected.first().batch }
            if (batch.lastOrNull()?.at(start, end) == true) repeat(batch.size) { expected.removeFirst() }
            return false
        }
        val i = expected.indexOfFirst { it.at(start, end) }
        if (i >= 0) {
            repeat(i + 1) { expected.removeFirst() }
            return false
        }
        if (start == cursor && end == selectionEnd) return false
        expected.clear()
        cursor = start
        selectionEnd = end
        composeStart = -1
        // Quien ha movido el cursor puede haber cambiado también el texto.
        copy.settle()
        copy.forget()
        edits++
        awaiting = false
        main.removeCallbacks(check)
        return true
    }

    private fun moved(to: Int, end: Int = to) {
        cursor = if (to < 0) -1 else to
        selectionEnd = if (to < 0) -1 else end
        if (cursor < 0) return
        val now = SystemClock.uptimeMillis()
        // Hay apps que no avisan de lo que se escribe: esperarlo para siempre taparía un toque de verdad.
        while (expected.isNotEmpty() && now - expected.first().time > LATE) expected.removeFirst()
        if (expected.lastOrNull()?.at(cursor, selectionEnd) != true) expected += Spot(cursor, selectionEnd, now, if (depth > 0) batches else 0)
    }

    private val start get() = if (composeStart >= 0) composeStart else cursor

    override fun commit(text: String) {
        val from = start
        wrote(text, open = false, connection()?.commitText(text, 1) == true)
        composeStart = -1
        moved(if (from < 0) -1 else from + text.length)
    }

    override fun compose(text: String) {
        val from = start
        wrote(text, open = true, connection()?.setComposingText(text, 1) == true)
        composeStart = from
        moved(if (from < 0) -1 else from + text.length)
    }

    private fun wrote(text: String, open: Boolean, done: Boolean) {
        copy.write(text, open)
        if (!done) copy.forget()
        if (text.isNotEmpty()) written = true
        touched(if (proven) PAUSE else 0)
    }

    override fun finishComposing() {
        connection()?.finishComposingText()
        copy.settle()
        composeStart = -1
    }

    override fun recompose(length: Int): Boolean {
        if (cursor < length) return false
        val done = connection()?.setComposingRegion(cursor - length, cursor) ?: false
        if (done) {
            composeStart = cursor - length
            copy.reopen(length)
            // Lo siguiente que se escriba sustituirá a esas letras: cuanto antes se compruebe que son esas, mejor.
            if (!sure) touched(0)
        }
        return done
    }

    override fun deleteBefore(length: Int) {
        copy.erase(length)
        if (connection()?.deleteSurroundingText(length, 0) != true) copy.forget()
        touched()
        moved(if (cursor < 0) -1 else maxOf(0, cursor - length))
    }

    override fun textBefore(length: Int): String {
        if (!honest) return connection()?.getTextBeforeCursor(length, 0)?.toString().orEmpty()
        return copy.ahead(length) ?: if (ask()) copy.ahead(length).orEmpty() else ""
    }

    override fun textAfter(length: Int): String {
        if (!honest) return connection()?.getTextAfterCursor(length, 0)?.toString().orEmpty()
        return copy.behind(length) ?: if (ask()) copy.behind(length).orEmpty() else ""
    }

    override fun reread(length: Int): String {
        if (honest && !(copy.known && sure && SystemClock.uptimeMillis() - readAt < FRESH) && !ask()) return ""
        return textBefore(length)
    }

    override fun ready() = !awaiting

    override fun hasSelection() = cursor != selectionEnd

    override fun select(length: Int): Boolean {
        val end = maxOf(cursor, selectionEnd)
        if (cursor < 0 || end < length || connection()?.setSelection(end - length, end) != true) return false
        copy.choose(length)
        touched()
        composeStart = -1
        moved(end - length, end)
        return true
    }

    override fun wantsCapital(): Boolean {
        val type = info?.inputType ?: return false
        if (type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        if (type and CAPITALS == 0 || !honest) {
            capital = type and CAPITALS != 0 && (connection()?.getCursorCapsMode(type) ?: 0) != 0
        } else if (copy.known || !awaiting && ask()) {
            capital = copy.caps(type) != 0
        } else if (!awaiting) {
            // No sabe decir qué hay escrito, pero puede que esto sí.
            capital = (connection()?.getCursorCapsMode(type) ?: 0) != 0
        }
        return capital
    }

    override fun enter() = EnterKey(info, enterMode()).let { perform(it.tap) }
    override fun holdEnter() = EnterKey(info, enterMode()).let { perform(it.hold ?: it.tap) }

    private fun perform(way: EnterKey.Way): Boolean {
        when (way) {
            EnterKey.Way.ACTION -> connection()?.performEditorAction(
                info?.takeIf { it.actionLabel != null }?.actionId ?: ((info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION),
            )
            EnterKey.Way.TEXT -> { commit("\n"); return true }
            EnterKey.Way.KEY, EnterKey.Way.SHIFTED -> if (pressEnter(way == EnterKey.Way.SHIFTED)) return true
        }
        doubt()
        // Enviado, el campo suele quedar vacío. Si no se apunta ya, el aviso llega cuando se teclea lo siguiente,
        // parece un movimiento ajeno y lo revuelve.
        if (ask() && copy.empty && maxOf(cursor, selectionEnd) > 0) moved(0)
        return false
    }

    /**
     * La tecla de verdad: según la app, salta de línea, envía o no hace nada. Devuelve true si se ve el salto. Lo que
     * ha hecho solo lo sabe la app: aquí no vale la copia.
     */
    private fun pressEnter(shifted: Boolean): Boolean {
        val ic = connection() ?: return false
        fun seen(length: Int) = ic.getTextBeforeCursor(length, 0)?.toString().orEmpty()
        val old = seen(REACH)
        if (shifted) ic.pressShifted(KeyEvent.KEYCODE_ENTER) else ic.press(KeyEvent.KEYCODE_ENTER)
        // A un campo normal las teclas le llegan por otra cola: cuando contesta a la primera pregunta las tiene
        // pendientes, y cuando contesta a la segunda ya les ha hecho caso.
        seen(1)
        if (seen(REACH) != (old + "\n").takeLast(REACH)) return false
        composeStart = -1
        copy.settle()
        copy.write("\n", open = false)
        touched()
        moved(if (cursor < 0) -1 else minOf(cursor, selectionEnd) + 1)
        return true
    }

    override fun sendBackspace() {
        sendKey(KeyEvent.KEYCODE_DEL)
        // Sin nada que borrar, lo normal es que la app no haga nada: se mira luego.
        if (copy.empty && !hasSelection()) touched() else doubt()
    }

    override fun batch(block: () -> Unit) {
        val ic = connection()
        ic?.beginBatchEdit()
        if (depth++ == 0) batches++
        try { block() } finally { depth--; ic?.endBatchEdit() }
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
        copy.move(if (by < 0) -room else room)
        if (connection()?.setSelection(to, to) != true) copy.forget()
        touched()
        moved(to)
        composeStart = -1
        return true
    }

    companion object {
        private const val REACH = 96
        /** Lo que se espera sin que se escriba nada para comprobar la copia. */
        private const val PAUSE = 300L
        /** Lo más que se espera el aviso de un cambio propio. Una app parada más tiempo la cierra Android. */
        private const val LATE = 15_000L
        /** Lo que dura una lectura antes de borrar o cambiar lo que ya estaba escrito. */
        private const val FRESH = 1000L
        /** Una vez puede ser casualidad; a la segunda, es que la app escribe a su manera. */
        private const val SURPRISES = 2
        private const val CAPITALS = TextUtils.CAP_MODE_CHARACTERS or TextUtils.CAP_MODE_WORDS or TextUtils.CAP_MODE_SENTENCES
        private val CHECKER = Executors.newSingleThreadExecutor { Thread(it, "mea-culpa-campo").apply { isDaemon = true } }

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
