package io.github.ignaciopmon.meaculpa.app

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.app.Ui.Companion.add
import io.github.ignaciopmon.meaculpa.ime.Brain
import io.github.ignaciopmon.meaculpa.ime.Palettes

/** Todo lo que el teclado se ha apuntado de cómo escribes, para verlo y quitar lo que sobre. */
class WordsActivity : Activity() {
    private lateinit var brain: Brain
    private lateinit var ui: Ui
    private lateinit var list: LinearLayout

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        brain = Brain.get(this)
        brain.ensurePersonal()
        val palette = Palettes.of(this, brain.settings.theme, brain.settings.wallpaper)
        ui = Ui(this, palette)
        list = ui.column().apply { setPadding(ui.dp(20), ui.dp(24), ui.dp(20), ui.dp(32)) }
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(FrameLayout(context).apply { addView(list, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL)) })
        }
        val frame = FrameLayout(this).apply { addView(scroll) }
        setContentView(frame)
        Ui.edgeToEdge(this, frame, palette)
        show()
    }

    private fun show() = with(ui) {
        list.removeAllViews()
        list.add(text(getString(R.string.words_title), 28f, medium = true))
        val fixes = brain.habits.fixes.flatMap { (from, to) -> to.filterValues { it >= 2 }.keys.map { from to it } }.sortedBy { it.first }
        val own = brain.ownWords()
        val never = brain.untouchable.sorted()
        val used = brain.habits.words.entries.filter { it.value >= 5 && it.key.length > 3 }.sortedByDescending { it.value }.take(40).map { it.key }
        val hidden = brain.hidden.sorted()
        if (fixes.isEmpty() && own.isEmpty() && never.isEmpty() && hidden.isEmpty() && used.isEmpty()) {
            list.add(text(getString(R.string.words_empty), 15.5f, palette.muted), dp(12))
            return@with
        }
        section(R.string.words_fixes, R.string.words_fixes_text, fixes.map { (from, to) -> "$from → $to" to { brain.forgetFix(from) } })
        section(R.string.words_own, R.string.words_own_text, own.map { it to { brain.forgetWord(it) } })
        section(R.string.words_never, R.string.words_never_text, never.map { it to { brain.forgetWord(it) } })
        section(R.string.words_hidden, R.string.words_hidden_text, hidden.map { it to { brain.unhideWord(it) } })
        section(R.string.words_used, R.string.words_used_text, used.map { it to { brain.forgetWord(it) } })
    }

    private fun section(title: Int, detail: Int, rows: List<Pair<String, () -> Unit>>) = with(ui) {
        if (rows.isEmpty()) return@with
        list.add(heading(title))
        list.add(text(getString(detail), 13.5f, palette.muted).apply { setPadding(dp(4), 0, dp(4), dp(10)) })
        list.add(card(*rows.map { (label, forget) -> line(label, forget) }.toTypedArray()))
    }

    private fun line(label: String, forget: () -> Unit): View = with(ui) {
        row().apply {
            minimumHeight = dp(52)
            setPadding(dp(16), 0, dp(4), 0)
            addView(text(label, 16f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_close)
                setColorFilter(palette.muted)
                scaleType = ImageView.ScaleType.CENTER
                contentDescription = getString(R.string.words_remove, label)
                background = pressable(0, palette.text, 24)
                setOnClickListener { forget(); show() }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
    }

    override fun onPause() {
        super.onPause()
        brain.saveNow()
    }
}
