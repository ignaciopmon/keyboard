package io.github.ignaciopmon.meaculpa.ime

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Trace
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.core.Before
import io.github.ignaciopmon.meaculpa.core.Blame
import io.github.ignaciopmon.meaculpa.core.Decoder
import io.github.ignaciopmon.meaculpa.core.FieldTraits
import io.github.ignaciopmon.meaculpa.core.Geometry
import io.github.ignaciopmon.meaculpa.core.InputListener
import io.github.ignaciopmon.meaculpa.core.InputLogic
import io.github.ignaciopmon.meaculpa.core.Key
import io.github.ignaciopmon.meaculpa.core.KeyKind
import io.github.ignaciopmon.meaculpa.core.KeyLayout
import io.github.ignaciopmon.meaculpa.core.Layouts
import io.github.ignaciopmon.meaculpa.core.Letters
import io.github.ignaciopmon.meaculpa.core.LocalField
import io.github.ignaciopmon.meaculpa.core.Page
import io.github.ignaciopmon.meaculpa.core.Route
import io.github.ignaciopmon.meaculpa.core.Suggestions
import io.github.ignaciopmon.meaculpa.core.Tap
import io.github.ignaciopmon.meaculpa.core.TextTarget
import io.github.ignaciopmon.meaculpa.core.Trail
import io.github.ignaciopmon.meaculpa.core.TypingMemory

