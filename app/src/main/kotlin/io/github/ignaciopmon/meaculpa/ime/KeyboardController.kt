package io.github.ignaciopmon.meaculpa.ime

import android.content.Context
import android.os.SystemClock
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
    private var page = Page.LETTERS
    private var geometry = Geometry(letters)
    private var lettersGeometry = geometry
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
    private val onBrainChange = {
        // Menos toques que antes: se ha pulsado "Olvidar mis pulgares".
        if (profile.stats.taps < knownTaps) {
            logic.forgetTouches()
            knownTaps = profile.stats.taps
            knownBlames = profile.stats.blames
            lettersGeometry = geometryOf(letters)
            show(animate = true)
        }
        rebuildDecoder()
    }

    private class Start(val traits: FieldTraits, val landscape: Boolean, val page: Page, val action: EnterAction)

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
        brain.ignore(onBrainChange)
        brain.onMix = {}
    }

    /** Lo aprendido se mide en teclas: si cambian de tamaño, hay que pasarlo a las nuevas. */
    private fun fitKeys(widthDp: Float, heightDp: Float) {
        keySize = widthDp to heightDp
        if (!profile.fitTo(widthDp, heightDp)) return
        lettersGeometry = geometryOf(letters)
        if (page == Page.LETTERS) show(animate = false)
        rebuildDecoder()
    }

    private fun newMemory() = TypingMemory({ letters }, profile.model, profile.stats)

    fun start(traits: FieldTraits, cursor: Int, landscape: Boolean, firstPage: Page, action: EnterAction) {
        view?.dropGlide()
        logic.abandon()
        lastStart = Start(traits, landscape, firstPage, action)
        brain.ensurePersonal()
        profile = brain.profile(landscape)
        // El entrenamiento, con sus teclas a todo lo ancho, puede haberlo pasado a otra medida.
        keySize?.let { (width, height) -> profile.fitTo(width, height) }
        // Han pasado unos segundos o unas horas: quizá ya no se coge el móvil igual.
        profile.model.posture.fade(0.5)
        letters = Layouts.of(Page.LETTERS, settings.numberRow, settings.emojiKey)
        layouts = Page.entries.associateWith { if (it == Page.LETTERS) letters else Layouts.of(it, settings.numberRow, settings.emojiKey) }
        memory = newMemory()
        logic = InputLogic(target, memory, this) { decoder }
        knownTaps = profile.stats.taps
        knownBlames = profile.stats.blames
        page = firstPage
        view?.apply {
            enterAction = action
            dress(settings)
            spaceLabel = languageLabel()
        }
        lettersGeometry = geometryOf(letters)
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
            ),
            cursor,
        )
        view?.glides = logic.traits.glide
        updateShift(keepLock = false)
    }

    /** Han cambiado los ajustes con el teclado abierto. */
    fun settingsChanged(cursor: Int) {
        val last = lastStart ?: return
        start(last.traits, cursor, last.landscape, page, last.action)
        lastStart = last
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
        brain.saveNow()
    }

    fun cursorMoved(position: Int, selection: Boolean) {
        logic.cursorMoved(position, selection)
        updateShift()
    }

    /** Da por escrita la palabra en curso, sin volver a abrirla: se va a mover el cursor o a cambiar el texto. */
    fun settle(cursor: Int) = logic.cursorMoved(cursor, selection = true)

    private fun languageLabel(): String {
        val names = context.resources.getStringArray(R.array.language_names)
        val chosen = Settings.LANGUAGES.withIndex().filter { it.value in settings.languages }
        return if (chosen.size == 1) names[chosen[0].index] else chosen.joinToString(" · ") { it.value.uppercase() }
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
        // El decodificador usa siempre tu puntería real, aunque las teclas no se muevan.
        reader = null
        decoder = brain.sources.takeIf { it.isNotEmpty() }?.let { Decoder(profile.geometry(letters), it, brain.untouchable, brain.habits, brain.unwanted, brain.chat) }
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
        view.shift = if (target.wantsCapital()) Shift.ON else Shift.OFF
    }

    // --- Pulsaciones --------------------------------------------------------------------------

    /** Al escribir, las fichas de la tira (lo copiado, deshacer…) ya no vienen a cuento. */
    private fun dropChips() { strip?.chips = emptyList() }

    override fun onChar(key: Key, text: String, x: Float, y: Float, direct: Boolean) {
        dropChips()
        val tap = if (page == Page.LETTERS && !direct) Tap(x, y, key.id) else null
        logic.type(text, tap, SystemClock.uptimeMillis())
        if (page == Page.SYMBOLS || page == Page.SYMBOLS_MORE) {
            // Tras un símbolo y un espacio, lo normal es seguir con letras.
            if (key.kind == KeyKind.SPACE && symbolTyped) turn(Page.LETTERS) else if (key.kind == KeyKind.CHAR) symbolTyped = true
        }
        updateShift()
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
        dropChips()
        logic.backspace(repeating)
        updateShift()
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
            KeyKind.ENTER -> {
                dropChips()
                logic.enter()
                updateShift()
            }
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
        lettersGeometry = geometryOf(letters)
        if (page == Page.LETTERS) show(animate = true)
        if (blames.isNotEmpty() && settings.confess) {
            strip?.say(apologyFor(blames.last()))
            if (settings.molded || settings.footprints) view?.confess(blames)
        }
        brain.learned(profile)
    }

    private fun apologyFor(blame: Blame): String {
        val lines = context.resources.getStringArray(R.array.apologies)
        return lines[apology++ % lines.size].format(name(blame.typed), name(blame.meant))
    }

    private fun name(c: Char) = if (c == ' ') context.getString(R.string.space_name) else "«${c.lowercaseChar()}»"

    override fun onWordKept(word: String) = brain.keepWord(word)
    override fun onWordDone(word: String, before: Before) = brain.saw(word, before)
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
