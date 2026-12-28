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
    /** Como [textBefore], pero recién leído: antes de borrar o cambiar algo que ya estaba escrito, hay que estar seguro. */
    fun reread(length: Int): String = textBefore(length)
    /** ¿Se sabe ya qué hay escrito? Si no, llegará solo ([InputLogic.reality]) o, si corre prisa, preguntando. */
    fun ready(): Boolean = true
    fun hasSelection(): Boolean
    /** Selecciona las [length] letras anteriores al cursor, que se queda detrás; false si el campo no sabe enseñarlo. */
    fun select(length: Int): Boolean = false
    /** ¿Toca mayúscula en el cursor? */
    fun wantsCapital(): Boolean
    /** Pulsa Intro o la acción del campo (enviar, buscar…); devuelve true si ha saltado de línea. */
    fun enter(): Boolean
    /** Lo que hace Intro al mantenerla pulsada: donde [enter] envía, saltar de línea, y al revés. */
    fun holdEnter(): Boolean = enter()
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
    /** Si la app vacía el campo es que lo ha enviado; en un buscador, que se ha elegido o borrado sin acabarlo. */
    val sends: Boolean = true,
)

interface InputListener {
    fun onSuggestions(suggestions: Suggestions)
    /** El modelo ha aprendido; [blames] son las erratas que el teclado asume. */
    fun onLearned(blames: List<Blame>)
    /** Ha terminado una palabra y la ha dejado tal como la escribió. */
    fun onWordKept(word: String)
    /** Lo mismo; con [sure], no puede ser una errata: la ha elegido tal cual o ha deshecho el cambio. */
    fun onWordKept(word: String, sure: Boolean) = onWordKept(word)
    /** En mitad de una frase ha escrito [word] con esas mayúsculas; con [sure], después de que se las cambiaran. */
    fun onCased(word: String, sure: Boolean) = Unit
    /** Palabra terminada, corregida o no, detrás de [before]. */
    fun onWordDone(word: String, before: Before)
    /** Lo contado con [onWordDone] no vale: se ha deshecho o esa palabra ha pasado a ser otra. */
    fun onWordUndone(word: String, before: Before) = Unit
    /** Lo que se cerró como [word] era un trozo de otra palabra: un espacio sin querer en medio. */
    fun onWordOutgrown(word: String) = Unit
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
    /**
     * [typed] ha pasado a ser [applied], detrás de [before]. Al cerrar una palabra se puede poner también la
     * tilde de las de delante («que haces» → «qué haces»): sus [back] primeras letras ya estaban escritas, y
     * ahí solo cambian las tildes. [whole] es la corrección entera de la que esta palabra es una parte.
     */
    private class Correction(
        val typed: String, val applied: String, val separator: String, val before: Before,
        val back: Int = 0, val whole: Correction? = null,
    ) {
        /** Lo que se había tecleado de la palabra que se cerraba, y en qué se quedó. */
        val word get() = typed.substring(back)
        val fixed get() = applied.substring(back)
        /** Eran dos palabras, ya cerradas, y se han unido en una. */
        val joined get() = back == 0 && ' ' in typed
        val onlyAccents get() = Letters.bare(typed) == Letters.bare(applied)
    }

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
    /** La palabra anterior tal como se tecleó, si detrás solo hay un espacio, por si era media palabra o le falta la tilde. */
    private var last: Piece? = null

    /** Una palabra cerrada con un espacio. Las de [open] aún pueden ganar la tilde que pida lo que venga detrás. */
    private class Piece(
        val typed: String, val shown: String, val taps: List<Tap?>, val before: Before, val score: Float,
        val open: Boolean, var previous: Piece? = null,
    )

    /** La mayúscula con la que empieza la palabra en curso la pone el teclado, no quien escribe. */
    private var capital = false
    /** La palabra anterior iba entera en mayúsculas. */
    private var loud = false

