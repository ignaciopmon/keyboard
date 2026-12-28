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
    /** Selecciona las [length] letras anteriores al cursor, que se queda detrás; false si el campo no sabe enseñarlo. */
    fun select(length: Int): Boolean = false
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
    val predict: Boolean = true,
    val glide: Boolean = true,
)

interface InputListener {
    fun onSuggestions(suggestions: Suggestions)
    /** El modelo ha aprendido; [blames] son las erratas que el teclado asume. */
    fun onLearned(blames: List<Blame>)
    /** Ha terminado una palabra y la ha dejado tal como la escribió. */
    fun onWordKept(word: String)
    /** Palabra terminada, corregida o no, detrás de [before]. */
    fun onWordDone(word: String, before: Before)
    /** Ha deshecho una corrección ([offered]) y ha dejado [word] como estaba. */
    fun onCorrectionRejected(word: String, offered: String)
    /** Ha dado por buena una corrección. */
    fun onCorrectionKept(typed: String, applied: String) = Unit
    /** Lo tecleado como [typed] era [meant]; con [sure], lo ha cambiado a mano una vez terminada la palabra. */
    fun onFixed(typed: String, meant: String, sure: Boolean) = Unit
    /** Ha dado por buena [word] para el trazo [trail]. */
    fun onGlided(word: String, trail: Trail) = Unit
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

    /** Lo que hay escrito antes de la palabra en curso. */
    private var before = Before.NOTHING
    /** Se está escribiendo seguido: tiene sentido proponer la palabra siguiente. */
    private var flowing = false
    /** Últimas correcciones hechas solas, por si se cambian a mano más tarde. */
    private val recent = ArrayDeque<Correction>()
    /** La última corrección, mientras se pueda deshacer. */
    private var pending: Correction? = null
    /** Palabra ya terminada que se ha vuelto a abrir: si acaba en otra, la buena es la nueva. */
    private var reopened: String? = null
    /** La palabra anterior tal como se tecleó, si detrás solo hay un espacio, por si era media palabra. */
    private var last: Piece? = null

    private class Piece(val typed: String, val shown: String, val taps: List<Tap?>, val before: Before, val score: Float)

    /** Lo más largo que llegó a ser la palabra en curso antes de borrar. */
    private var draft = ""

    /** De dónde ha salido la palabra en curso si no se ha tecleado; con [space], el espacio de delante también es suyo. */
    private class Stroke(val trail: Trail, var others: List<String>, val space: Boolean)
    private var stroke: Stroke? = null

    fun start(traits: FieldTraits, cursor: Int) {
        this.traits = traits
        // Al girar el móvil el campo sigue siendo el mismo, con su palabra a medias: si no se da
        // por escrita, la siguiente letra la sustituiría.
        target.finishComposing()
        forget()
        // Lo corregido en otro campo, quizá privado, no tiene que ver con este.
        recent.clear()
        memory.reset(cursor)
        publish(Suggestions.NONE)
    }

    fun finish() {
        if (composing.isNotEmpty() || dictating) target.finishComposing()
        keepStroke()
        confirm()
        learn()
        forget()
        memory.reset(0)
    }