/** Une el dibujo, la escritura y lo aprendido. No sabe nada de servicios de Android. */
class KeyboardController(
    private val context: Context,
    private val brain: Brain,
    private val app: TextTarget,
    private val host: Host,
) : KeyboardView.Listener, InputListener {
    interface Host {
        fun openEmoji()
        fun switchKeyboard()
        fun moveCursor(by: Int)
    }

    private val settings = brain.settings
    private val target = Route(app)
    private var profile = brain.portrait
    private var letters: KeyLayout = Layouts.of(Page.LETTERS, settings.numberRow, settings.emojiKey)
    private var layouts = mapOf(Page.LETTERS to letters)
    /** Con qué ajustes se han hecho [layouts]. */
    private var laidOut: Pair<Boolean, Boolean>? = null
    private var page = Page.LETTERS
    private var geometry = Geometry(letters)
    private var lettersGeometry = geometry
    /** Tu puntería, se muevan o no las teclas. */
    private var aim = geometry
    private var decoder: Decoder? = null
    /** Se crea con el primer trazo: a quien no desliza no le cuesta nada. */
    private var reader: ((Trail, Int, Boolean) -> List<String>)? = null
    private var memory = newMemory()
    private var logic = InputLogic(target, memory, this) { decoder }
    private var symbolTyped = false
    private var knownTaps = 0
    private var knownBlames = 0
    private var apology = 0
    private var lastStart: Start? = null
    /** Lo que cuesta creer en cada letra por lo que se va escribiendo. */
    private var odds: FloatArray? = null
    /** Queda por poner al día lo aprendido con la última palabra. */
    private var behind = false
    private val lesson = Runnable { catchUp() }
    private val main = Handler(Looper.getMainLooper())
    private val onBrainChange = fun() {
        if (learning) return
        // Menos toques que antes: se ha pulsado "Olvidar mis pulgares".
        if (profile.stats.taps < knownTaps) {
            logic.forgetTouches()
            knownTaps = profile.stats.taps
            knownBlames = profile.stats.blames
            takeAim()
            show(animate = settings.molded)
        } else aim = profile.geometry(letters)
        rebuildDecoder()
    }

    private class Start(val traits: FieldTraits, val landscape: Boolean, val page: Page, val action: EnterAction, val held: EnterAction?)

    var view: KeyboardView? = null
        set(value) {
            field = value
            keySize = null
            value?.listener = this
            value?.onKeySize = ::fitKeys
        }
    var strip: StripView? = null
    /** Lo que miden, en dp, las teclas de [view]. */
    private var keySize: Pair<Float, Float>? = null

    init {
        brain.observe(onBrainChange)
        brain.onMix = ::rebuildDecoder
    }

    fun dispose() {
        catchUp()
        brain.ignore(onBrainChange)
        brain.onMix = {}
    }

    /** Lo aprendido se mide en teclas: si cambian de tamaño, hay que pasarlo a las nuevas. */
    private fun fitKeys(widthDp: Float, heightDp: Float) {
        keySize = widthDp to heightDp
        if (!profile.fitTo(widthDp, heightDp)) return
        takeAim()
        if (page == Page.LETTERS) show(animate = false)
        rebuildDecoder()
    }

    private fun newMemory() = TypingMemory({ letters }, profile.model, profile.stats)

    /**
     * [action] es lo que hará Intro, y [held], lo que hará al mantenerla pulsada. Con [offer], si el cursor está al
     * final de una palabra se ofrece cambiarla.
     */
    fun start(
        traits: FieldTraits, cursor: Int, landscape: Boolean, firstPage: Page,
        action: EnterAction, held: EnterAction? = null, offer: Boolean = true,
    ) {
        view?.dropGlide()
        logic.abandon(cursor)
        catchUp(redo = false)
        lastStart = Start(traits, landscape, firstPage, action, held)
        // Recién arrancado, lo personal llega con los diccionarios: sin ellos no sirve de nada.
        if (brain.sources.isNotEmpty()) brain.ensurePersonal()
        profile = brain.profile(landscape)
        // El entrenamiento, con sus teclas a todo lo ancho, puede haberlo pasado a otra medida.
        keySize?.let { (width, height) -> profile.fitTo(width, height) }
        // Han pasado unos segundos o unas horas: quizá ya no se coge el móvil igual.
        profile.model.posture.fade(0.5)
        val keys = settings.numberRow to settings.emojiKey
        if (keys != laidOut) {
            layouts = Page.entries.associateWith { Layouts.of(it, keys.first, keys.second) }
            letters = layouts.getValue(Page.LETTERS)
            laidOut = keys
        }
        memory = newMemory()
        logic = InputLogic(target, memory, this) { decoder }
        knownTaps = profile.stats.taps
        knownBlames = profile.stats.blames
        page = firstPage
        view?.apply {
            enterAction = action
            enterHeld = held
            dress(settings)
            spaceLabel = languageLabel()
        }
        takeAim()
        rebuildDecoder()
        show(animate = false)
        logic.start(
            FieldTraits(
                // Para corregir hace falta seguir la palabra aunque no se enseñen sugerencias.
                suggest = traits.suggest && (settings.suggest || settings.correct),
                correct = traits.correct && settings.correct,
                learn = traits.learn && !settings.incognito,
                spaceAfterPunctuation = traits.spaceAfterPunctuation,
                predict = settings.predict && settings.suggest,
                glide = traits.suggest && settings.glide,
                sends = traits.sends,
            ),
            cursor, offer,
        )
        view?.glides = logic.traits.glide
        updateShift(keepLock = false)
    }

    /** Han cambiado los ajustes con el teclado abierto; uno de ellos puede ser lo que hace Intro. */
    fun settingsChanged(cursor: Int, action: EnterAction? = lastStart?.action, held: EnterAction? = lastStart?.held) {
        val last = lastStart ?: return
        start(last.traits, cursor, last.landscape, page, action ?: last.action, held, offer = false)
        lastStart = Start(last.traits, last.landscape, last.page, action ?: last.action, held)
    }

    /**
     * Lo que se teclea pasa a escribirse en [field] en vez de en la app; con null, vuelve a la app,
     * con el cursor en [cursor]. Sin [known], está en un idioma que el teclado no conoce: ni sugiere,
     * ni corrige, ni aprende. Sin [learn], lo que se escribe no se guarda.
     */
    fun redirect(field: LocalField?, cursor: Int = 0, known: Boolean = true, learn: Boolean = true) {
        view?.dropGlide()
        logic.finish()
        target.to = field ?: app
        val last = lastStart
        if (field == null) {
            // Para buscar un emoji desde un campo de números se han sacado las letras.
            if (last?.page == Page.NUMBERS) page = Page.NUMBERS
            if (last != null) settingsChanged(cursor)
            return
        }
        logic.start(
            FieldTraits(
                suggest = known && (settings.suggest || settings.correct),
                correct = known && settings.correct,
                learn = learn && known && last?.traits?.learn != false && !settings.incognito,
                glide = known && settings.glide,
            ),
            field.cursor,
        )
        view?.glides = logic.traits.glide
        turn(Page.LETTERS)
        updateShift(keepLock = false)
    }

    fun finish() {
        view?.dropGlide()
        logic.finish()
        catchUp()
        brain.saveNow()
    }

    fun cursorMoved(position: Int, selection: Boolean) {
        logic.cursorMoved(position, selection)
        updateShift()
    }

    /** Da por escrita la palabra en curso, sin volver a abrirla: se va a mover el cursor o a cambiar el texto. */
    fun settle(cursor: Int) = logic.cursorMoved(cursor, selection = true)

    /** Ya se sabe qué hay escrito en la app; con [wrong], no era lo que se creía. */
    fun reality(wrong: Boolean, position: Int) {
        if (target.to !== app) return
        logic.reality(wrong, position)
        // Llega sin que se haya pulsado nada: si entre tanto se ha tocado la mayúscula, manda quien escribe.
        if (view?.shift == offered) updateShift()
    }

    private fun languageLabel(): String {
        val names = context.resources.getStringArray(R.array.language_names)
        val chosen = Settings.LANGUAGES.withIndex().filter { it.value in settings.languages }
        return if (chosen.size == 1) names[chosen[0].index] else chosen.joinToString(" • ") { it.value.uppercase() }
    }

    private fun takeAim() {
        aim = profile.geometry(letters)
        lettersGeometry = if (settings.adapt) aim else Geometry(letters)
    }

    private fun geometryOf(layout: KeyLayout) = if (settings.adapt) profile.geometry(layout) else Geometry(layout)

    private fun show(animate: Boolean) {
        geometry = if (page == Page.LETTERS) lettersGeometry else geometryOf(layouts.getValue(page))
        view?.setGeometry(geometry, animate)
        lean()
    }

    /** Fuera de las letras, esas casillas son otras teclas: ahí manda solo el dedo. */
    private fun lean() { view?.odds = odds.takeIf { page == Page.LETTERS } }

    private fun rebuildDecoder() {
        reader = null
        redecode()
    }

    private fun redecode() {
        decoder = brain.sources.takeIf { it.isNotEmpty() }?.let { Decoder(aim, it, brain.untouchable, brain.habits, brain.unwanted, brain.chat) }
    }

    private fun turn(to: Page) {
        page = to
        symbolTyped = false
        show(animate = false)
    }

    fun showLetters() = turn(Page.LETTERS)

    private fun updateShift(keepLock: Boolean = true) {
        val view = view ?: return
        if (keepLock && view.shift == Shift.LOCK || view.shiftHeld) return
        guessed = !target.ready()
        offered = if (target.wantsCapital()) Shift.ON else Shift.OFF
        view.shift = offered
    }

    /** La mayúscula que puso el teclado por su cuenta, y si fue sin saber todavía qué hay delante. */
    private var offered = Shift.OFF
    private var guessed = false

    /**
     * Si se empieza a escribir antes de que la app haya contestado, la mayúscula que se ve es una suposición: para
     * acertar hay que esperar. Devuelve true si no era esa.
     */
    private fun misguessed(): Boolean {
        val guess = offered
        if (!guessed || view?.shift != guess) return false
        target.textBefore(1)
        updateShift()
        return view?.shift != guess
    }

    // --- Pulsaciones --------------------------------------------------------------------------

    /** Al escribir, las fichas de la tira (lo copiado, deshacer…) ya no vienen a cuento. */
    private fun dropChips() { strip?.chips = emptyList() }

    override fun onChar(key: Key, text: String, x: Float, y: Float, direct: Boolean) {
        Trace.beginSection("MC tecla")
        dropChips()
        val tap = if (page == Page.LETTERS && !direct) Tap(x, y, key.id) else null
        val typed = if (!misguessed() || direct) text else if (view?.shift == Shift.ON) KeyboardView.upper(text) else text.lowercase()
        logic.type(typed, tap, SystemClock.uptimeMillis())
        if (page == Page.SYMBOLS || page == Page.SYMBOLS_MORE) {
            // Tras un símbolo y un espacio, lo normal es seguir con letras.
            if (key.kind == KeyKind.SPACE && symbolTyped) turn(Page.LETTERS) else if (key.kind == KeyKind.CHAR) symbolTyped = true
        }
        updateShift()
        Trace.endSection()
    }

    fun typeEmoji(emoji: String) = logic.type(emoji, null, SystemClock.uptimeMillis())

    fun insert(text: String) {
        dropChips()
        logic.insert(text)
        updateShift()
    }

    fun dictate(text: String, done: Boolean) {
        logic.dictate(text, done)
        if (done) updateShift()
    }

    override fun onBackspace(repeating: Boolean) {
        Trace.beginSection("MC borrar")
        dropChips()
        logic.backspace(repeating)
        updateShift()
        Trace.endSection()
    }

    override fun onDeleteWord() {
        logic.deleteWord()
        updateShift()
    }

    // --- Deslizar -----------------------------------------------------------------------------------

    private fun read(trail: Trail, live: Boolean): List<String> {
        val read = reader ?: brain.sources.takeIf { it.isNotEmpty() }
            ?.let { GlideEngine.current.reader(letters, it, profile.strokes, brain.unwanted) }?.also { reader = it }
        return read?.invoke(trail, READINGS, live).orEmpty()
    }

    override fun onGlideStart() {
        dropChips()
        logic.aim()
    }

    override fun onGliding(trail: Trail) {
        if (!settings.suggest) return
        val words = read(trail, live = true).ifEmpty { return }
        val case = when (view?.shift) { Shift.LOCK -> "XX"; Shift.ON -> "X"; else -> "x" }
        val shown = words.map { Letters.matchCase(it, case) }
        strip?.suggestions = Suggestions(shown[0], shown.drop(1), null)
    }

    override fun onGlide(trail: Trail, short: Boolean): Boolean {
        val words = read(trail, live = false)
        // Un roce que se lee como «a» o como «y» es que se ha tocado esa letra.
        if (words.isEmpty() || short && words[0].length == 1) {
            logic.aimless()
            return false
        }
        misguessed()
        logic.glide(words, trail, view?.shift == Shift.ON, view?.shift == Shift.LOCK, SystemClock.uptimeMillis())
        updateShift()
        return true
    }

    override fun onGlideCancel() = logic.aimless()

    override fun onSweep(words: Int) = logic.sweep(words)

    override fun onSweepDone() {
        logic.sweepDone()
        updateShift()
    }

    override fun onShift(shift: Shift) = Unit

    override fun onKey(key: Key) {
        when (key.kind) {
            KeyKind.ENTER -> enter(held = false)
            KeyKind.EMOJI -> host.openEmoji()
            KeyKind.PAGE -> turn(
                when {
                    key.id == "pad" -> Page.NUMBERS
                    key.id == "page" && page == Page.LETTERS -> Page.SYMBOLS
                    key.id == "page" -> Page.LETTERS
                    page == Page.SYMBOLS -> Page.SYMBOLS_MORE
                    else -> Page.SYMBOLS
                },
            )
            else -> Unit
        }
    }

    override fun onEnterHeld() = enter(held = true)

    private fun enter(held: Boolean) {
        dropChips()
        val action = if (held) view?.enterHeld else view?.enterAction
        // En un mensaje o una nota, la última palabra es una más. Al buscar o rellenar una casilla vale lo que se ve.
        val prose = view?.enterHeld != null
        logic.enter(held, correct = prose && (action == EnterAction.SEND || action == EnterAction.NEW_LINE))
        updateShift()
    }

    override fun onEmoji() = host.openEmoji()

    fun pick(word: String) {
        logic.pick(word)
        updateShift()
    }

    /** Quita [word] de las sugerencias. */
    fun hide(word: String) {
        brain.hideWord(word)
        logic.hide(word)
    }

    override fun onSwitchKeyboard() = host.switchKeyboard()
    override fun onMoveCursor(by: Int) = host.moveCursor(by)

    // --- Aprendizaje ------------------------------------------------------------------------------

    override fun onSuggestions(suggestions: Suggestions) {
        strip?.suggestions = if (settings.suggest) suggestions else Suggestions.NONE
        // Lo que se va escribiendo ayuda a leer el dedo solo cuando ya se le está ayudando con lo aprendido.
        odds = if (settings.adapt) suggestions.odds else null
        lean()
    }

    override fun onLearned(blames: List<Blame>) {
        val stats = profile.stats
        if (stats.taps == knownTaps && stats.blames == knownBlames) return
        knownTaps = stats.taps
        knownBlames = stats.blames
        if (blames.isNotEmpty() && settings.confess) {
            strip?.say(apologyFor(blames.last()))
            if (settings.molded || settings.footprints) view?.confess(blames)
        }
        if (behind) return
        behind = true
        // Esto pasa al empezar cada palabra: primero, que se vea la letra que se acaba de pulsar.
        val view = view?.takeIf { it.isAttachedToWindow } ?: return catchUp()
        view.postOnAnimation { main.post(lesson) }
    }

    /** Pone al día teclas y decodificador con lo aprendido; sin [redo], solo lo apunta, porque se van a rehacer de todas formas. */
    private fun catchUp(redo: Boolean = true) {
        if (!behind) return
        behind = false
        Trace.beginSection("MC aprender")
        if (redo) {
            takeAim()
            // Con las teclas rectas no hay nada que ver moverse.
            if (page == Page.LETTERS) show(animate = settings.molded)
            redecode()
        }
        learning = true
        brain.learned(profile)
        learning = false
        Trace.endSection()
    }

    /** El aviso de que ha cambiado lo aprendido es nuestro. */
    private var learning = false

    private fun apologyFor(blame: Blame): String {
        val lines = context.resources.getStringArray(R.array.apologies)
        return lines[apology++ % lines.size].format(name(blame.typed), name(blame.meant))
    }

    private fun name(c: Char) = if (c == ' ') context.getString(R.string.space_name) else "«${c.lowercaseChar()}»"

    override fun onWordKept(word: String) = brain.keepWord(word)
    override fun onWordKept(word: String, sure: Boolean) = brain.keepWord(word, sure)
    override fun onCased(word: String, sure: Boolean) = brain.cased(word, sure)
    override fun onWordDone(word: String, before: Before) = brain.saw(word, before)
    override fun onWordUndone(word: String, before: Before) = brain.unsaw(word, before)
    override fun onWordOutgrown(word: String) = brain.notWord(word)
    override fun onCorrectionRejected(word: String, offered: String) = brain.neverCorrect(word, offered)
    override fun onCorrectionKept(typed: String, applied: String) = brain.kept(typed, applied)
    override fun onFixed(typed: String, meant: String, sure: Boolean) = brain.fixed(typed, meant, sure)

    override fun onGlided(word: String, trail: Trail) {
        GlideEngine.current.teach(trail, word, letters, profile.strokes)
        reader = null
        brain.traced(profile)
    }

    private companion object {
        /** La elegida, las dos que caben a sus lados y otra por si se quita alguna. */
        const val READINGS = 4
    }
}