    /** Lo más largo que llegó a ser la palabra en curso antes de borrar. */
    private var draft = ""

    /** El campo se acaba de abrir y aún no se ha mirado si el cursor está al final de una palabra. */
    private var offering = false

    /** De dónde ha salido la palabra en curso si no se ha tecleado; con [space], el espacio de delante también es suyo. */
    private class Stroke(val trail: Trail, var others: List<String>, val space: Boolean)
    private var stroke: Stroke? = null

    /** Con [offer], si el campo se abre al final de una palabra se ofrece seguirla o cambiarla. */
    fun start(traits: FieldTraits, cursor: Int, offer: Boolean = true) {
        this.traits = traits
        // Al girar el móvil el campo sigue siendo el mismo, con su palabra a medias: si no se da
        // por escrita, la siguiente letra la sustituiría.
        target.finishComposing()
        forget()
        // Lo corregido en otro campo, quizá privado, no tiene que ver con este.
        recent.clear()
        memory.reset(cursor)
        offering = offer && !target.hasSelection()
        // Ni lo que había delante: la primera palabra va detrás de lo que ya tenga este.
        owed = !target.ready()
        if (!owed) settleIn()
        if (composing.isEmpty()) publish(Suggestions.NONE)
    }

    /** Ya se sabe qué hay escrito en el campo que se acaba de abrir. */
    private fun settleIn() {
        owed = false
        before = Before.of(target.textBefore(CONTEXT))
        if (!offering) return
        offering = false
        resume()
        if (composing.isNotEmpty()) refresh()
    }

    fun finish() {
        if (composing.isNotEmpty() || dictating) target.finishComposing()
        keepStroke()
        confirm()
        insist()
        learn()
        forget()
        memory.reset(0)
    }

    /** La app ha reiniciado el campo sin despedirse, con el cursor en [cursor]: se aprende de lo que hubiera. */
    fun abandon(cursor: Int = 0) {
        // Si aún no ha dicho qué hay escrito, preguntárselo es esperarla: basta con que el cursor esté al principio.
        if (target.ready()) sent() else sent { cursor == 0 }
        keepStroke()
        learn()
        // Lo corregido o unido ya no se puede deshacer.
        confirm()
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
        owed = false
        offering = false
    }

    /** Se ha borrado lo aprendido: los toques recientes ya no deben enseñar nada. */
    fun forgetTouches() = memory.reset(memory.absoluteCursor)

    /** El cursor se ha movido por algo ajeno al teclado. */
    fun cursorMoved(position: Int, selection: Boolean) {
        sent()
        confirm()
        insist()
        if (composing.isNotEmpty() || dictating) target.finishComposing()
        learn()
        forget()
        memory.moveTo(position)
        if (!selection) resume()
        refresh()
    }

    /** Ya se sabe qué hay escrito de verdad; con [wrong], no era lo que se creía. */
    fun reality(wrong: Boolean, position: Int) {
        if (dictating || swept != null) return
        when {
            offering && composing.isEmpty() -> {
                settleIn()
                if (composing.isEmpty() && wrong) refresh()
            }
            // La palabra que se acababa de volver a abrir puede no ser esa.
            wrong && composing.isNotEmpty() && stroke == null && composing.toString() == reopened -> cursorMoved(position, selection = false)
            wrong && composing.isNotEmpty() -> {
                // La app se ha comido el espacio o el signo de delante: va pegada a lo anterior, y así no se corrige.
                val ahead = target.textBefore(composing.length + 2).dropLast(composing.length)
                if (!glued && (ahead.lastOrNull()?.let(Letters::isWordChar) == true || isGlue(ahead))) { glued = true; refresh() }
            }
            owed || wrong && composing.isEmpty() -> refresh()
        }
    }

