package io.github.ignaciopmon.meaculpa.ime

import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.inputmethod.EditorInfo
import io.github.ignaciopmon.meaculpa.core.LocalField
import io.github.ignaciopmon.meaculpa.core.TextTarget
import java.util.Locale

/**
 * Una traducción abierta: lo que se teclea entra por [field] y va saliendo en [app] como palabra en
 * curso. Con Intro queda escrito y se empieza otra frase.
 *
 * Se traduce de una en una: mientras llega una respuesta solo se recuerda lo último que se ha
 * tecleado, así que una respuesta vieja nunca puede pisar a otra más nueva.
 */
class Interpreter(
    private val app: TextTarget,
    private val translator: Translator,
    private val settings: Settings,
    /** Campo y cursor de la app: si algo de esto cambia, ya no se escribe donde se empezó. */
    private val place: () -> Any?,
    /** Ya cerrado, ha llegado la última traducción y ha cambiado el texto de la app. */
    private val onLate: () -> Unit = {},
) {
    interface Listener {
        /** Ha cambiado la frase, el estado o los idiomas. */
        fun onChange()
        /** El texto o el cursor de [field] han cambiado sin que nadie teclee. */
        fun onFieldMoved()
        /** Otro idioma de origen: puede que ya no valgan las sugerencias. */
        fun onLanguages()
        /** Tras [close], cuando ya está todo escrito. */
        fun onClosed()
    }

    sealed interface State {
        data object Checking : State
        data object Ready : State
        class Missing(val models: Set<String>) : State
        class Downloading(val models: Set<String>, val onlyWifi: Boolean) : State
        /** [models], si lo que ha fallado es la descarga. */
        class Failed(val trouble: Trouble, val models: Set<String>?) : State
    }

    var listener: Listener? = null
    val field = LocalField { edited() }.also { it.onEnter = ::enter }
    val from get() = settings.translateFrom
    val to get() = settings.translateTo
    val languages get() = translator.languages
    val network get() = translator.network
    var state: State = State.Checking
        private set

    /** Lo que se ve ahora en la app, provisional, y la frase de la que salió. */
    private var shown = ""
    private var shownFor = ""
    /** Lo que se ve está en otro idioma: hay que volver a traducirlo. */
    private var stale = false
    /** Frases ya terminadas que aún no se han traducido. */
    private val outbox = ArrayDeque<String>()
    private var busy = false
    /** Cambia con cada idioma y cada comienzo: las respuestas de antes ya no interesan. */
    private var epoch = 0
    private var failedOn: String? = null
    private var closing = false
    private var closed = false
    private val main = Handler(Looper.getMainLooper())
    private val giveUp = Runnable(::end)

    init { check() }

    // --- Lo que se teclea ---------------------------------------------------------------------------

    private fun edited() {
        // Al retocar la frase se vuelve a intentar lo que no salió.
        (state as? State.Failed)?.let { if (it.models == null && field.text != failedOn) state = State.Ready }
        pump()
        listener?.onChange()
    }

    private fun setField(text: String) {
        field.set(text)
        listener?.onFieldMoved()
    }

    fun clear() = setField("")

    fun moveTo(cursor: Int) {
        field.set(field.text, cursor)
        listener?.onFieldMoved()
    }

    /** La frase ya se ve entera en la app. */
    private val settled get() = !stale && field.text == shownFor

    private fun enter(held: Boolean): Boolean {
        val text = field.text
        when {
            // Sin nada que traducir, Intro es el de la app: enviar, buscar… Con frases a medio traducir, no: se
            // enviaría sin ellas.
            text.isBlank() -> if (outbox.isEmpty()) { if (held) app.holdEnter() else app.enter() }
            // Intro no baja nada: para eso está el botón.
            state != State.Ready -> if (state.let { it is State.Failed && it.models == null }) retry()
            else -> {
                if (settled && outbox.isEmpty()) settle() else outbox += text
                setField("")
            }
        }
        return false
    }

    /** Da por escrito lo que se ve. */
    private fun settle() {
        app.finishComposing()
        reset()
    }

    private fun reset() {
        shown = ""
        shownFor = ""
        stale = false
    }

    // --- Traducir ------------------------------------------------------------------------------------

    private fun pump() {
        if (closed) return
        if (outbox.isEmpty() && field.text.isBlank()) {
            draw("")
            reset()
        }
        if (busy || state != State.Ready) return
        if (outbox.isEmpty() && (settled || field.text.isBlank())) {
            if (closing) end()
            return
        }
        val text = outbox.firstOrNull() ?: field.text
        val mine = epoch
        busy = true
        translate(text) { translation ->
            if (mine != epoch) return@translate
            busy = false
            when {
                translation == null -> failed(text)
                outbox.firstOrNull() == text -> {
                    draw(translation)
                    outbox.removeFirst()
                    settle()
                }
                // Si se ha seguido tecleando sirve de adelanto, pero solo de esa misma frase.
                (outbox.firstOrNull() ?: field.text).startsWith(text) -> {
                    draw(translation)
                    shownFor = text
                    stale = false
                }
            }
            pump()
            listener?.onChange()
        }
    }

    private fun failed(text: String) {
        state = State.Failed(Trouble.OTHER, null)
        failedOn = text
        if (outbox.isNotEmpty()) {
            // Lo que se dio por terminado vuelve al campo, para que no se pierda.
            val back = (outbox + field.text).filter { it.isNotBlank() }.joinToString(" ")
            outbox.clear()
            failedOn = back
            setField(back)
        }
        if (closing) end()
    }

    private fun draw(translation: String) {
        if (shown.isEmpty() && translation.isNotEmpty()) lead = if (needsSpace(app.textBefore(1), translation)) " " else ""
        val next = if (translation.isEmpty()) "" else lead + translation
        if (next == shown) return
        if (next.isEmpty()) app.commit("") else app.compose(next)
        shown = next
    }

    /** Espacio que separa esta frase de lo que ya había escrito. */
    private var lead = ""

    private fun translate(text: String, then: (String?) -> Unit) {
        // Los emojis de los lados no son cosa del modelo, que puede comérselos.
        val head = text.takeWhile(::isPicture)
        val core = text.drop(head.length).trimEnd(::isPicture)
        val tail = text.drop(head.length + core.length)
        val target = to
        if (core.none { it.isLetterOrDigit() }) return then(text.trim())
        translator.translate(core, from, target) { then(it?.let { (head + polish(core, it, target).ifEmpty { core } + tail).trim() }) }
    }

    // --- Lo que hacen los demás -----------------------------------------------------------------------

    /**
     * Aviso de Android de dónde están el cursor y la palabra en curso. [foreign]: no lo esperábamos.
     */
    fun observe(foreign: Boolean, start: Int, end: Int, composingStart: Int, composingEnd: Int) {
        if (closed || shown.isEmpty()) return
        val away = when {
            // Lo provisional siempre deja el cursor justo detrás, aunque la app lo haya recortado.
            composingStart >= 0 -> start != end || end != composingEnd
            else -> foreign
        }
        // Hay apps que al reescribir su texto olvidan qué era provisional; si no se les recuerda,
        // lo siguiente saldría repetido.
        if (away) restart() else if (composingStart < 0) reattach()
    }

    /** Se va a escribir o a tocar en otro sitio de la app: lo que se ve queda escrito y se empieza otra frase. */
    fun restart() {
        if (shown.isEmpty()) return
        app.finishComposing()
        forget(keep = true)
    }

    /** Con [keep], lo que aún no estaba traducido se queda para la frase siguiente. */
    private fun forget(keep: Boolean = false) {
        val seen = shownFor
        reset()
        epoch++
        busy = false
        // Lo que se veía era la primera de las frases pendientes o, si no hay, la del campo.
        val done = outbox.removeFirstOrNull()
        val rest = if (keep) unseen(done ?: field.text, seen) else ""
        if (done == null) return setField(rest)
        if (rest.isNotEmpty()) outbox.addFirst(rest)
        pump()
    }

    /** Lo que [text] tiene de más respecto a [seen], sin partir la palabra que iba a medias. */
    private fun unseen(text: String, seen: String): String {
        var start = text.commonPrefixWith(seen).length
        if (start < text.length && text[start].isLetterOrDigit()) while (start > 0 && text[start - 1].isLetterOrDigit()) start--
        return text.substring(start).trim()
    }

    /**
     * La app ha reiniciado su campo. Si conserva la traducción se sigue con ella; si no, es que ha
     * enviado o vaciado el mensaje.
     */
    fun reattach() {
        if (shown.isEmpty()) return
        // Si no se puede volver a marcar como provisional, lo siguiente saldría detrás, repetido.
        if (app.reread(shown.length) != shown || !app.recompose(shown.length)) forget()
    }

    // --- Idiomas --------------------------------------------------------------------------------------

    /** Los últimos usados, el más reciente primero. */
    val recent: List<String>
        get() = (settings.translateRecent.split(' ') + listOf(to, from) + Settings.LANGUAGES).filter { it.isNotEmpty() }.distinct().take(RECENT)

    fun choose(source: Boolean, code: String) {
        if (code == if (source) from else to) return
        // Elegir el mismo en los dos lados es darles la vuelta.
        if (code == if (source) to else from) return swap()
        settings.translateRecent = (listOf(code) + (recent - code)).take(RECENT).joinToString(" ")
        speak(if (source) code else from, if (source) to else code)
    }

    fun swap() {
        // Lo traducido pasa a ser lo que hay que traducir.
        speak(to, from, shown.trim().takeIf { it.isNotEmpty() && settled && outbox.isEmpty() })
    }

    private fun speak(from: String, to: String, phrase: String? = null) {
        settings.translateFrom = from
        settings.translateTo = to
        stale = true
        state = State.Checking
        if (phrase != null) setField(phrase)
        check()
        listener?.onLanguages()
    }

    private fun check() {
        val mine = ++epoch
        busy = false
        state = State.Checking
        translator.missing(setOf(from, to)) { models ->
            if (mine != epoch || closed) return@missing
            when {
                models == null -> state = State.Failed(Trouble.OTHER, emptySet())
                models.isEmpty() -> state = State.Ready
                translator.isDownloading(models) -> return@missing fetch(models, models.any { it in patient })
                else -> state = State.Missing(models)
            }
            if (state == State.Ready) pump() else if (closing) end()
            listener?.onChange()
        }
        listener?.onChange()
    }

    /** Los idiomas que aún no están en el móvil. */
    fun absent(then: (Set<String>) -> Unit) = translator.missing(languages.map { it.code }.toSet()) { then(it.orEmpty()) }

    /** Lo que hay que bajar, en megas. */
    fun size(models: Set<String>) = translator.size(models)
    fun progress() = translator.progress()

    fun download(onlyWifi: Boolean) {
        fetch((state as? State.Missing ?: return).models, onlyWifi)
    }

    private fun fetch(models: Set<String>, onlyWifi: Boolean) {
        val waiting = State.Downloading(models, onlyWifi)
        state = waiting
        if (onlyWifi) patient += models else patient -= models
        listener?.onChange()
        translator.download(models, onlyWifi) { trouble ->
            if (state !== waiting || closed) return@download
            if (trouble == null) return@download check()
            state = State.Failed(trouble, models)
            listener?.onChange()
        }
    }

    fun cancel() {
        val models = (state as? State.Downloading)?.models ?: return
        state = State.Missing(models)
        translator.cancel(models)
        listener?.onChange()
    }

    /** Otra vez, tras un fallo. */
    fun retry() {
        val models = (state as? State.Missing)?.models ?: (state as? State.Failed ?: return).models
        when {
            models == null -> { state = State.Ready; pump() }
            models.isEmpty() -> return check()
            network == Network.NONE -> state = State.Failed(Trouble.NETWORK, models)
            // Con datos móviles se vuelve a preguntar.
            network == Network.METERED -> state = State.Missing(models)
            else -> return fetch(models, false)
        }
        listener?.onChange()
    }

    // --- Cerrar --------------------------------------------------------------------------------------

    /** Cierra en cuanto esté traducido lo último que se ha tecleado: un instante. */
    fun close() {
        if (closing) return end()
        closing = true
        when (state) {
            State.Ready -> pump()
            State.Checking -> Unit
            else -> return end()
        }
        if (!closed) main.postDelayed(giveUp, PATIENCE)
    }

    private fun end() {
        if (closed) return
        finish()
        listener?.onClosed()
        listener = null
    }

    /**
     * Cierra ya, porque el teclado se va. Todo lo tecleado queda en la app, sin traducir si no hay
     * otra cosa; la traducción que esté en camino lo sustituirá si nadie toca nada antes. Sin [write]
     * no se toca la app: es que ya está en otro campo.
     */
    fun finish(write: Boolean = true) {
        if (closed) return
        closed = true
        epoch++
        main.removeCallbacks(giveUp)
        if (!write) return translator.rest()
        // Un espacio de más al final no cambia la traducción.
        val draft = listOf(field.text).filter { it.isNotBlank() && (outbox.isNotEmpty() || it.trim() != shownFor.trim()) }
        val pending = outbox + draft
        val coming = state == State.Ready && pending.isNotEmpty()
        var written = if (coming || pending.isEmpty()) shown else ""
        if (written == shown) app.finishComposing() else app.commit(written)
        for (text in if (written.isEmpty()) pending else if (outbox.isEmpty()) emptyList() else outbox.drop(1) + draft) {
            val raw = (if (needsSpace(app.textBefore(1), text)) " " else "") + text.trim()
            app.commit(raw)
            written += raw
        }
        if (coming) replaceLater(written, pending, emptyList(), place()) else translator.rest()
    }

    private fun replaceLater(written: String, phrases: List<String>, done: List<String?>, here: Any?) {
        if (done.size < phrases.size) return translate(phrases[done.size]) { replaceLater(written, phrases, done + it, here) }
        translator.rest()
        // Sin ninguna traducción vuelve lo tecleado: lo que se ve puede ser solo el adelanto de un trozo.
        if (place() != here || app.reread(written.length) != written || !app.recompose(written.length)) return
        app.commit(written.takeWhile { it == ' ' } + phrases.mapIndexed { i, raw -> done[i] ?: raw.trim() }.joinToString(" "))
        onLate()
    }

    companion object {
        private const val RECENT = 3
        /** Lo que se espera a la última traducción antes de cerrar de todos modos. */
        private const val PATIENCE = 2_500L
        /** Idiomas que se pidió bajar solo con wifi: al volver a abrir el traductor siguen esperándolo. */
        private val patient = HashSet<String>()

        /** Texto normal: ni contraseñas ni números, fechas o teléfonos. */
        fun allows(info: EditorInfo) = !EditorTarget.isPassword(info) &&
            (info.inputType and InputType.TYPE_MASK_CLASS).let { it == InputType.TYPE_CLASS_TEXT || it == InputType.TYPE_NULL }

        /** El chino, el japonés y el tailandés no separan con espacios. */
        private fun spaced(c: Char) = when (Character.UnicodeScript.of(c.code)) {
            Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.THAI -> false
            else -> true
        }

        /** Espacios y trozos de emoji. */
        private fun isPicture(c: Char) = c.isWhitespace() || c.isSurrogate() || c in "\u200D\uFE0F\u20E3" ||
            Character.getType(c) == Character.OTHER_SYMBOL.toInt()

        fun needsSpace(before: String, text: String): Boolean {
            val left = before.lastOrNull() ?: return false
            val right = text.firstOrNull() ?: return false
            return (left.isLetterOrDigit() || left in ".,;:!?…)»”") && (right.isLetterOrDigit() || right in "¿¡(«“") && spaced(left) && spaced(right)
        }

        /** Deja la mayúscula del principio y el punto del final como en [source]. */
        fun polish(source: String, translation: String, language: String): String {
            var text = translation.trim()
            if (text.isEmpty()) return text
            val locale = Locale.forLanguageTag(language)
            val first = source.firstOrNull { it.isLetterOrDigit() } ?: return text
            val at = text.indexOfFirst { it.isLetterOrDigit() }
            if (at >= 0) {
                val rest = text.substring(at + 1)
                val word = text.substring(at).takeWhile { it.isLetterOrDigit() }
                if (first.isUpperCase() && text[at].isLowerCase()) text = text.substring(0, at) + text[at].titlecase(locale) + rest
                // En alemán los nombres van con mayúscula, y en inglés, el «I»; las siglas también se dejan.
                else if (first.isLowerCase() && language != "de" && word.length > 1 && word.drop(1).none { it.isUpperCase() }) {
                    text = text.substring(0, at) + text[at].lowercase(locale) + rest
                }
            }
            val stop = source.last()
            if (stop !in STOPS && text.last() in ".。") {
                // Un punto que nadie ha puesto; los suspensivos y las abreviaturas («p.m.») se quedan.
                val bare = text.dropLast(1)
                if (!bare.endsWith('.') && '.' !in bare.takeLastWhile { !it.isWhitespace() }) text = bare
            } else if (stop in ".!?" && text.last().let { it.isLetterOrDigit() }) {
                text += when {
                    stop == '.' && language in setOf("zh", "ja") -> "。"
                    stop == '?' && language in setOf("ar", "fa", "ur") -> "؟"
                    stop == '?' && language == "el" -> ";"
                    else -> stop.toString()
                }
            }
            return text
        }

        private const val STOPS = ".!?…"
    }
}
