package io.github.ignaciopmon.meaculpa.app

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.ime.Brain
import io.github.ignaciopmon.meaculpa.ime.Palettes

/** Todo lo que el teclado se ha apuntado de cómo escribes, para verlo y quitar lo que sobre. */
class WordsActivity : Activity() {
    private class Row(val label: String, val first: Boolean, val last: Boolean, val forget: () -> Unit)

    private lateinit var brain: Brain
    private lateinit var ui: Ui
    /** Los títulos, ya montados, y las palabras, que pueden ser miles y se montan al asomar. */
    private val items = ArrayList<Any>()
    private val refresh = { show() }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(i: Int) = items[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getItemViewType(i: Int) = if (items[i] is Row) 0 else IGNORE_ITEM_VIEW_TYPE
        override fun areAllItemsEnabled() = false
        override fun isEnabled(i: Int) = false
        override fun getView(i: Int, old: View?, parent: ViewGroup): View =
            items[i].let { if (it is Row) (old ?: line()).apply { fill(this as ViewGroup, it) } else it as View }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        brain = Brain.get(this)
        val palette = Palettes.of(this, brain.settings.theme, brain.settings.wallpaper)
        ui = Ui(this, palette)
        val list = ListView(this).apply {
            divider = null
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            itemsCanFocus = true
            setPadding(ui.dp(20), ui.dp(24), ui.dp(20), ui.dp(32))
            adapter = this@WordsActivity.adapter
        }
        val frame = FrameLayout(this).apply { addView(list) }
        setContentView(frame)
        Ui.edgeToEdge(this, frame, palette)
    }

    override fun onStart() {
        super.onStart()
        // Al abrir la app puede que los diccionarios aún se estén leyendo.
        brain.observe(refresh)
        brain.ensurePersonal()
        show()
    }

    override fun onStop() {
        brain.ignore(refresh)
        super.onStop()
    }

    private fun show() = with(ui) {
        items.clear()
        items += text(getString(R.string.words_title), 28f, medium = true)
        val own = brain.ownWords()
        val all = brain.vocabulary()
        if (all > 0) items += text(getString(R.string.words_count, all, own.size, brain.waiting()), 15.5f, palette.muted).apply { setPadding(0, dp(8), 0, 0) }
        section(R.string.words_fixes, R.string.words_fixes_text, brain.ownFixes().map { (from, to) -> "$from → $to" to { brain.forgetFix(from) } })
        section(R.string.words_own, R.string.words_own_text, own.map { it to { brain.forgetWord(it) } })
        section(R.string.words_never, R.string.words_never_text, brain.untouchable.sorted().map { it to { brain.forgetWord(it) } })
        section(R.string.words_hidden, R.string.words_hidden_text, brain.hidden.sorted().map { it to { brain.unhideWord(it) } })
        val used = brain.habits.words.entries.filter { it.value >= 5 && it.key.length > 3 }.sortedByDescending { it.value }.take(40).map { brain.habits.form(it.key, 2f) ?: it.key }
        section(R.string.words_used, R.string.words_used_text, used.map { it to { brain.forgetWord(it) } })
        if (items.size == 1) items += text(getString(R.string.words_empty), 15.5f, palette.muted).apply { setPadding(0, dp(12), 0, 0) }
        adapter.notifyDataSetChanged()
    }

    private fun section(title: Int, detail: Int, rows: List<Pair<String, () -> Unit>>) = with(ui) {
        if (rows.isEmpty()) return@with
        items += heading(title)
        items += text(getString(detail), 13.5f, palette.muted).apply { setPadding(dp(4), 0, dp(4), dp(10)) }
        rows.forEachIndexed { i, (label, forget) -> items += Row(label, i == 0, i == rows.size - 1, forget) }
    }

    private fun line(): ViewGroup = with(ui) {
        row().apply {
            minimumHeight = dp(52)
            setPadding(dp(16), 0, dp(4), 0)
            addView(text("", 16f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_close)
                setColorFilter(palette.muted)
                scaleType = ImageView.ScaleType.CENTER
                background = pressable(0, palette.text, 24)
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
    }

    private fun fill(line: ViewGroup, row: Row) {
        line.background = ui.slice(row.first, row.last)
        (line.getChildAt(0) as TextView).text = row.label
        line.getChildAt(1).apply {
            contentDescription = getString(R.string.words_remove, row.label)
            setOnClickListener { row.forget(); show() }
        }
    }

    override fun onPause() {
        super.onPause()
        brain.saveNow()
    }
}