    fun type(text: String, tap: Tap?, now: Long) {
        offering = false
        val c = text.singleOrNull()
        if (target.hasSelection()) {
            // Si aún no se sabía que han seleccionado algo, lo escrito sustituiría a la palabra en curso.
            if (composing.isNotEmpty()) target.finishComposing()
            learn()
            // Lo que haya delante sigue sin mirarse, y no por eso empieza aquí la frase.
            val late = owed
            forget()
            owed = late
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
            if (composing.isEmpty()) {
                val ahead = target.textBefore(CONTEXT)
                // Se ha empezado a escribir antes de que la app contestara.
                if (owed) look(ahead)
                glued = isGlue(ahead)
                // Detrás de un emoji o de ":)" empieza otra frase, aunque el campo no pida la mayúscula.
                capital = c.isUpperCase() && (target.wantsCapital() || ahead.trimEnd().lastOrNull()?.let { !Character.isLetterOrDigit(it) && it != ',' } == true)
            }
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
        if (!hadWord) { reopened = null; gone() }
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
            val text = target.reread(96)
            val at = text.lastIndexOf(start.applied + ".")
            // La tilde de las de delante también salió de creer que ahí acababa la frase: «mira el marca.com».
            val rest = if (at < 0) " " else text.substring(at + start.applied.length)
            if (rest.none(Char::isWhitespace)) {
                target.deleteBefore(text.length - at)
                memory.reset(memory.absoluteCursor - (text.length - at))
                put(start.typed + rest, null)
                // Y la dirección no enseña qué se suele escribir.
                discount(start.applied.split(' '), start.before)
                before = start.before
                if (start.back > 0) done(start.typed.take(start.back).trimEnd())
            }
        }
        if (isAddress || separator.isBlank()) dotted = null
    }

    private fun afterWordSpace(): Boolean {
        fun fits(before: String) = before.length == 2 && before[1] == ' ' && Character.isLetterOrDigit(before[0])
        // Va a borrar ese espacio, y hay campos que se los comen.
        return fits(target.textBefore(2)) && fits(target.reread(2))
    }

    private fun put(text: String, tap: Tap?) {
        target.commit(text)
        text.forEach { memory.typed(it, tap) }
    }

    private fun closeWord(separator: String) {
        val typed = composing.toString()
        // Solo se corrige al terminar de verdad la palabra: "wifi2" o "yo@" se dejan como están.
        val ends = separator == " " || separator in CLOSING || separator == "…" || separator == "\n"
        confirm()
        if (stroke != null) {
            // No hay toques dudosos que corregir ni puede ser media palabra: vale tal cual.
            target.finishComposing()
            lastCorrection = null
            last = null
            return keepStroke()
        }
        val insisted = insisted(typed)
        val rejected = insisted ?: undone?.takeIf { it.word == typed }
        val same = same(typed, rejected)
        // La que ya estaba en el campo al abrirlo no es de lo que se está escribiendo: no se une a la siguiente.
        val ours = !same || last?.shown == typed
        val behind = behind()
        val piece = Piece(typed, typed, memory.tapsBefore(typed.length), before, suggestions.score, rejected == null && typed != protectedWord, behind)
        if (ends && rejected == null && joinLast(piece, separator)) return
        // Deshacer la corrección y cerrar otra vez, con un espacio o igual que antes, es insistir. Pero quien borra
        // un salto de línea y sigue solo quería quitar el salto.
        val insists = separator == rejected?.separator || separator == " " && rejected?.separator != "\n"
        val correction = when {
            !ends || insisted != null -> null
            // "mañana " + borrar + ",": se quería quitar el espacio, no la tilde.
            rejected != null -> rejected.takeIf { !insists && again(it) }
                ?.let { Correction(it.typed, it.applied, separator, it.before, it.back) }
            else -> {
                val fix = suggestions.takeIf { it.typed == typed }?.correction
                accents(behind, fix ?: typed, piece.open && fix == null, typed, separator) ?: fix?.let { Correction(typed, it, separator, before) }
            }
        }
        if (correction != null) {
            target.commit(correction.fixed)
            if (correction.fixed != typed) memory.replaced(typed.length, correction.fixed)
            correct(correction, behind, same)
            last = Piece(typed, correction.fixed, piece.taps, before, piece.score, piece.open, last).takeIf { separator == " " && !glued }
            if (traits.learn && rejected == null && !same && correction.fixed == typed) kept(typed)
        } else {
            last = piece.takeIf { separator == " " && !glued && rejected == null && ours }
            target.finishComposing()
            lastCorrection = null
            if (traits.learn && ends && !glued) {
                val said = rejected?.takeIf { insisted != null || insists }
                if (said != null) refused(said)
                // Volver a cerrar una palabra que ya estaba escrita no es repetirla.
                if (typed != protectedWord || rejected != null && rejected.word != rejected.fixed) kept(typed, said)
            }
        }
        if (traits.learn && !glued) {
            val now = correction?.fixed ?: typed
            if (ends && rejected == null && !same) rewritten(now)
            done(now, again = same && correction == null)
        }
        last?.previous?.previous?.previous = null
        reopened = null
        draft = ""
        protectedWord = null
        undone = null
        glued = false
        composing.setLength(0)
    }

