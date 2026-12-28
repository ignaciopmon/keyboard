package io.github.ignaciopmon.meaculpa.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.provider.Settings as SystemSettings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.app.Ui.Companion.add
import io.github.ignaciopmon.meaculpa.app.Ui.Companion.params
import io.github.ignaciopmon.meaculpa.core.Geometry
import io.github.ignaciopmon.meaculpa.core.Key
import io.github.ignaciopmon.meaculpa.core.Layouts
import io.github.ignaciopmon.meaculpa.core.Page
import io.github.ignaciopmon.meaculpa.ime.Brain
import io.github.ignaciopmon.meaculpa.ime.EnterMode
import io.github.ignaciopmon.meaculpa.ime.Fonts
import io.github.ignaciopmon.meaculpa.ime.KeyShape
import io.github.ignaciopmon.meaculpa.ime.Palettes
import io.github.ignaciopmon.meaculpa.ime.Profile
import io.github.ignaciopmon.meaculpa.ime.Settings
import io.github.ignaciopmon.meaculpa.ime.Theme
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs

class MainActivity : Activity() {
    private lateinit var brain: Brain
    private lateinit var profile: Profile
    private lateinit var ui: Ui
    private val layout = Layouts.of(Page.LETTERS, false)

    private lateinit var setup: LinearLayout
    private lateinit var map: ThumbMapView
    private lateinit var mapText: TextView
    private lateinit var timeline: LinearLayout
    private lateinit var timeBar: SeekBar
    private lateinit var train: TextView
    private lateinit var numbers: LinearLayout
    private lateinit var confusions: TextView
    private lateinit var privacy: TextView
    private lateinit var look: TextView
    private lateinit var scroll: ScrollView
    private lateinit var heightBar: SeekBar
    private lateinit var heightText: TextView
    private lateinit var enterText: TextView
    private lateinit var enterModes: LinearLayout
    private val refresh = { showLearned() }
    // Guardado en un campo: Android solo se queda con una referencia débil.
    private val onSetting = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> showSettings() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        brain = Brain.get(this)
        profile = brain.profile(Ui.isLandscape(this))
        val palette = Palettes.of(this, brain.settings.theme, brain.settings.wallpaper)
        ui = Ui(this, palette)
        val content = build()
        scroll = ScrollView(this).apply {
            id = R.id.scroll
            isVerticalScrollBarEnabled = false
            addView(FrameLayout(context).apply {
                addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
            })
        }
        // El hueco del teclado se le quita al marco: así la lista se encoge y enseña el campo en uso.
        val frame = FrameLayout(this).apply { addView(scroll) }
        setContentView(frame)
        Ui.edgeToEdge(this, frame, palette)
        if (state == null) jump(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        jump(intent)
    }

    /** Desde el teclado se puede venir a una sección concreta. */
    private fun jump(intent: Intent) {
        if (intent.getStringExtra(SECTION) == LOOK) scroll.post { scroll.smoothScrollTo(0, (look.top - ui.dp(8)).coerceAtLeast(0)) }
    }

    override fun onStart() {
        super.onStart()
        brain.observe(refresh)
        brain.ensurePersonal()
        showLearned()
        brain.settings.prefs.registerOnSharedPreferenceChangeListener(onSetting)
        showSettings()
    }

    override fun onStop() {
        brain.ignore(refresh)
        brain.settings.prefs.unregisterOnSharedPreferenceChangeListener(onSetting)
        super.onStop()
    }

