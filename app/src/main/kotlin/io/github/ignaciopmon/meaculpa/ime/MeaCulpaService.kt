package io.github.ignaciopmon.meaculpa.ime

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserManager
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.app.MainActivity
import io.github.ignaciopmon.meaculpa.core.FieldTraits
import io.github.ignaciopmon.meaculpa.core.Page

class MeaCulpaService : InputMethodService(), KeyboardController.Host, StripView.Listener, Desk {
    private lateinit var brain: Brain
    private lateinit var target: EditorTarget
    private lateinit var controller: KeyboardController
    private var deck: KeyboardDeck? = null
    private var stage: DeckStage? = null
    private val panels = HashMap<Place, Panel>()
    private var translation: Interpreter? = null
    private var emojiSearch: EmojiSearchBar? = null
    private var started: EditorInfo? = null
    override lateinit var editing: Editing
        private set
    private lateinit var dictation: Dictation
    private lateinit var clips: ClipStore
    private lateinit var chip: ClipChip
    private var painted: Palette? = null
    private lateinit var configuration: Configuration

    /** Los ajustes se prueban en la misma pantalla en la que se cambian: se aplican al momento. */
    private val onSetting = SharedPreferences.OnSharedPreferenceChangeListener { _, name ->
        if (name in Settings.PLACING) {
            stage?.arrange(isInputViewShown)
            dressStrip()
        } else if (name !in Settings.EMOJI_KEYS && name?.startsWith("translate") != true && isInputViewShown) {
            if (painted != palette()) restyle() else if (emojiSearch == null) resume()
            dressStrip()
        }
    }