    /** Ya estaba escrita, y contada, y se ha vuelto a cerrar sin cambiarla. */
    private fun same(typed: String, rejected: Correction?) = rejected == null && typed == protectedWord

    /** La palabra se queda tal como la ha escrito; con [said], después de decir que no a esa corrección. */
    private fun kept(typed: String, said: Correction? = null) {
        val word = typed.trimEnd('\'')
        if (word.length < 2) return
        // Si lo que no quería era la tilde de la de delante, de esta no ha dicho nada.
        val here = said?.takeIf { it.word != it.fixed }
        listener.onWordKept(word, sure = here != null)
        cased(word, sure = here?.fixed.equals(typed, true))
    }

    /** ¿Solo le faltaban tildes a lo de [fixed], y sigue escrito como estaba? */
    private fun again(fixed: Correction) =
        fixed.onlyAccents && (fixed.back == 0 || stands(fixed.typed))

    /** Lo que se ha dejado sin tilde es la frase, no cada una de sus palabras: «que haces» puede ir sin ella y «que» no. */
    private fun refused(fixed: Correction) {
        val all = fixed.whole ?: fixed
        if (all.onlyAccents) listener.onCorrectionRejected(all.typed, all.applied)
        else listener.onCorrectionRejected(fixed.word, fixed.fixed)
    }

    /** Las palabras de delante de la que está en curso, si siguen siendo las últimas que se cerraron con un espacio. */
    private fun behind(): Piece? {
        var piece = last
        // En «que que» las dos se escriben igual: la que está delante es la que va detrás de lo mismo.
        while (piece != null && !(piece.shown.equals(before.first, true) && piece.before.first == before.second)) piece = piece.previous
        return piece
    }

    /** [behind], de la más lejana a la más cercana. */
    private fun written(behind: Piece?): List<Piece> = listOfNotNull(behind?.previous, behind)

    /**
     * Las tildes que pide la frase ahora que detrás de [behind] se cierra [now] con [separator]: la de esta
     * palabra, si está sin decidir ([open]), y las de las dos anteriores, que se escribieron sin saber lo que
     * venía después. [typed] es a lo que se vuelve al deshacer. Devuelve null si no falta ninguna.
     */
    private fun accents(behind: Piece?, now: String, open: Boolean, typed: String, separator: String): Correction? {
        if (!traits.correct || glued) return null
        val pieces = written(behind)
        val words = pieces.map { it.shown } + now
        val right = decoder()?.accents(Written(words, pieces.map { it.open } + open, pieces.firstOrNull()?.before ?: before), separator[0]) ?: return null
        val from = right.indices.first { right[it] != words[it] }
        val old = words.subList(from, pieces.size).joinToString("") { "$it " }
        // Una app que avisa tarde, o que cambia lo que se escribe: solo se toca lo que sigue estando como se dejó.
        if (from < pieces.size && stands(old + composing)) {
            return Correction(old + typed, right.drop(from).joinToString(" "), separator, pieces[from].before, old.length)
        }
        return if (right.last() != now) Correction(typed, right.last(), separator, before) else null
    }