    /** La app ha reiniciado el campo sin despedirse: se aprende de lo que hubiera. */
    fun abandon() {
        keepStroke()
        learn()
    }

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
        reopened = null
        last = null
        draft = ""
        flowing = false
        stroke = null
        erased = null
        swept = null
    }

    /** Se ha borrado lo aprendido: los toques recientes ya no deben enseñar nada. */
    fun forgetTouches() = memory.reset(memory.absoluteCursor)

    /** El cursor se ha movido por algo ajeno al teclado. */
    fun cursorMoved(position: Int, selection: Boolean) {
        confirm()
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
        if (stroke != null && loose(text)) {
            target.batch {
                target.finishComposing()
                keepStroke()
                put(" ", null)
            }
            look(target.textBefore(CONTEXT))
        }
        val inWord = composing.isNotEmpty()
        if (c != null && (Letters.isWordChar(c) || c == '\'' && inWord)) letter(c, tap) else separator(text, tap, now)
        refresh()
    }

    private fun letter(c: Char, tap: Tap?) {
        flowing = true
        if (stroke != null) {
            // Un apóstrofo sigue la palabra deslizada ("don" + "'t"), que pasa a ser una tecleada más.
            stroke = null
            decoder()?.look(before)
        }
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
        flowing = true
        if (!hadWord) reopened = null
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
        confirm()
        if (stroke != null) {
            // No hay toques dudosos que corregir ni puede ser media palabra: vale tal cual.
            target.finishComposing()
            lastCorrection = null
            last = null
            return keepStroke()
        }
        val insisted = insisted(typed)
        val rejected = insisted ?: undone?.takeIf { it.typed == typed }
        val piece = Piece(typed, typed, memory.tapsBefore(typed.length), before, suggestions.score)
        if (ends && rejected == null && joinLast(piece, separator)) return
        val fix = when {
            !ends || insisted != null -> null
            // "mañana " + borrar + ",": se quería quitar el espacio, no la tilde.
            rejected != null && separator != " " && Letters.bare(rejected.applied) == Letters.bare(typed) -> rejected.applied
            else -> suggestions.takeIf { it.typed == typed }?.correction
        }
        if (fix != null) {
            target.commit(fix)
            memory.replaced(typed.length, fix)
            lastCorrection = Correction(typed, fix, separator)
            pending = lastCorrection
            recent += lastCorrection!!
            if (recent.size > 8) recent.removeFirst()
            if (separator == ".") dotted = lastCorrection
            last = Piece(typed, fix, piece.taps, before, piece.score).takeIf { separator == " " && !glued }
        } else {
            last = piece.takeIf { separator == " " && !glued && rejected == null }
            target.finishComposing()
            lastCorrection = null
            if (traits.learn && ends && !glued) {
                if (rejected != null && (insisted != null || separator == " ")) listener.onCorrectionRejected(typed, rejected.applied)
                val word = typed.trimEnd('\'')
                // Volver a cerrar una palabra que ya estaba escrita no es repetirla.
                if (word.length > 1 && (typed != protectedWord || rejected != null)) listener.onWordKept(word)
            }
        }
        if (traits.learn && !glued) {
            if (ends && rejected == null) rewritten(fix ?: typed)
            done(fix ?: typed)
        }
        reopened = null
        draft = ""
        protectedWord = null
        undone = null
        glued = false
        composing.setLength(0)
    }

    /** Volver a la palabra corregida y escribirla otra vez igual es insistir: vale lo tecleado. */
    private fun insisted(typed: String) = recent.lastOrNull { it.applied.equals(reopened, true) }?.takeIf { it.typed == typed }

    /** ¿Eran esta palabra y la anterior una sola, partida por un toque en la barra? */
    private fun joinLast(now: Piece, separator: String): Boolean {
        val first = last
        last = null
        if (first == null || !traits.correct || glued || now.typed == protectedWord || first.typed.length + now.typed.length > 20) return false
        val tap = memory.tapAt(now.typed.length + 1) ?: return false
        val shown = "${first.shown} ${now.typed}"
        if (target.textBefore(shown.length) != shown) return false
        val decoder = decoder() ?: return false
        val typed = "${first.typed} ${now.typed}"
        val word = decoder.join(typed, first.taps + tap + now.taps, first.score + now.score, first.before, before) ?: return false
        target.commit("")
        target.deleteBefore(first.shown.length + 1)
        target.commit(word)
        memory.replaced(shown.length, word)
        lastCorrection = Correction(shown, word, separator)
        pending = null
        before = first.before
        if (traits.learn) done(word)
        reopened = null
        draft = ""
        protectedWord = null
        undone = null
        composing.setLength(0)
        return true
    }

    /** Una frase corregida puede traer dos palabras: "holanque" → "hola que". */
    private fun done(text: String) {
        for (word in text.split(' ')) {
            listener.onWordDone(word, before)
            before = Before(word.lowercase(), before.first)
        }
    }

    /** La corrección anterior no se ha deshecho ni se ha vuelto a ella para poner otra cosa ([now]): era buena. */
    private fun confirm(now: String = composing.toString()) {
        pending?.let {
            val changed = it.applied.equals(reopened, true) && !it.applied.equals(now, true)
            if (traits.learn && !changed) listener.onCorrectionKept(it.typed, it.applied)
        }
        pending = null
    }

    /** La palabra ha acabado siendo [final]: si antes fue otra parecida, eso enseña en qué se equivoca. */
    private fun rewritten(final: String) {
        val old = reopened
        if (old != null) {
            val typed = recent.lastOrNull { it.applied.equals(old, true) }?.typed ?: old
            if (retouched(typed, final)) listener.onFixed(typed, final, sure = true)
        } else if (draft.length >= final.length - 1 && retouched(draft, final)) {
            listener.onFixed(draft, final, sure = false)
        }
    }

    /** Alargar una palabra ("casa" → "casas") es seguir escribiéndola, no corregirla. */
    private fun retouched(from: String, to: String) = !to.startsWith(from, true) && alike(from, to)

    private fun alike(a: String, b: String): Boolean {
        if (a.length < 3 || b.length < 3 || a.equals(b, true) || kotlin.math.abs(a.length - b.length) > 2) return false
        val x = Letters.fold(a)
        val y = Letters.fold(b)
        val row = IntArray(y.length + 1) { it }
        for (i in 1..x.length) {
            var corner = row[0]
            row[0] = i
            for (j in 1..y.length) {
                val up = row[j]
                row[j] = minOf(up + 1, row[j - 1] + 1, corner + if (x[i - 1] == y[j - 1]) 0 else 1)
                corner = up
            }
        }
        return row[y.length] <= if (y.length < 5) 1 else 2
    }

    /** Texto que no sale de las teclas: algo pegado, un emoji del panel… No enseña nada de los toques. */
    fun insert(text: String) {
        val apart = stroke != null && loose(text)
        settleHere()
        if (apart) put(" ", null)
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
        keepStroke()
        learn()
        forget()
        if (target.hasSelection()) memory.reset(memory.absoluteCursor)
    }

    // --- Escribir deslizando ---------------------------------------------------------------------

    /** Empieza un trazo: se mira lo que habrá delante de la palabra que salga, para leerlo con eso en cuenta. */
    fun aim() {
        val word = composing.toString()
        val fix = suggestions.takeIf { it.typed == word && stroke == null }?.correction ?: word
        decoder()?.look(Before.of(target.textBefore(CONTEXT).dropLast(word.length) + fix))
    }

    /** El trazo no ha dado en nada: todo sigue como estaba. */
    fun aimless() {
        decoder()?.look(before)
        refresh()
    }

    /**
     * [trail] se ha leído como [words], la más probable primero. Se escribe esa y queda en curso, entera:
     * se puede cambiar por otra de la tira o borrar de una vez. Con [capital] va con mayúscula; con
     * [lock], toda en mayúsculas.
     */
    fun glide(words: List<String>, trail: Trail, capital: Boolean, lock: Boolean, now: Long) {
        target.batch {
            if (target.hasSelection()) {
                learn()
                memory.reset(memory.absoluteCursor)
            }
            // Los toques que se acaban de borrar no buscaban esta palabra: un trazo no enseña nada de los toques.
            memory.moveTo(memory.absoluteCursor)
            var space = false
            if (composing.isNotEmpty()) {
                if (stroke != null) {
                    target.finishComposing()
                    keepStroke()
                } else {
                    // La palabra a medias se cierra como con un espacio. Si solo se había vuelto a abrir, ya
                    // se aprendió de ella al escribirla.
                    if (composing.toString() == reopened) { target.finishComposing(); composing.setLength(0) }
                    if (composing.isNotEmpty()) separator(" ", null, now) else put(" ", null)
                    space = true
                }
            }
            learn()
            forget()
            flowing = true
            if (!space && apart()) {
                put(" ", null)
                space = true
            }
            look(target.textBefore(CONTEXT))
            glued = isGlue(target.textBefore(2))
            // Detrás del espacio de un punto toca mayúscula, y hasta ahora no lo sabía nadie.
            val first = capital || space && target.wantsCapital()
            var shown = words.map { Letters.matchCase(it, if (lock) "XX" else if (first) "X" else "x") }
            target.compose(shown[0])
            if (first && !lock && target.wantsCapital()) {
                // Mayúscula también detrás de una letra: el campo lo quiere todo en mayúsculas.
                shown = shown.map(String::uppercase)
                target.compose(shown[0])
            }
            composing.append(shown[0])
            shown[0].forEach { memory.typed(it, null) }
            stroke = Stroke(trail, shown.drop(1).distinct() - shown[0], space)
        }
        refresh()
    }

    /** ¿Hay que separar de lo que hay escrito una palabra que llega entera? */
    private fun apart(): Boolean {
        val before = target.textBefore(CONTEXT)
        val c = before.lastOrNull() ?: return false
        return !c.isWhitespace() && if (c == '"') before.count { it == '"' } % 2 == 0 else c !in OPENING
    }

    /** ¿Va [text] separado de la palabra de delante? Un signo de cierre, un guion o una arroba, no. */
    private fun loose(text: String): Boolean {
        val c = text.singleOrNull() ?: return !text[0].isWhitespace() && text[0] !in CLOSING
        return Character.isLetterOrDigit(c) || c in "([{¿¡«“‘#" || c == '"' && target.textBefore(CONTEXT).count { it == '"' } % 2 == 0
    }

    /** La palabra deslizada se da por buena: ya está escrita, y enseña cómo se traza. */
    private fun keepStroke() {
        val kept = stroke ?: return
        val word = composing.toString()
        stroke = null
        composing.setLength(0)
        if (traits.learn && !glued) {
            listener.onGlided(word, kept.trail)
            done(word)
        }
        glued = false
    }

    /** [word] ya no se propone. */
    fun hide(word: String) {
        stroke?.let { s -> s.others = s.others.filter { !it.equals(word, true) } }
        refresh()
    }

    // --- Borrar palabras deslizando ----------------------------------------------------------------

    /** Lo que ha quitado el último borrado: cuánto sobra ahora y qué falta para volver a como estaba. */
    private var erased: Pair<Int, String>? = null
    /** El texto de delante del cursor mientras se van cogiendo palabras, y cuánto hay cogido. */
    private var swept: String? = null
    private var sweptLength = 0

    /**
     * El dedo se ha ido desde borrar hacia la izquierda: coge las últimas [words] palabras, que se borran
     * con [sweepDone]. Al bajar ya había borrado algo, que vuelve: puede que al final no quiera borrar nada.
     */
    fun sweep(words: Int) = target.batch {
        val before = swept ?: run {
            val (extra, missing) = erased ?: (0 to "")
            target.finishComposing()
            pending = null
            composing.setLength(0)
            forget()
            if (extra > 0) target.deleteBefore(extra)
            if (missing.isNotEmpty()) target.commit(missing)
            memory.reset(memory.absoluteCursor - extra + missing.length)
            sweptLength = 0
            publish(Suggestions.NONE)
            target.textBefore(SWEEP).also { swept = it }
        }
        var start = before.length
        repeat(words) {
            while (start > 0 && before[start - 1].isWhitespace()) start--
            while (start > 0 && !before[start - 1].isWhitespace()) start--
        }
        val length = before.length - start
        if (length != sweptLength && !target.select(length)) {
            // Un campo que no enseña selecciones: se quitan ya, y vuelven si el dedo vuelve.
            if (length > sweptLength) target.deleteBefore(length - sweptLength)
            else target.commit(before.substring(before.length - sweptLength, start))
        }
        sweptLength = length
    }

    /** Se levanta el dedo: lo cogido se borra. */
    fun sweepDone() {
        if (swept == null) return
        if (target.hasSelection()) target.commit("")
        memory.reset(memory.absoluteCursor - sweptLength)
        forget()
        resume()
        refresh()
    }

    fun pick(word: String) {
        if (composing.isEmpty()) {
            // Predicción: la palabra siguiente, sin haber tecleado nada.
            target.batch { put("$word ", null) }
            autoSpace = true
            flowing = true
            reopened = null
            confirm()
            if (traits.learn) done(word)
            refresh()
            return
        }
        target.batch {
            val typed = composing.toString()
            target.commit(word)
            if (word != typed) memory.replaced(typed.length, word)
            confirm(word)
            val drawn = stroke
            stroke = null
            if (traits.learn && !glued) {
                if (drawn != null) {
                    // Leer mal un trazo no es una falta de quien escribe.
                    listener.onGlided(word, drawn.trail)
                } else {
                    if (word == typed && (typed != protectedWord || undone != null)) listener.onWordKept(word)
                    val old = reopened ?: typed
                    // Elegir "porque" al teclear "xq" enseña una abreviatura; completar "hol" → "hola", no.
                    if (!word.startsWith(old, true)) listener.onFixed(old, word, sure = true)
                }
                done(word)
            }
            flowing = true
            reopened = null
            draft = ""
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
        flowing = false
        val fixed = lastCorrection
        lastCorrection = null
        erased = null
        when {
            stroke != null -> dropStroke()
            target.hasSelection() -> {
                learn()
                forget()
                target.commit("")
                memory.reset(memory.absoluteCursor)
            }
            fixed != null && target.textBefore(fixed.applied.length + fixed.separator.length) == fixed.applied + fixed.separator -> {
                undo(fixed)
                erased = fixed.typed.length + (if (' ' in fixed.typed) fixed.separator.length else 0) to fixed.applied + fixed.separator
            }
            composing.isNotEmpty() -> {
                if (composing.length > draft.length) draft = composing.toString()
                erased = 0 to composing.takeLast(1).toString()
                composing.setLength(composing.length - 1)
                if (composing.isEmpty()) target.commit("") else target.compose(composing.toString())
                memory.erased(1)
            }
            else -> {
                val text = target.textBefore(32)
                val n = Graphemes.last(text)
                if (n == 0) {
                    target.sendBackspace()
                } else {
                    target.deleteBefore(n)
                    memory.erased(n)
                    if (!repeating) resume()
                    erased = 0 to text.takeLast(n)
                }
            }
        }
        refresh()
    }

    /** Una palabra deslizada se va como vino: entera y con el espacio que trajo. */
    private fun dropStroke() {
        val space = stroke!!.space
        val word = composing.toString()
        stroke = null
        glued = false
        composing.setLength(0)
        target.batch {
            target.commit("")
            if (space) target.deleteBefore(1)
        }
        memory.erased(word.length + if (space) 1 else 0, forget = true)
        resume()
        erased = 0 to (if (space) " " else "") + word
    }

    /** Borra la última palabra entera (al mantener pulsado). */
    fun deleteWord() {
        if (stroke != null) return backspace(true)
        if (composing.isNotEmpty()) {
            target.finishComposing()
            composing.setLength(0)
        }
        lastCorrection = null
        protectedWord = null
        undone = null
        glued = false
        reopened = null
        draft = ""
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
        if (' ' in fixed.typed) {
            // Eran dos palabras de verdad: vuelven como estaban, ya cerradas.
            put(fixed.typed + fixed.separator, null)
            return@batch
        }
        composing.append(fixed.typed)
        target.compose(fixed.typed)
        fixed.typed.forEach { memory.typed(it, null) }
        protectedWord = fixed.typed
        undone = fixed
        pending = null
        dotted = null
    }

    fun enter() {
        if (composing.isNotEmpty()) {
            target.finishComposing()
            keepStroke()
            composing.setLength(0)
        }
        learn()
        forget()
        if (target.hasSelection()) memory.reset(memory.absoluteCursor)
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
        reopened = word
        draft = ""
        look(before.dropLast(word.length))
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

    /** Vuelve a pensar qué ofrecer. */
    fun refresh() {
        val word = composing.toString()
        val decoder = if (traits.suggest) decoder() else null
        val drawn = stroke
        publish(
            when {
                drawn != null -> {
                    // Lo que se toque a continuación ya será de la palabra siguiente.
                    decoder?.look(Before(word.lowercase(), before.first))
                    Suggestions(word, drawn.others, null, decoder?.predict()?.odds)
                }
                decoder == null -> Suggestions.NONE
                word.isNotEmpty() -> decoder.suggest(word, memory.tapsBefore(word.length), before)
                else -> {
                    val text = target.textBefore(CONTEXT)
                    look(text)
                    val next = decoder.predict()
                    val propose = flowing && traits.predict && text.lastOrNull()?.isWhitespace() == true && !target.hasSelection()
                    val capital = propose && target.wantsCapital()
                    Suggestions(
                        "",
                        if (propose) next.words.map { if (capital) it.replaceFirstChar(Char::uppercaseChar) else it } else emptyList(),
                        null, next.odds,
                    )
                }
            },
        )
    }

    /** Lo que hay antes del cursor cambia qué palabras vienen a cuento. */
    private fun look(text: String) {
        before = Before.of(text)
        decoder()?.look(before)
    }

    private fun publish(value: Suggestions) {
        // Una palabra protegida se sigue pudiendo cambiar a mano, pero no sola.
        val asIs = value.typed == protectedWord || glued || !traits.correct || insisted(value.typed) != null
        suggestions = if (asIs) Suggestions(value.typed, value.words, null, value.odds) else value
        listener.onSuggestions(suggestions)
    }

    companion object {
        private const val CONTEXT = 64
        /** Hasta dónde se puede llegar borrando palabras de una pasada. */
        private const val SWEEP = 400
        private const val CLOSING = ".,;:!?)"
        private const val OPENING = "([{¿¡«“‘\"'/@#-_"
        private const val DOUBLE_SPACE_MS = 700L
        private val DOMAINS = "com es org net eu info gob edu io app cat gal eus pt br uk mx ar co cl pe tv".split(' ').toSet()
    }
}