    override fun onCreate() {
        super.onCreate()
        configuration = Configuration(resources.configuration)
        brain = Brain.get(this)
        target = EditorTarget({ currentInputConnection }, ::sendDownUpKeyEvents) { settings.enter }
        controller = KeyboardController(this, brain, target, this)
        target.onNews = { wrong -> if (isInputViewShown && translation == null) controller.reality(wrong, target.position) }
        editing = Editing({ currentInputConnection }, { target.hasSelection() })
        dictation = Dictation(this, this, object : Dictation.Listener {
            override fun onListening(on: Boolean) {
                deck?.strip?.listening = on
                // Al parar se retira ya el «Habla ahora».
                if (!on) deck?.strip?.say("", 0)
            }
            override fun onHeard(text: String, done: Boolean) = controller.dictate(text, done)
            override fun onVoiceKeyboard(id: String, subtype: InputMethodSubtype) =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) switchInputMethod(id, subtype) else switchInputMethod(id)
        })
        brain.settings.prefs.registerOnSharedPreferenceChangeListener(onSetting)
        clips = ClipStore(this, this)
        chip = ClipChip(clips, this) { deck?.strip }
        clips.observe(chip::offer)
        clips.start()
    }

    override fun onDestroy() {
        brain.settings.prefs.unregisterOnSharedPreferenceChangeListener(onSetting)
        main.removeCallbacks(nudge)
        main.removeCallbacks(prepare)
        dictation.stop()
        clips.stop()
        chip.stop()
        controller.dispose()
        super.onDestroy()
    }

    private fun palette() = Palettes.of(this, brain.settings.theme, brain.settings.wallpaper)

    /**
     * Si solo cambia el tema se repinta aquí, sin que [InputMethodService] cierre y vuelva a abrir
     * la ventana.
     */
    @SuppressLint("MissingSuperCall")
    override fun onConfigurationChanged(newConfig: Configuration) {
        val onlyTheme = configuration.diff(newConfig) and REPAINT.inv() == 0
        configuration = Configuration(newConfig)
        if (!onlyTheme) super.onConfigurationChanged(newConfig)
        if (deck != null && painted != palette()) restyle()
        if (Build.VERSION.SDK_INT >= 36 && isInputViewShown) NUDGES.forEach { main.postDelayed(nudge, it) }
    }

    /**
     * En Android 16, si el teclado se redibuja antes de que acabe la transición de cambio de tema,
     * la ventana se queda transparente. Al cambiar de tamaño, aunque sea un píxel, el sistema
     * vuelve a aplicarle la visibilidad que toca.
     */
    private val main = Handler(Looper.getMainLooper())
    private val nudge = Runnable {
        val window = window?.window ?: return@Runnable
        if (stage?.tall != true) deck?.let { it.slack = 1 - it.slack }
        // Con la ventana a pantalla completa no basta con que cambie el teclado.
        else window.setLayout(MATCH_PARENT, if (window.attributes.height == MATCH_PARENT) window.decorView.height - 1 else MATCH_PARENT)
    }

    private fun restyle() {
        setInputView(onCreateInputView())
        if (isInputViewShown) {
            resume()
            chip.offer()
        }
    }

    /** Vuelve a prepararlo todo sin salir de lo que se estaba escribiendo. */
    private fun resume() {
        dictation.stop()
        val enter = EnterKey(editor, settings.enter)
        controller.settingsChanged(target.position, enter.shown, enter.held)
        if (translation != null) typeInBar()
    }

    override fun onCreateInputView(): View {
        val palette = palette()
        painted = palette
        dictation.stop()
        endEmojiSearch()
        // El panel abierto se despide: si no, seguiría pendiente del portapapeles o del cursor.
        this.deck?.panel = null
        panels.clear()
        val deck = KeyboardDeck(this, palette)
        this.deck = deck
        deck.strip.listener = this
        // Tocar una tecla deja de escuchar, con lo oído ya escrito delante de lo que se teclee.
        deck.keys.setOnTouchListener { _, _ -> dictation.stop(); false }
        controller.view = deck.keys
        controller.strip = deck.strip
        val stage = DeckStage(this, deck, palette, settings)
        this.stage = stage
        stage.onTall = ::fitWindow
        translation?.let(::showBar)
        dressStrip()
        paintNavigationBar(palette)
        return stage
    }

    override fun setInputView(view: View) {
        super.setInputView(view)
        fitWindow()
    }

    override fun onConfigureWindow(win: Window, isFullscreen: Boolean, isCandidatesOnly: Boolean) {
        super.onConfigureWindow(win, isFullscreen, isCandidatesOnly)
        fitWindow()
    }

    /** Ajustada al teclado o, si flota o se le está cambiando el tamaño, a toda la pantalla. */
    private fun fitWindow() {
        val window = window?.window ?: return
        val stage = stage ?: return
        val height = if (stage.tall) MATCH_PARENT else WRAP_CONTENT
        window.setLayout(MATCH_PARENT, height)
        for (view in listOfNotNull(window.findViewById<View>(android.R.id.inputArea), stage)) {
            val params = view.layoutParams ?: continue
            if (params.height != height) view.layoutParams = params.apply { this.height = height }
        }
        paintNavigationBar(palette)
    }

    /** Fuera del teclado flotante, la app no se entera de que está: ni se encoge ni pierde toques. */
    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        val stage = stage?.takeIf { it.tall && it.isShown } ?: return
        val at = IntArray(2).also(stage::getLocationInWindow)
        val top = if (stage.deck.floating) window.window!!.decorView.height else at[1] + stage.contentTop
        outInsets.contentTopInsets = top
        outInsets.visibleTopInsets = top
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION
        outInsets.touchableRegion.set(stage.keyboard.apply { offset(at[0], at[1]) })
    }

    private fun dressStrip() {
        val strip = deck?.strip ?: return
        strip.vibrate = settings.vibrate
        strip.shortcuts = settings.shortcuts.take(Settings.STRIP_SIZE)
        strip.active = active
    }

    override val active get() = setOfNotNull(
        Shortcut.TRANSLATE.takeIf { translation != null },
        Shortcut.INCOGNITO.takeIf { settings.incognito },
        Shortcut.ONE_HANDED.takeIf { settings.hand != Hand.BOTH && !settings.floating },
        Shortcut.FLOATING.takeIf { settings.floating },
    )

    @Suppress("DEPRECATION")
    private fun paintNavigationBar(palette: Palette) {
        val window = window?.window ?: return
        val floating = stage?.deck?.floating == true
        window.navigationBarColor = if (floating) Color.TRANSPARENT else palette.background
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        // Flotando, detrás de los botones está la app, que irá con el tema del móvil.
        val dark = if (floating) resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES else palette.dark
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val light = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (dark) 0 else light, light)
        } else {
            val flags = window.decorView.systemUiVisibility
            window.decorView.systemUiVisibility = if (dark) flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            else flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
    }

    override fun onStartInput(info: EditorInfo, restarting: Boolean) {
        super.onStartInput(info, restarting)
        // Lo oído ya está en el campo, o se ha ido con el mensaje enviado: no hay que volver a escribirlo.
        if (restarting) dictation.leave()
        target.attach(info)
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        // Recién arrancado el proceso puede pedirse el teclado antes de saber para qué campo; en
        // cuanto se sepa, Android vuelve a llamar.
        if (info == null) return
        // La app ya ha dado por escrito lo que se estaba oyendo, o lo ha enviado: no se escribe otra vez.
        dictation.leave()
        if (painted != palette()) setInputView(onCreateInputView())
        // Al enviar un mensaje, al girar… se vuelve a empezar en el mismo campo: la traducción sigue abierta.
        val same = restarting || info === started
        started = info
        if (!same || !Interpreter.allows(info)) endTranslation(write = false)
        show(Place.KEYS)
        if (!restarting) stage?.resizing = false
        stage?.arrange(false)
        dressStrip()
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val enter = EnterKey(info, settings.enter)
        controller.start(traits(info), target.position, landscape, firstPage(info), enter.shown, enter.held)
        translation?.let { it.reattach(); typeInBar() }
        clips.look()
        if (!restarting) chip.leaveOthers()
        chip.offer()
        dictation.resume()
        main.removeCallbacks(prepare)
        main.postDelayed(prepare, QUIET_MS)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        // Lo oído ya está en el campo. Si la app lo acaba de enviar, escribirlo otra vez lo devolvería.
        dictation.leave()
        main.removeCallbacks(prepare)
        endTranslation()
        show(Place.KEYS)
        stage?.resizing = false
        controller.finish()
        super.onFinishInputView(finishingInput)
    }

    private fun traits(info: EditorInfo): FieldTraits {
        val type = info.inputType
        val isText = type and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT
        val variation = type and InputType.TYPE_MASK_VARIATION
        val isAddress = isText && variation in ADDRESSES
        val password = EditorTarget.isPassword(info)
        val asksSilence = type and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0 || type and InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE != 0
        val suggest = isText && !password && !isAddress && !asksSilence
        // Los formularios web solo quieren correcciones si las piden; los de una línea, tampoco.
        val webForm = variation == InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT && type and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT == 0
        return FieldTraits(
            suggest = suggest,
            correct = suggest && !webForm && variation != InputType.TYPE_TEXT_VARIATION_FILTER,
            learn = isText && !password && !EditorTarget.isIncognito(info),
            spaceAfterPunctuation = suggest,
            sends = info.imeOptions and EditorInfo.IME_MASK_ACTION != EditorInfo.IME_ACTION_SEARCH && variation != InputType.TYPE_TEXT_VARIATION_FILTER,
        )
    }

    private fun firstPage(info: EditorInfo) = when (info.inputType and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME -> Page.NUMBERS
        else -> Page.LETTERS
    }

    override fun onUpdateSelection(oldStart: Int, oldEnd: Int, start: Int, end: Int, composingStart: Int, composingEnd: Int) {
        super.onUpdateSelection(oldStart, oldEnd, start, end, composingStart, composingEnd)
        // Con el teclado escondido también hay que saber por dónde va el cursor.
        val foreign = target.observe(oldStart, oldEnd, start, end)
        (deck?.panel as? EditPanel)?.refresh()
        if (!isInputViewShown) return
        if (foreign) {
            // Con el traductor, lo oído está en su barra: ahí se queda, sin que lo siguiente lo sustituya.
            if (translation == null) dictation.leave() else dictation.stop()
            endEmojiSearch()
        }
        val open = translation
        if (open != null) open.observe(foreign, start, end, composingStart, composingEnd)
        else if (foreign) controller.cursorMoved(start, start != end)
    }

    /** En horizontal también se ve la app: nada de editor a pantalla completa. */
    override fun onEvaluateFullscreenMode() = false

    // --- Lo que pide el teclado -------------------------------------------------------------------

    override val settings get() = brain.settings
    override val palette get() = painted ?: palette()
    override val editor: EditorInfo? get() = currentInputEditorInfo
    override val remembers get() = !settings.incognito && editor?.let { !EditorTarget.isPassword(it) && !EditorTarget.isIncognito(it) } == true

    override fun show(place: Place) {
        val deck = deck ?: return
        dictation.stop()
        endEmojiSearch()
        deck.panel = if (place == Place.KEYS) null else panels.getOrPut(place) { create(place) }
    }

    /** Hace por adelantado los paneles que más tardan en abrirse, de uno en uno y con el teclado quieto. */
    private val prepare = object : Runnable {
        override fun run() {
            val place = HEAVY.firstOrNull { it !in panels } ?: return
            if (SystemClock.uptimeMillis() - (deck ?: return).touchedAt >= QUIET_MS) panels[place] = create(place)
            main.postDelayed(this, QUIET_MS)
        }
    }

    private fun create(place: Place): Panel = when (place) {
        Place.KEYS -> error("Las teclas no son un panel")
        Place.SHORTCUTS -> ShortcutsPanel(this, this)
        Place.CLIPBOARD -> ClipboardPanel(this, this, clips)
        Place.EDITING -> EditPanel(this, this)
        Place.EMOJI -> EmojiPanel(this, this, ::startEmojiSearch)
    }

    override fun run(shortcut: Shortcut) {
        when (shortcut) {
            Shortcut.CLIPBOARD -> show(Place.CLIPBOARD)
            Shortcut.EDIT -> show(Place.EDITING)
            Shortcut.EMOJI -> show(Place.EMOJI)
            Shortcut.TRANSLATE -> {
                show(Place.KEYS)
                translation?.close() ?: startTranslation()
            }
            Shortcut.UNDO -> {
                show(Place.KEYS)
                edit(Edit.UNDO)
                deck?.strip?.chips = listOf(
                    Chip(R.drawable.ic_undo, getString(R.string.shortcut_undo)) { edit(Edit.UNDO) },
                    Chip(R.drawable.ic_redo, getString(R.string.redo)) { edit(Edit.REDO) },
                )
            }
            Shortcut.SETTINGS -> openApp(null)
            Shortcut.THEME -> openApp(MainActivity.LOOK)
            Shortcut.ONE_HANDED -> {
                show(Place.KEYS)
                val on = settings.floating || settings.hand == Hand.BOTH
                settings.floating = false
                settings.hand = if (on) settings.lastHand else Hand.BOTH
            }
            Shortcut.RESIZE -> {
                show(Place.KEYS)
                stage?.resizing = true
            }
            Shortcut.FLOATING -> {
                show(Place.KEYS)
                settings.floating = !settings.floating
            }
            Shortcut.INCOGNITO -> {
                show(Place.KEYS)
                settings.incognito = !settings.incognito
                say(getString(if (settings.incognito) R.string.incognito_on else R.string.incognito_off))
            }
            Shortcut.KEYBOARDS -> switchKeyboard()
        }
    }

    override fun edit(action: Edit) {
        if (action != Edit.SELECT) {
            // La palabra a medias se da por escrita: si siguiera en curso, lo pegado se mezclaría con ella.
            deck?.keys?.flush()
            // Copiar, deshacer, mover el cursor… es sobre el texto de la app: lo traducido se da por escrito.
            translation?.restart() ?: controller.settle(target.position)
        }
        editing.perform(action)
        target.doubt()
    }
    override fun insert(text: String) = controller.insert(text)
    override fun backspace(repeating: Boolean) {
        val opened = translation.takeIf { deck?.panel is EditPanel } ?: return controller.onBackspace(repeating)
        // Traduciendo, las teclas borran en la barra; el panel de editar, en la app, como sus demás botones.
        opened.restart()
        target.sendBackspace()
    }
    override fun say(text: String) { deck?.strip?.say(text) }

    override fun launch(intent: Intent) {
        // Antes del primer desbloqueo todavía no se puede abrir ninguna app.
        if (!getSystemService(UserManager::class.java).isUserUnlocked) return
        requestHideSelf(0)
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun openApp(section: String?) = launch(
        // Igual que desde el icono: si la app ya está abierta, vuelve a ella en vez de duplicarla.
        Intent.makeMainActivity(ComponentName(this, MainActivity::class.java))
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.SECTION, section),
    )

    // --- Traducir ----------------------------------------------------------------------------------

    private fun startTranslation() {
        val info = editor ?: return
        if (!Interpreter.allows(info)) return say(getString(R.string.translate_not_here))
        // Los idiomas bajados están cifrados hasta el primer desbloqueo.
        if (!getSystemService(UserManager::class.java).isUserUnlocked) return say(getString(R.string.translate_locked))
        val opened = Interpreter(target, Translator.of(this), settings, { Triple(editor, target.position, target.hasSelection()) }) {
            if (translation == null && emojiSearch == null && isInputViewShown) controller.cursorMoved(target.position, false)
        }
        translation = opened
        opened.listener = object : Interpreter.Listener {
            override fun onChange() {
                (deck?.bar as? TranslateBar)?.refresh()
                if (emojiSearch != null) return
                // Con una frase a medias, Intro la da por buena; enviar es la siguiente, con la traducción ya a la vista.
                val enter = EnterKey(editor, settings.enter).takeIf { opened.field.text.isBlank() }
                deck?.keys?.enterAction = enter?.shown ?: EnterAction.DONE
                deck?.keys?.enterHeld = enter?.held
            }
            override fun onFieldMoved() {
                if (emojiSearch != null) return
                dictation.leave()
                controller.cursorMoved(opened.field.cursor, false)
            }
            override fun onLanguages() = typeInBar()
            override fun onClosed() = endTranslation()
        }
        showBar(opened)
        typeInBar()
        dressStrip()
    }

    private fun showBar(opened: Interpreter) {
        deck?.bar = TranslateBar(this, this, opened) { panel -> if (panel == null) show(Place.KEYS) else deck?.panel = panel }
            .also { it.onTouched = { dictation.stop(); onStripTouched() } }
    }

    /** Lo que se teclea va a la barra, y de ahí sale traducido hacia la app. */
    private fun typeInBar() {
        val opened = translation ?: return
        controller.redirect(opened.field, known = opened.from in settings.languages)
        opened.listener?.onFieldMoved()
        opened.listener?.onChange()
    }

    private fun endTranslation(write: Boolean = true) {
        val closed = translation ?: return
        // Si mientras acababa se ha abierto el buscador de emojis, ese sitio, las teclas y el dictado son suyos.
        if (emojiSearch == null) dictation.leave()
        translation = null
        closed.listener = null
        closed.finish(write)
        if (deck?.panel is LanguagePanel) show(Place.KEYS)
        if (emojiSearch == null) {
            deck?.bar = null
            controller.redirect(null, target.position)
        }
        dressStrip()
    }

    /** Las teclas vuelven y escriben en el buscador; lo que se elige va a la app. */
    private fun startEmojiSearch() {
        show(Place.KEYS)
        val bar = EmojiSearchBar(this, this, object : EmojiSearchBar.Listener {
            override fun onFound(emoji: String) = (translation?.field ?: target).commit(emoji)
            override fun onClearSearch() {
                dictation.leave()
                emojiSearch?.let { controller.redirect(it.field, learn = false) }
            }
            override fun onCloseSearch() { onStripTouched(); show(Place.EMOJI) }
        })
        emojiSearch = bar
        deck?.bar = bar
        controller.redirect(bar.field, learn = false)
        deck?.keys?.enterAction = EnterAction.SEARCH
        deck?.keys?.enterHeld = null
    }

    private fun endEmojiSearch() {
        if (emojiSearch == null) return
        emojiSearch = null
        deck?.bar = null
        val opened = translation ?: return controller.redirect(null, target.position)
        showBar(opened)
        typeInBar()
    }

    // --- La tira y las teclas ---------------------------------------------------------------------

    override fun onStripTouched() = deck?.keys?.flush() ?: Unit
    override fun onMenu() = show(if (deck?.panel == null) Place.SHORTCUTS else Place.KEYS)
    override fun onMic() {
        // Con una palabra a medias, la tira enseñaría sus sugerencias en vez de «Habla ahora».
        controller.dictate("", false)
        dictation.toggle()
    }
    override fun onShortcut(shortcut: Shortcut) = run(shortcut)
    override fun onPick(word: String) = controller.pick(word)
    override fun onHoldWord(word: String) {
        val strip = deck?.strip ?: return
        strip.chips = listOf(
            Chip(R.drawable.ic_delete, getString(R.string.hide_word, word)) { strip.chips = emptyList(); controller.hide(word) },
            Chip(R.drawable.ic_close, getString(R.string.cancel)) { strip.chips = emptyList() },
        )
    }

    override fun onHoldShortcut(shortcut: Shortcut) {
        show(Place.SHORTCUTS)
        (deck?.panel as? ShortcutsPanel)?.customize()
    }

    override fun openEmoji() = show(Place.EMOJI)
    override fun switchKeyboard() = getSystemService(InputMethodManager::class.java).showInputMethodPicker()

    override fun moveCursor(by: Int) {
        (emojiSearch?.field ?: translation?.field)?.let { if (it.moveCursor(by)) controller.cursorMoved(it.cursor, false); return }
        if (target.moveCursor(by)) controller.cursorMoved(target.position, false)
    }

    private companion object {
        /** La transición dura menos de medio segundo, pero en un móvil ocupado puede tardar más. */
        val NUDGES = longArrayOf(600, 1_500, 4_000)

        val HEAVY = listOf(Place.EMOJI, Place.SHORTCUTS)
        /** Sin tocar nada este rato, no se está escribiendo. */
        const val QUIET_MS = 1_500L

        /** Claro u oscuro, y los colores del fondo de pantalla, que Android cambia como recursos. */
        const val REPAINT = ActivityInfo.CONFIG_UI_MODE or Int.MIN_VALUE

        val ADDRESSES = setOf(
            InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
        )
    }
}