    /**
     * Apunta [correction], ya con su última palabra en el texto, y cambia las de delante ([behind]) si las
     * trae. Lo que se había contado de estas pasa a sus nuevas formas, y [before] y [last] quedan al día. Con
     * [counted], también se había contado ya la última, detrás de la que ahora es otra.
     */
    private fun correct(correction: Correction, behind: Piece?, counted: Boolean = false) {
        lastCorrection = correction
        pending = correction
        if (correction.separator == ".") dotted = correction
        last = behind
        if (correction.back > 0) {
            target.deleteBefore(correction.applied.length)
            target.commit(correction.applied)
            memory.replaced(correction.applied.length, correction.applied)
            val old = correction.typed.take(correction.back).trimEnd().split(' ')
            val new = correction.applied.take(correction.back).trimEnd().split(' ')
            val pieces = written(behind).takeLast(old.size)
            // Si luego se le quita la tilde a una de estas, lo rechazado es «que haces», no «que hacws».
            val whole = if (correction.onlyAccents) correction
                else Correction(correction.typed.take(correction.back) + correction.fixed, correction.applied, correction.separator, correction.before)
            discount(if (counted) old + correction.word else old, correction.before)
            before = correction.before
            last = pieces.firstOrNull()?.previous
            for (i in old.indices) {
                val was = pieces.getOrNull(i)
                last = Piece(was?.typed ?: old[i], new[i], was?.taps.orEmpty(), before, was?.score ?: 0f, was?.open ?: false, last)
                if (old[i] != new[i]) remember(Correction(old[i], new[i], " ", before, whole = whole))
                done(new[i])
            }
            if (correction.word == correction.fixed) return
        }
        val word = if (correction.back == 0) correction
            else Correction(correction.word, correction.fixed, correction.separator, before, whole = correction)
        remember(word)
    }

    /** Lo contado de [words], escritas detrás de [from], ya no vale. */
    private fun discount(words: List<String>, from: Before) {
        if (!traits.learn) return
        var before = from
        for (word in words) {
            listener.onWordUndone(word, before)
            before = Before(word.lowercase(), before.first)
        }
    }

    private fun remember(correction: Correction) {
        recent += correction
        if (recent.size > 8) recent.removeFirst()
    }

    /** Cómo pone las mayúsculas cuando no se las pone el teclado, por empezar frase, ni está gritando. */
    private fun cased(word: String, sure: Boolean) {
        val shouting = word.none(Char::isLowerCase)
        if (capital || shouting && (loud || word.length > 4) || before.first != Before.NUMBER && before.first.startsWith("<")) return
        listener.onCased(word, sure)
    }

    /** La app ha vaciado el campo con una palabra a medias: es que se ha enviado, y esa era la última. */
    private fun sent(empty: () -> Boolean = { target.textBefore(1).isEmpty() && target.textAfter(1).isEmpty() }) {
        if (traits.sends && composing.isNotEmpty() && empty()) if (stroke == null) leave() else keepStroke()
    }

    /** La palabra en curso se queda como está, sin nada detrás. Si parecía una errata, no se sabe lo que era. */
    private fun leave() {
        val word = composing.trimEnd('\'').toString()
        if (!traits.learn || glued) return
        reopened?.let { outgrown(it, word) }
        if (word.length < 2 || suggestions.typed != word || suggestions.correction != null) return
        // Deshacer la corrección y enviarla así también es insistir.
        val said = undone?.takeIf { it.word == word }
        if (said != null) refused(said) else if (word == protectedWord) return
        if (said == null || said.word != said.fixed) kept(word, said)
        done(word)
    }