    /** Al volver de los ajustes o del selector de teclado cambia lo que falta por hacer. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) showSetup()
    }

    private fun build(): View = with(ui) {
        column().apply {
            setPadding(dp(20), dp(24), dp(20), dp(32))
            add(text(getString(R.string.app_name), 34f, medium = true))
            add(text(getString(R.string.tagline), 17f, palette.muted), dp(2))

            setup = column()
            add(setup)

            map = ThumbMapView(this@MainActivity, palette, layout)
            mapText = text("", 14.5f, palette.muted).apply { minLines = 2 }
            timeline = timeline()
            map.onSelect = { mapText.text = describe(it) }
            add(card(
                map,
                column().apply {
                    setPadding(dp(16), dp(8), dp(16), dp(14))
                    add(mapText)
                    add(timeline, dp(8))
                },
            ), dp(24))

            train = button(getString(R.string.train), isReady()) {
                startActivity(Intent(this@MainActivity, TrainingActivity::class.java))
            }
            add(train, dp(12))
            add(tryField(), dp(12))

            numbers = row().apply { gravity = Gravity.TOP }
            add(numbers, dp(24))
            confusions = text("", 14.5f, palette.muted)
            add(confusions, dp(12))
            add(button(getString(R.string.words_title), false) {
                startActivity(Intent(this@MainActivity, WordsActivity::class.java))
            }, dp(16))

            typing(this)
            languages(this)
            look(this)
            bar(this)
            privacy(this)
        }
    }

    // --- Puesta en marcha -------------------------------------------------------------------------

    private fun isEnabled() = getSystemService(InputMethodManager::class.java)
        .enabledInputMethodList.any { it.packageName == packageName }

    private fun isChosen() = SystemSettings.Secure.getString(contentResolver, SystemSettings.Secure.DEFAULT_INPUT_METHOD)
        ?.startsWith("$packageName/") == true

    private fun isReady() = isEnabled() && isChosen()

    private fun showSetup() = with(ui) {
        val manager = getSystemService(InputMethodManager::class.java)
        val enabled = isEnabled()
        val chosen = isChosen()
        paintButton(train, primary = enabled && chosen)
        setup.removeAllViews()
        if (enabled && chosen) return@with
        setup.add(text(getString(R.string.setup_title), 18f, medium = true), dp(28))
        setup.add(step(R.string.setup_enable, R.string.setup_enable_text, enabled, !enabled) {
            startActivity(Intent(SystemSettings.ACTION_INPUT_METHOD_SETTINGS))
        }, dp(12))
        setup.add(step(R.string.setup_choose, R.string.setup_choose_text, chosen, enabled) { manager.showInputMethodPicker() }, dp(10))
    }

    private fun step(title: Int, detail: Int, done: Boolean, active: Boolean, action: () -> Unit): View = with(ui) {
        column().apply {
            if (done) {
                add(text("✓  ${getString(title)}", 16f, palette.muted))
            } else {
                add(button(getString(title), active, action).apply { alpha = if (active) 1f else 0.5f; isEnabled = active })
                add(text(getString(detail), 13.5f, palette.muted).apply { setPadding(dp(4), dp(6), dp(4), 0) })
            }
        }
    }

    private fun tryField() = EditText(this).apply {
        hint = getString(R.string.try_hint)
        typeface = Fonts.of(context).regular
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        setTextColor(ui.palette.text)
        setHintTextColor(ui.palette.muted)
        background = ui.rounded(ui.palette.key, 16)
        setPadding(ui.dp(18), ui.dp(14), ui.dp(18), ui.dp(14))
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        id = R.id.try_field
    }

    // --- Lo aprendido -------------------------------------------------------------------------------

    private fun timeline() = with(ui) {
        column().apply {
            timeBar = SeekBar(this@MainActivity).apply {
                progressTintList = android.content.res.ColorStateList.valueOf(palette.accent)
                thumbTintList = progressTintList
                progressBackgroundTintList = android.content.res.ColorStateList.valueOf(palette.muted)
                contentDescription = getString(R.string.map_title)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) { if (fromUser) map.show(at(value)) }
                    override fun onStartTrackingTouch(bar: SeekBar) = Unit
                    override fun onStopTrackingTouch(bar: SeekBar) = Unit
                })
            }
            add(timeBar)
            add(row().apply {
                addView(text(getString(R.string.map_then), 12.5f, palette.muted), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(text(getString(R.string.map_now), 12.5f, palette.muted))
            })
        }
    }

    /** Las teclas en un punto de la historia; entre dos momentos guardados se interpola. */
    private fun at(progress: Int): Geometry {
        val history = profile.history
        val moments = listOf(Geometry(layout)) + history.map { Geometry(layout, it.model.fit(layout, now = false)) } + profile.geometry(layout, now = false)
        val where = progress / 1000f * (moments.size - 1)
        val i = where.toInt().coerceAtMost(moments.size - 2)
        return moments[i].lerp(moments[i + 1], where - i)
    }

