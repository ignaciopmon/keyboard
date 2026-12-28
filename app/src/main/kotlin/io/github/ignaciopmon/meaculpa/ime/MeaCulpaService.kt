package io.github.ignaciopmon.meaculpa.ime

import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.UserManager
import android.text.InputType
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import io.github.ignaciopmon.meaculpa.app.MainActivity
import io.github.ignaciopmon.meaculpa.core.FieldTraits
import io.github.ignaciopmon.meaculpa.core.Page

class MeaCulpaService : InputMethodService(), KeyboardController.Host, EmojiView.Listener {
    private lateinit var brain: Brain
    private lateinit var target: EditorTarget
    private lateinit var controller: KeyboardController
    private var keyboard: KeyboardView? = null
    private var emoji: EmojiView? = null
    private var look = ""

    /** Los ajustes se prueban en la misma pantalla en la que se cambian: se aplican al momento. */
    private val onSetting = SharedPreferences.OnSharedPreferenceChangeListener { _, name ->
        if (name != Settings.EMOJI && isInputViewShown) controller.settingsChanged(target.position)
    }

    override fun onCreate() {
        super.onCreate()
        brain = Brain.get(this)
        target = EditorTarget({ currentInputConnection }, ::sendDownUpKeyEvents)
        controller = KeyboardController(this, brain, target, this)
        brain.settings.prefs.registerOnSharedPreferenceChangeListener(onSetting)
    }

    override fun onDestroy() {
        brain.settings.prefs.unregisterOnSharedPreferenceChangeListener(onSetting)
        controller.dispose()
        super.onDestroy()
    }

    private fun currentLook() = with(brain.settings) { "$theme $wallpaper ${resources.configuration.uiMode}" }

    override fun onCreateInputView(): View {
        val palette = Palettes.of(this, brain.settings.theme, brain.settings.wallpaper)
        look = currentLook()
        val keys = KeyboardView(this, palette)
        val panel = EmojiView(this, palette, brain.settings).apply { visibility = View.GONE }
        panel.listener = this
        keyboard = keys
        emoji = panel
        controller.view = keys
        paintNavigationBar(palette)
        return object : FrameLayout(this) {
            // Si se crea con la ventana ya abierta (otro tema), nadie le dice cuánto mide la barra.
            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                requestApplyInsets()
            }

            // El panel de emojis ocupa justo el sitio del teclado para que nada salte.
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                keys.measure(widthSpec, heightSpec)
                super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(keys.measuredHeight, MeasureSpec.EXACTLY))
            }
        }.apply {
            addView(keys)
            addView(panel)
            setOnApplyWindowInsetsListener { _, insets ->
                val bottom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    insets.getInsets(WindowInsets.Type.systemBars()).bottom
                } else {
                    @Suppress("DEPRECATION") insets.systemWindowInsetBottom
                }
                keys.bottomInset = bottom
                panel.bottomInset = bottom
                insets
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun paintNavigationBar(palette: Palette) {
        val window = window?.window ?: return
        window.navigationBarColor = palette.background
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val light = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (palette.dark) 0 else light, light)
        } else {
            val flags = window.decorView.systemUiVisibility
            window.decorView.systemUiVisibility = if (palette.dark) flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            else flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
    }

    override fun onStartInput(info: EditorInfo, restarting: Boolean) {
        super.onStartInput(info, restarting)
        target.attach(info)
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        if (look != currentLook()) setInputView(onCreateInputView())
        onLetters()
        emoji?.remembers = !EditorTarget.isPassword(info) && !EditorTarget.isIncognito(info)
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        controller.start(traits(info), target.position, landscape, firstPage(info), EditorTarget.action(info))
    }

    override fun onFinishInputView(finishingInput: Boolean) {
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
        if (foreign && isInputViewShown) controller.cursorMoved(start, start != end)
    }

    /** En horizontal también se ve la app: nada de editor a pantalla completa. */
    override fun onEvaluateFullscreenMode() = false

    // --- Lo que pide el teclado -------------------------------------------------------------------

    override fun openSettings() {
        // Antes del primer desbloqueo la app todavía no se puede abrir.
        if (!getSystemService(UserManager::class.java).isUserUnlocked) return
        requestHideSelf(0)
        // Igual que desde el icono: si la app ya está abierta, vuelve a ella en vez de duplicarla.
        startActivity(
            Intent.makeMainActivity(ComponentName(this, MainActivity::class.java)).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP,
            ),
        )
    }

    override fun openEmoji() {
        emoji?.open()
        emoji?.visibility = View.VISIBLE
        keyboard?.visibility = View.INVISIBLE
    }

    override fun switchKeyboard() = getSystemService(InputMethodManager::class.java).showInputMethodPicker()

    override fun moveCursor(by: Int) {
        if (target.moveCursor(by)) controller.cursorMoved(target.position, false)
    }

    override fun onEmoji(emoji: String) = controller.typeEmoji(emoji)
    override fun onBackspace(repeating: Boolean) = controller.onBackspace(repeating)

    override fun onLetters() {
        emoji?.visibility = View.GONE
        keyboard?.visibility = View.VISIBLE
    }

    private companion object {
        val ADDRESSES = setOf(
            InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
        )
    }
}