    /** Volver a la palabra corregida y escribirla otra vez igual es insistir: vale lo tecleado. */
    private fun insisted(typed: String) = recent.lastOrNull { it.applied.equals(reopened, true) }?.takeIf { it.typed == typed }

    /** En medio de una frase no hace falta cerrarla: el espacio de detrás ya estaba, y basta con irse a otro sitio. */
    private fun insist() {
        if (traits.learn && !glued) insisted(composing.toString())?.let(::refused)
    }

    /** ¿Eran esta palabra y la anterior una sola, partida por un toque en la barra? */
    private fun joinLast(now: Piece, separator: String): Boolean {
        val first = last
        last = null
        if (first == null || !traits.correct || glued || now.typed == protectedWord || first.typed.length + now.typed.length > 20) return false
        // Elegida de la tira o vuelta a escribir tal como estaba: no se sabe dónde cayó el dedo.
        if (first.taps.size != first.typed.length) return false
        val tap = memory.tapAt(now.typed.length + 1) ?: return false
        val shown = "${first.shown} ${now.typed}"
        if (target.textBefore(shown.length) != shown) return false
        val decoder = decoder() ?: return false
        val typed = "${first.typed} ${now.typed}"
        val word = decoder.join(typed, first.taps + tap + now.taps, first.score + now.score, first.before, before) ?: return false
        if (target.reread(shown.length) != shown) return false
        target.commit("")
        target.deleteBefore(first.shown.length + 1)
        target.commit(word)
        memory.replaced(shown.length, word)
        lastCorrection = Correction(shown, word, separator, first.before)
        pending = lastCorrection
        discount(first.shown.split(' '), first.before)
        before = first.before
        done(word)
        reopened = null
        draft = ""
        protectedWord = null
        undone = null
        composing.setLength(0)
        return true
    }

    /** Una frase corregida puede traer dos palabras: "holanque" → "hola que". Con [again], ya estaba contada. */
    private fun done(text: String, again: Boolean = false) {
        for (word in text.split(' ')) {
            if (traits.learn && !again) listener.onWordDone(word, before)
            loud = word.length > 1 && word.none(Char::isLowerCase)
            before = Before(word.lowercase(), before.first)
        }
    }

    /** La corrección anterior no se ha deshecho ni se ha vuelto a ella para poner otra cosa ([now]): era buena. */
    private fun confirm(now: String = composing.toString()) {
        pending?.let {
            val changed = !now.equals(reopened, true) && it.applied.split(' ').any { word -> word.equals(reopened, true) }
            if (!traits.learn || changed) return@let
            // Al unir dos trozos, el primero estaba apuntado; hasta ahora aún se podía decir que eran dos palabras.
            if (it.joined) it.typed.split(' ').dropLast(1).forEach(listener::onWordOutgrown)
            else listener.onCorrectionKept(it.typed, it.applied)
        }
        pending = null
    }

    /** La palabra ha acabado siendo [final]: si antes fue otra parecida, eso enseña en qué se equivoca. */
    private fun rewritten(final: String) {
        val old = reopened
        if (old != null) {
            val typed = recent.lastOrNull { it.applied.equals(old, true) }?.typed ?: old
            if (retouched(typed, final)) listener.onFixed(typed, final, sure = true)
            outgrown(old, final)
        } else if (draft.length >= final.length - 1 && retouched(draft, final)) {
            listener.onFixed(draft, final, sure = false)
        }
    }

    /** Lo que había al volver, [old], sigue ahí pero no era la palabra entera ([now]). En «Unai's», «Unai» sí lo era. */
    private fun outgrown(old: String, now: String) {
        if (now.length > old.length && now.startsWith(old, true) && now[old.length] != '\'') listener.onWordOutgrown(old)
    }

