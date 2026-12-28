package io.github.ignaciopmon.meaculpa.app

import android.app.Activity
import android.graphics.Rect
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.ignaciopmon.meaculpa.R
import io.github.ignaciopmon.meaculpa.app.Ui.Companion.add
import io.github.ignaciopmon.meaculpa.core.Blame
import io.github.ignaciopmon.meaculpa.core.Geometry
import io.github.ignaciopmon.meaculpa.core.Key
import io.github.ignaciopmon.meaculpa.core.KeyLayout
import io.github.ignaciopmon.meaculpa.core.Layouts
import io.github.ignaciopmon.meaculpa.core.Page
import io.github.ignaciopmon.meaculpa.core.Practice
import io.github.ignaciopmon.meaculpa.core.Tap
import io.github.ignaciopmon.meaculpa.ime.Brain
import io.github.ignaciopmon.meaculpa.ime.KeyboardView
import io.github.ignaciopmon.meaculpa.ime.Palettes
import io.github.ignaciopmon.meaculpa.ime.Profile
import kotlin.math.abs

/**
 * Frases para copiar. Como se sabe qué letra toca en cada momento, cada toque dice
 * exactamente dónde pones el dedo para esa letra, aciertes o no.
 */
class TrainingActivity : Activity() {
    private class Sample(val key: Key, val x: Float, val y: Float)

    private lateinit var brain: Brain
    private lateinit var profile: Profile
    private lateinit var ui: Ui
    private lateinit var letters: KeyLayout
    private lateinit var keyboard: KeyboardView
    private lateinit var progress: TextView
    private lateinit var phrase: TextView
    private lateinit var note: TextView
    private lateinit var buttons: LinearLayout
    private lateinit var scroll: ScrollView

    private lateinit var phrases: List<String>
    private var index = 0
    private var position = 0
    private var missed = 0
    private var waiting = false
    /** Se ha señalado un toque demasiado lejano en esta frase. */
    private var strayed = false
    private var warned = false
    private val samples = ArrayList<Sample>()
    private var geometry: Geometry? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        brain = Brain.get(this)
        profile = brain.profile(Ui.isLandscape(this))
        val settings = brain.settings
        val palette = Palettes.of(this, settings.theme, settings.wallpaper)
        ui = Ui(this, palette)
        letters = Layouts.of(Page.LETTERS, settings.numberRow, settings.emojiKey)