    private fun showLearned() = with(ui) {
        val stats = profile.stats
        map.learned = stats.taps > 0
        map.show(profile.geometry(layout, now = false))
        timeBar.max = 1000
        timeBar.progress = 1000
        timeline.visibility = if (profile.history.isEmpty()) View.GONE else View.VISIBLE
        mapText.text = getString(
            when {
                stats.taps > 0 -> R.string.map_hint
                Ui.isLandscape(this@MainActivity) -> R.string.map_empty_landscape
                else -> R.string.map_empty
            },
        )

        numbers.visibility = if (stats.taps == 0) View.GONE else View.VISIBLE
        numbers.removeAllViews()
        val format = NumberFormat.getIntegerInstance(SPANISH)
        listOf(stats.taps to R.string.stats_taps, stats.blames to R.string.stats_blames, stats.rescued to R.string.stats_rescued).forEach { (n, label) ->
            numbers.addView(column().apply {
                setPadding(dp(4), 0, dp(8), 0)
                // El número se encoge si no cabe: partido o recortado sería otro número.
                val number = text(format.format(n), 28f, if (label == R.string.stats_blames) palette.blame else palette.text, medium = true)
                number.maxLines = 1
                number.setAutoSizeTextTypeUniformWithConfiguration(10, 28, 1, TypedValue.COMPLEX_UNIT_SP)
                addView(number, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, number.lineHeight + dp(4)))
                add(text(getString(label), 13f, palette.muted))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        val top = stats.confusions.entries.sortedByDescending { it.value }.take(3)
        confusions.visibility = if (top.isEmpty()) View.GONE else View.VISIBLE
        confusions.text = getString(R.string.confusions, top.joinToString(", ") { (pair, _) ->
            getString(R.string.confusion, name(pair[0]), name(pair[1]))
        })
        privacy.text = getString(R.string.privacy_text, brain.ownWords().size)
    }

    private fun name(c: Char) = if (c == ' ') getString(R.string.space_name) else "«$c»"

    private fun describe(key: Key): String {
        val shown = name(key.char ?: ' ').replaceFirstChar { it.uppercaseChar() } + ":"
        if (profile.model.stats[key.id] == null) return getString(R.string.map_key_unknown, shown)
        val fit = profile.geometry(layout, now = false).fits[layout.keys.indexOf(key)]
        val screen = resources.displayMetrics
        val column = if (profile.keyWidth > 0) profile.keyWidth * screen.density else screen.widthPixels / 10f
        val x = fit.dx * column / screen.xdpi * 25.4f
        val row = profile.keyHeight.takeIf { it > 0 } ?: 55f
        val y = fit.dy * row * screen.density / screen.ydpi * 25.4f
        fun mm(v: Float) = "%.1f".format(SPANISH, abs(v))
        val parts = listOfNotNull(
            if (abs(x) < 0.25f) null else getString(if (x < 0) R.string.map_left else R.string.map_right, mm(x)),
            if (abs(y) < 0.25f) null else getString(if (y < 0) R.string.map_up else R.string.map_down, mm(y)),
        )
        val where = when (parts.size) {
            0 -> getString(R.string.map_centered)
            1 -> parts[0]
            else -> getString(R.string.map_and, parts[0], parts[1])
        }
        return getString(R.string.map_key, shown, where)
    }

    // --- Ajustes ---------------------------------------------------------------------------------------

    private fun typing(parent: LinearLayout) = with(ui) {
        val s = brain.settings
        parent.add(heading(R.string.section_typing))
        parent.add(card(
            toggle(getString(R.string.opt_adapt), getString(R.string.opt_adapt_text), { s.adapt }) { s.adapt = it },
            toggle(getString(R.string.opt_correct), getString(R.string.opt_correct_text), { s.correct }) { s.correct = it },
            toggle(getString(R.string.opt_suggest), null, { s.suggest }) { s.suggest = it },
            toggle(getString(R.string.opt_predict), getString(R.string.opt_predict_text), { s.predict }) { s.predict = it },
            toggle(getString(R.string.opt_glide), getString(R.string.opt_glide_text), { s.glide }) { s.glide = it },
            toggle(getString(R.string.opt_glide_trail), getString(R.string.opt_glide_trail_text), { s.glideTrail }) { s.glideTrail = it },
            toggle(getString(R.string.opt_confess), getString(R.string.opt_confess_text), { s.confess }) { s.confess = it },
            enterRow(),
        ))
    }

    /** Las dos maneras de portarse de Intro, con lo que significa la elegida. */
    private fun enterRow(): View = with(ui) {
        column().apply {
            setPadding(dp(16), dp(10), dp(16), dp(14))
            add(text(getString(R.string.opt_enter), 16f))
            enterText = text("", 13.5f, palette.muted)
            add(enterText, dp(2))
            enterModes = column()
            add(enterModes, dp(10))
        }
    }

    private fun bar(parent: LinearLayout) = with(ui) {
        val s = brain.settings
        parent.add(heading(R.string.section_bar))
        parent.add(card(
            toggle(getString(R.string.opt_clipboard), getString(R.string.opt_clipboard_text), { s.clipboard }) { s.clipboard = it },
            toggle(getString(R.string.opt_clipboard_chip), null, { s.clipboardChip }) { s.clipboardChip = it },
            toggle(getString(R.string.shortcut_incognito), getString(R.string.opt_incognito_text), { s.incognito }) { s.incognito = it },
        ))
    }

    private fun languages(parent: LinearLayout) = with(ui) {
        val s = brain.settings
        val names = resources.getStringArray(R.array.language_names)
        parent.add(heading(R.string.section_languages))
        val rows = Settings.LANGUAGES.mapIndexed { i, code ->
            toggle(names[i], null, { code in s.languages }) { on ->
                s.languages = if (on) s.languages + code else s.languages - code
                brain.loadDictionaries()
            }
        }
        parent.add(card(*rows.toTypedArray()))
    }

    private fun look(parent: LinearLayout) = with(ui) {
        val s = brain.settings
        parent.add(heading(R.string.section_look).also { look = it })
        parent.add(segments(resources.getStringArray(R.array.themes).toList(), s.theme.ordinal) {
            s.theme = Theme.entries[it]
            recreate()
        })
        val rows = ArrayList<View>()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            rows += toggle(getString(R.string.opt_wallpaper), null, { s.wallpaper }) { s.wallpaper = it; recreate() }
        }
        rows += toggle(getString(R.string.opt_round), null, { s.keyShape == KeyShape.ROUND }) { s.keyShape = if (it) KeyShape.ROUND else KeyShape.CLASSIC }
        rows += toggle(getString(R.string.opt_borders), null, { s.borders }) { s.borders = it }
        rows += toggle(getString(R.string.opt_molded), getString(R.string.opt_molded_text), { s.molded }) { s.molded = it }
        rows += toggle(getString(R.string.opt_number_row), null, { s.numberRow }) { s.numberRow = it }
        rows += toggle(getString(R.string.opt_emoji_key), null, { s.emojiKey }) { s.emojiKey = it }
        rows += toggle(getString(R.string.opt_popups), null, { s.popups }) { s.popups = it }
        rows += toggle(getString(R.string.opt_footprints), null, { s.footprints }) { s.footprints = it }
        rows += toggle(getString(R.string.opt_vibrate), null, { s.vibrate }) { s.vibrate = it }
        rows += heightBar()
        parent.add(card(*rows.toTypedArray()), dp(10))
    }

    private fun heightBar(): View = with(ui) {
        val s = brain.settings
        heightText = text("", 15f, palette.muted)
        row().apply {
            minimumHeight = dp(56)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            addView(text(getString(R.string.opt_height), 16f))
            heightBar = SeekBar(this@MainActivity).apply {
                max = (Settings.MAX_HEIGHT - Settings.MIN_HEIGHT) / 5
                progressTintList = android.content.res.ColorStateList.valueOf(palette.accent)
                thumbTintList = progressTintList
                progressBackgroundTintList = android.content.res.ColorStateList.valueOf(palette.muted)
                contentDescription = getString(R.string.opt_height)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar, step: Int, fromUser: Boolean) {
                        if (fromUser) s.height = Settings.MIN_HEIGHT + step * 5
                    }
                    override fun onStartTrackingTouch(bar: SeekBar) = Unit
                    override fun onStopTrackingTouch(bar: SeekBar) = Unit
                })
            }
            addView(heightBar, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(heightText)
        }
    }

    /** Incógnito, el portapapeles y el tamaño también se cambian desde el propio teclado. */
    private fun showSettings() {
        ui.readToggles()
        val s = brain.settings
        enterText.text = resources.getStringArray(R.array.enter_texts)[s.enter.ordinal]
        enterModes.removeAllViews()
        enterModes.add(ui.segments(resources.getStringArray(R.array.enter_modes).toList(), s.enter.ordinal) { s.enter = EnterMode.entries[it] })
        val percent = s.height
        heightText.text = getString(R.string.percent, percent)
        heightBar.progress = (percent - Settings.MIN_HEIGHT) / 5
    }

    private fun privacy(parent: LinearLayout) = with(ui) {
        parent.add(heading(R.string.section_privacy))
        privacy = text("", 14.5f, palette.muted).apply { setPadding(dp(4), 0, dp(4), 0) }
        parent.add(privacy)
        parent.addView(button(getString(R.string.forget_touch), false) { confirm(R.string.forget_touch, R.string.forget_touch_ask, brain::forget) }, params(dp(14)))
        parent.addView(button(getString(R.string.forget_words), false) { confirm(R.string.forget_words, R.string.forget_words_ask, brain::clearPersonal) }, params(dp(10)))
    }

    private fun confirm(title: Int, text: Int, action: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(text)
            .setPositiveButton(R.string.forget) { _, _ -> action() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    companion object {
        /** Extra con la sección de los ajustes que hay que enseñar al abrir. */
        const val SECTION = "section"
        const val LOOK = "look"
        private val SPANISH: Locale = Locale.forLanguageTag("es")
    }
}