    /** Alargar una palabra ("casa" → "casas") es seguir escribiéndola, no corregirla. */
    private fun retouched(from: String, to: String) = !to.startsWith(from, true) && alike(from, to)

    private fun alike(a: String, b: String): Boolean {
        if (a.length < 3 || b.length < 3 || a.equals(b, true) || kotlin.math.abs(a.length - b.length) > 2) return false
        if (Habits.slip(a, b) == Habits.Slip.SWAPPED) return true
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
            target.reread(SWEEP).also { swept = it }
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
        val behind = behind()
        if (composing.isEmpty()) {
            // Predicción: la palabra siguiente, sin haber tecleado nada.
            target.batch {
                reopened = null
                gone()
                confirm()
                val accents = accents(behind, word, open = false, typed = word, separator = " ")
                put(word, null)
                picked(word, accents, behind)
                if (traits.learn) done(word)
                put(" ", null)
            }
            autoSpace = true
            flowing = true
            refresh()
            return
        }
        target.batch {
            val typed = composing.toString()
            confirm(word)
            val rejected = insisted(word) ?: undone?.takeIf { it.word == word }
            val drawn = stroke
            stroke = null
            // El espacio, solo si detrás no hay nada: al arreglar una palabra anterior ya está puesto,
            // y en una dirección ("yo@gmail" + ".com") estorba.
            val next = target.textAfter(1)
            val open = !glued && (next.isEmpty() || next[0] == '\n')
            val accents = if (open && drawn == null) accents(behind, word, open = false, typed = word, separator = " ") else null
            val same = drawn == null && same(word, rejected)
            target.commit(word)
            if (word != typed) memory.replaced(typed.length, word)
            picked(word, accents, behind.takeIf { open && drawn == null }, same)
            if (traits.learn && !glued) {
                if (drawn != null) {
                    // Leer mal un trazo no es una falta de quien escribe.
                    listener.onGlided(word, drawn.trail)
                } else if (rejected != null) {
                    refused(rejected)
                    if (rejected.word != rejected.fixed) kept(word, rejected)
                } else {
                    if (word == typed && typed != protectedWord) {
                        listener.onWordKept(word, sure = true)
                        cased(word, sure = false)
                    }
                    val old = reopened ?: typed
                    // Elegir "porque" al teclear "xq" enseña una abreviatura; completar "hol" → "hola", no.
                    if (!word.startsWith(old, true)) listener.onFixed(old, word, sure = true)
                    reopened?.let { outgrown(it, word) }
                }
                done(word, again = same && accents == null)
            }
            flowing = true
            reopened = null
            draft = ""
            composing.setLength(0)
            protectedWord = null
            undone = null
            glued = false
            if (open) put(" ", null)
            autoSpace = open
        }
        refresh()
    }