        keyboard = KeyboardView(this, palette).apply {
            dress(settings)
            footprints = true
            onRawTap = ::tap
        }
        val root = with(ui) {
            column().apply {
                progress = text("", 14f, palette.accent, medium = true)
                phrase = text("", 27f)
                note = text("", 15.5f, palette.muted)
                buttons = column()
                // En un móvil pequeño o con la letra grande no cabe todo a la vez.
                scroll = ScrollView(context).apply {
                    isFillViewport = true
                    isVerticalScrollBarEnabled = false
                    addView(column().apply {
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(24), dp(16), dp(24), dp(16))
                        add(progress)
                        add(phrase, dp(12))
                        add(note, dp(16))
                        add(buttons, dp(20))
                    })
                }
                addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
                addView(keyboard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, WRAP_CONTENT))
            }
        }
        setContentView(root)
        Ui.edgeToEdge(this, root, palette)
        begin()
    }

    override fun onResume() {
        super.onResume()
        // Al volver se repite: entretanto se puede haber escrito con teclas de otro tamaño.
        keyboard.onKeySize = ::fit
    }

    private fun fit(width: Float, height: Float) {
        if (!profile.fitTo(width, height)) return
        geometry = profile.geometry(letters)
        keyboard.setGeometry(geometry!!, false)
    }

    private fun begin() {
        phrases = Practice.choose(
            resources.getStringArray(R.array.training_phrases).toList(),
            { c -> letters.keyFor(c)?.let { profile.model.stats[it.id]?.n } ?: 0.0 }, ROUNDS,
        )
        index = 0
        samples.clear()
        buttons.removeAllViews()
        note.text = getString(R.string.training_intro)
        geometry = profile.geometry(letters)
        keyboard.visibility = View.VISIBLE
        keyboard.setGeometry(geometry!!, false)
        nextPhrase()
    }

    private fun nextPhrase() {
        position = 0
        missed = 0
        waiting = false
        strayed = false
        paint()
    }

    private fun paint() {
        progress.text = getString(R.string.training_progress, index + 1, phrases.size)
        val text = SpannableString(phrases[index])
        text.setSpan(ForegroundColorSpan(ui.palette.muted), position, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (position < text.length) {
            text.setSpan(ForegroundColorSpan(ui.palette.onAccent), position, position + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(BackgroundColorSpan(ui.palette.accent), position, position + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        phrase.text = text
        // A mano: bringPointIntoView no hace nada si el texto no tiene el foco.
        phrase.post {
            val lines = phrase.layout ?: return@post
            val line = lines.getLineForOffset(position)
            phrase.requestRectangleOnScreen(Rect(0, lines.getLineTop(line), phrase.width, lines.getLineBottom(line)))
        }
    }

    /** Cambia la nota de debajo de la frase y la deja a la vista. */
    private fun say(text: String) {
        note.text = text
        note.post { note.requestRectangleOnScreen(Rect(0, 0, note.width, note.height)) }
    }

    private fun tap(x: Float, y: Float) {
        if (waiting) return
        val wanted = phrases[index][position]
        val key = letters.keyFor(wanted) ?: return
        if (abs(key.offsetX(x)) > REACH || abs(y - key.cy) > REACH) {
            say(getString(R.string.training_far, if (wanted == ' ') getString(R.string.space_name) else "«${key.label}»"))
            strayed = true
            warned = true
            return
        }
        if (warned) {
            warned = false
            note.text = ""
        }
        samples += Sample(key, x, y)
        profile.model.learn(key, x, y, 1f)
        profile.dirty = true
        val hit = geometry!!.hitTest(x, y)
        val rescued = hit === key && Geometry(letters).hitTest(x, y) !== key
        profile.stats.learned(rescued)
        if (hit !== key) {
            missed++
            // Solo se asume como errata lo que habría salido escrito como otra letra.
            hit.char?.let { typed ->
                val meant = key.char!!
                profile.stats.blamed(typed, meant)
                keyboard.confess(listOf(Blame(typed, meant, Tap(x, y, hit.id))))
            }
        }
        position++
        paint()
        if (position == phrases[index].length) finishPhrase()
    }

    private fun finishPhrase() {
        waiting = true
        say(
            when {
                missed > 0 -> resources.getQuantityString(R.plurals.training_missed, missed, missed)
                strayed -> ""
                else -> getString(R.string.training_perfect)
            },
        )
        geometry = profile.geometry(letters)
        keyboard.setGeometry(geometry!!, true)
        brain.learned(profile)
        keyboard.postDelayed({
            if (++index < phrases.size) nextPhrase() else showResult()
        }, 1500)
    }

    private fun showResult() {
        val factory = Geometry(letters)
        val before = samples.count { factory.hitTest(it.x, it.y) !== it.key }
        val after = samples.count { geometry!!.hitTest(it.x, it.y) !== it.key }
        progress.text = ""
        phrase.text = getString(R.string.training_done)
        note.text = getString(R.string.training_result, samples.size, before, after)
        buttons.removeAllViews()
        buttons.add(ui.button(getString(R.string.training_finish), true) { finish() })
        buttons.add(ui.button(getString(R.string.training_more), false) { begin() }, ui.dp(10))
        // Si no caben los dos botones, el teclado ya no hace falta.
        buttons.post { if (scroll.canScrollVertically(1) || scroll.canScrollVertically(-1)) keyboard.visibility = View.GONE }
    }

    override fun onPause() {
        super.onPause()
        brain.saveNow()
    }

    private companion object {
        const val ROUNDS = 5
        const val REACH = 1.1f
    }
}