    /** [word], ya en el texto, se ha elegido a mano: no se le toca una tilde, pero sí la pone a las de delante. */
    private fun picked(word: String, accents: Correction?, behind: Piece?, counted: Boolean = false) {
        lastCorrection = null
        last = behind
        if (accents != null) correct(accents, behind, counted)
        last = Piece(word, word, emptyList(), before, 0f, open = false, previous = last)
        last?.previous?.previous?.previous = null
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
            fixed != null && stands(fixed.applied + fixed.separator) -> {
                undo(fixed)
                erased = fixed.typed.length + (if (fixed.joined) fixed.separator.length else 0) to fixed.applied + fixed.separator
            }
            composing.isNotEmpty() -> {
                if (composing.length > draft.length) draft = composing.toString()
                erased = 0 to composing.takeLast(1).toString()
                composing.setLength(composing.length - 1)
                if (composing.isEmpty()) target.commit("") else target.compose(composing.toString())
                memory.erased(1)
            }
            else -> {
                // Lo que se escribió «:)» puede ser ya un emoji, y medio emoji no es nada.
                val text = target.textBefore(32).let { if (isFace(it)) target.reread(32) else it }
                val n = Graphemes.last(text)
                if (n == 0) {
                    target.sendBackspace()
                } else {
                    target.deleteBefore(n)
                    memory.erased(n)
                    gone()
                    if (!repeating) resume()
                    erased = 0 to text.takeLast(n)
                }
            }
        }
        refresh()
    }

    /** «:)», «<3»: un signo y algo pegado detrás. */
    private fun isFace(text: String): Boolean {
        val eyes = text.getOrNull(text.length - 2) ?: return false
        return !text.last().isWhitespace() && !eyes.isLetterOrDigit() && !eyes.isWhitespace() && !eyes.isSurrogate()
    }

    /** ¿Es [text] lo que hay delante? Se va a cambiar: solo si parece que sí se le pregunta a la app. */
    private fun stands(text: String) = target.textBefore(text.length) == text && target.reread(text.length) == text

    /** De la palabra que no había que tocar ya no queda nada: si se vuelve a escribir en otro sitio, es otra. */
    private fun gone() {
        protectedWord = null
        undone = null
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
        val before = target.reread(64)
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
        discount(fixed.applied.split(' '), fixed.before)
        before = fixed.before
        pending = null
        if (fixed.joined) {
            // Eran dos palabras de verdad: vuelven como estaban, ya cerradas.
            put(fixed.typed + fixed.separator, null)
            done(fixed.typed)
            return@batch
        }
        if (fixed.back > 0) {
            // Las de delante también vuelven, y ya no se tocan.
            put(fixed.typed.take(fixed.back), null)
            done(fixed.typed.take(fixed.back).trimEnd())
            last = null
        }
        decoder()?.look(before)
        composing.append(fixed.word)
        target.compose(fixed.word)
        fixed.word.forEach { memory.typed(it, null) }
        protectedWord = fixed.word
        undone = fixed
        dotted = null
    }

    /**
     * Intro, o Intro mantenida si es [held]. Con [correct], a la palabra a medias le pasa lo mismo que al pulsar
     * espacio; sin él se queda como está.
     */
    fun enter(held: Boolean = false, correct: Boolean = true) {
        var fixed: Correction? = null
        if (composing.isNotEmpty()) {
            // Primero queda escrita la palabra y después actúa Intro: si envía, el mensaje va entero.
            val segment = composing.toString()
            val start = dotted
            if (correct) target.batch {
                closeWord("\n")
                if (start != null) keepAddress(start, segment, "\n")
            } else target.finishComposing()
            fixed = lastCorrection
            keepStroke()
            leave()
            composing.setLength(0)
        }
        if (fixed == null) learn()
        forget()
        if (target.hasSelection()) memory.reset(memory.absoluteCursor)
        if (if (held) target.holdEnter() else target.enter()) {
            memory.typed('\n', null)
            // Tras un salto de línea aún se puede deshacer lo corregido; tras enviarlo, ya no.
            lastCorrection = fixed
        } else {
            learn()
            // Si ya no queda nada delante, se ha enviado: lo siguiente es otro texto.
            if (target.textBefore(1).isEmpty()) { confirm(); memory.reset(0) }
        }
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
        // De una palabra que ya estaba no se sabe quién le puso la mayúscula.
        capital = true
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

    /** Falta por pensar qué ofrecer: no se sabía qué hay escrito. */
    private var owed = false

    /** Vuelve a pensar qué ofrecer. */
    fun refresh() {
        val word = composing.toString()
        owed = word.isEmpty() && !target.ready()
        if (owed) return publish(Suggestions.NONE)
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
                word.isNotEmpty() -> decoder.suggest(word, memory.tapsBefore(word.length), before, behind = behind()?.let { nearest ->
                    val pieces = written(nearest)
                    Written(pieces.map { it.shown }, pieces.map { it.open }, pieces[0].before)
                })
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
