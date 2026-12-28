package io.github.ignaciopmon.meaculpa.ime

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import io.github.ignaciopmon.meaculpa.R
import kotlin.math.max
import kotlin.math.min

/** Edición de texto: mover el cursor, seleccionar, copiar, cortar y pegar. */
@SuppressLint("ViewConstructor")
class EditPanel(context: Context, private val desk: Desk) : ViewGroup(context), Panel {
    override val view get() = this
    override val coversStrip = true

    private val painter = KeyboardPainter(context, desk.palette)
    private val density = resources.displayMetrics.density
    private val clipboard = context.getSystemService(ClipboardManager::class.java)
    private val onClip = ClipboardManager.OnPrimaryClipChangedListener { dressPaste() }

    private val back = CircleButton(context, painter, R.drawable.ic_back, R.string.panels_back) { desk.show(Place.KEYS) }

    /** Un botón, con su sitio en una rejilla de 4 por 4. */
    private inner class Cell(
        val icon: Int, val column: Float, val row: Int, val columns: Float, val rows: Int,
        private val repeats: Boolean = false, private val act: (repeating: Boolean) -> Unit,
    ) : View(context) {
        var label = 0
            set(value) { if (field != value) { field = value; contentDescription = context.getString(value); invalidate() } }
        /** Los de la derecha llevan el color de las teclas de función. */
        private val special = column == 3f

        private val again = object : Runnable {
            override fun run() {
                act(true)
                postDelayed(this, REPEAT_MS)
            }
        }

        init {
            isClickable = true
            isSoundEffectsEnabled = false
        }

        fun dress(label: Int, enabled: Boolean = true, on: Boolean = false) = apply {
            this.label = label
            isEnabled = enabled
            isSelected = on
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val p = painter.palette
            var fill = if (isSelected) p.accent else if (special) p.special else p.key
            var ink = if (isSelected) p.onAccent else if (special) p.onSpecial else p.text
            if (isPressed) fill = mix(fill, ink, 0.16f)
            if (!isEnabled) ink = alpha(ink, 0.38f)
            painter.bubble(canvas, RectF(0f, 0f, width.toFloat(), height.toFloat()), 7f * density, fill, false)
            val x = width / 2f
            val y = height / 2f
            if (icon != 0) {
                val size = when {
                    repeats && !special -> 30f
                    special -> 28f
                    else -> 26f
                }
                return painter.icon(canvas, icon, x, y, size * density, ink)
            }
            var size = 16f * density
            val room = width - 10f * density
            val text = context.getString(label)
            val lines = if (painter.measure(text, size) > room) text.split(' ', limit = 2) else listOf(text)
            size *= min(1f, room / lines.maxOf { painter.measure(it, size) })
            lines.forEachIndexed { i, line -> painter.text(canvas, line, x, y + (i - (lines.size - 1) / 2f) * size * 1.22f, size, ink) }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!isEnabled) return true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    isPressed = true
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    if (repeats) {
                        act(false)
                        postDelayed(again, HOLD_MS)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val inside = event.x >= 0 && event.x < width && event.y >= 0 && event.y < height
                    if (isPressed && !repeats && inside) performClick()
                    release()
                }
                MotionEvent.ACTION_CANCEL -> release()
            }
            return true
        }

        fun release() {
            isPressed = false
            removeCallbacks(again)
        }

        override fun performClick(): Boolean {
            super.performClick()
            if (isEnabled) act(false)
            return true
        }
    }

    private fun arrow(icon: Int, label: Int, action: Edit, column: Float, row: Int, rows: Int = 1) =
        Cell(icon, column, row, 1f, rows, repeats = true) { desk.edit(action) }.dress(label)

    private val select = Cell(0, 1f, 1, 1f, 1) { desk.edit(Edit.SELECT) }
    private val cut = Cell(0, 3f, 0, 1f, 1) { desk.edit(if (selected) Edit.CUT else Edit.SELECT_ALL) }
    private val copy = Cell(0, 3f, 1, 1f, 1) { desk.edit(Edit.COPY) }
    private val paste = Cell(0, 3f, 2, 1f, 1) { desk.edit(Edit.PASTE) }
    private val cells = listOf(
        arrow(R.drawable.ic_chevron_left, R.string.panels_left, Edit.LEFT, 0f, 0, rows = 3),
        arrow(R.drawable.ic_chevron_up, R.string.panels_up, Edit.UP, 1f, 0),
        select,
        arrow(R.drawable.ic_chevron_down, R.string.panels_down, Edit.DOWN, 1f, 2),
        arrow(R.drawable.ic_chevron_right, R.string.panels_right, Edit.RIGHT, 2f, 0, rows = 3),
        Cell(R.drawable.ic_start, 0f, 3, 1.5f, 1) { desk.edit(Edit.START) }.dress(R.string.panels_start),
        Cell(R.drawable.ic_end, 1.5f, 3, 1.5f, 1) { desk.edit(Edit.END) }.dress(R.string.panels_end),
        cut, copy, paste,
        Cell(R.drawable.ic_backspace, 3f, 3, 1f, 1, repeats = true) { repeating ->
            desk.editing?.selecting = false
            desk.backspace(repeating)
        }.dress(R.string.panels_erase),
    )

    private val selected get() = desk.editing?.selected == true

    init {
        setBackgroundColor(desk.palette.background)
        addView(back)
        cells.forEach(::addView)
        refresh()
        dressPaste()
    }

    private fun dressPaste() = paste.dress(R.string.panels_paste, enabled = clipboard.hasPrimaryClip())

    /** Ha cambiado la selección o el modo de seleccionar. */
    fun refresh() {
        select.dress(R.string.panels_select, on = desk.editing?.selecting == true)
        cut.dress(if (selected) R.string.panels_cut else R.string.panels_select_all)
        copy.dress(R.string.panels_copy, enabled = selected)
    }

    override fun onOpen() {
        cells.forEach { it.isHapticFeedbackEnabled = desk.settings.vibrate }
        back.isHapticFeedbackEnabled = desk.settings.vibrate
        desk.editing?.let {
            it.selecting = false
            it.onChange = ::refresh
        }
        clipboard.addPrimaryClipChangedListener(onClip)
        refresh()
        dressPaste()
    }

    override fun onClose() {
        cells.forEach { it.release() }
        clipboard.removePrimaryClipChangedListener(onClip)
        desk.editing?.let {
            it.onChange = {}
            it.selecting = false
        }
    }

    override fun shouldDelayChildPressedState() = false

    override fun onMeasure(widthSpec: Int, heightSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec))

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        back.layout(0, 0, (46f * density).toInt(), (StripView.HEIGHT * density).toInt())
        // Con poca altura (en horizontal), los huecos encogen antes que los botones.
        val top = (StripView.HEIGHT + 2f) * density
        val gap = min(7.5f * density, (height - top) * 0.03f)
        val side = min(10f * density, width * 0.0245f)
        val w = (width - 2 * side + gap) / 4
        val h = (height - top) / 4
        for (cell in cells) {
            val x = side + cell.column * w
            val y = top + cell.row * h
            cell.layout(x.toInt(), y.toInt(), (x + cell.columns * w - gap).toInt(), (y + cell.rows * h - gap).toInt())
        }
    }

    override fun onDraw(canvas: Canvas) {
        val title = context.getString(R.string.panels_edit_title)
        val size = 20f * density
        painter.text(canvas, title, 52.4f * density + painter.measure(title, size, painter.medium) / 2, StripView.CENTER * density, size, painter.palette.text, painter.medium)
    }

    private companion object {
        const val HOLD_MS = 400L
        const val REPEAT_MS = 55L
    }
}

/** Botón de cabecera: círculo de color de acento donde la tira tiene el del menú. */
@SuppressLint("ViewConstructor")
internal class CircleButton(context: Context, private val painter: KeyboardPainter, private val icon: Int, label: Int, run: () -> Unit) : View(context) {
    init {
        contentDescription = context.getString(label)
        isSoundEffectsEnabled = false
        setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            run()
        }
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val p = painter.palette
        val density = resources.displayMetrics.density
        val x = 22.8f * density
        val y = StripView.CENTER * density
        painter.dot(canvas, x, y, 17f * density, if (isPressed) mix(p.accent, p.onAccent, 0.16f) else p.accent)
        painter.icon(canvas, icon, x, y, 24f * density, p.onAccent)
    }
}

/**
 * Órdenes de edición sobre el campo de la app. [chosen] dice si hay texto seleccionado; el servicio
 * lo sabe sin tener que preguntárselo a la app.
 */
class Editing(
    private val connection: () -> InputConnection?,
    private val chosen: () -> Boolean = { !connection()?.getSelectedText(0).isNullOrEmpty() },
) {
    /** Las flechas amplían la selección en vez de mover el cursor. */
    var selecting = false
        set(value) { if (field != value) { field = value; onChange() } }
    var onChange: () -> Unit = {}
    val selected get() = chosen()

    fun perform(action: Edit) {
        val ic = connection() ?: return
        when (action) {
            Edit.LEFT -> arrow(ic, KeyEvent.KEYCODE_DPAD_LEFT, forward = false)
            Edit.RIGHT -> arrow(ic, KeyEvent.KEYCODE_DPAD_RIGHT, forward = true)
            Edit.UP -> arrow(ic, KeyEvent.KEYCODE_DPAD_UP, forward = false)
            Edit.DOWN -> arrow(ic, KeyEvent.KEYCODE_DPAD_DOWN, forward = true)
            Edit.START -> jump(ic, KeyEvent.KEYCODE_MOVE_HOME) { 0 }
            Edit.END -> jump(ic, KeyEvent.KEYCODE_MOVE_END) { it }
            Edit.SELECT -> selecting = !selecting
            Edit.SELECT_ALL -> ic.performContextMenuAction(android.R.id.selectAll)
            Edit.COPY, Edit.CUT -> {
                // Sin nada seleccionado, algunos campos copian un texto vacío y se pierde lo que hubiera.
                // Con null puede que haya algo tan grande que no cabe en la respuesta.
                if (ic.getSelectedText(0)?.isNotEmpty() ?: selected) {
                    ic.performContextMenuAction(if (action == Edit.COPY) android.R.id.copy else android.R.id.cut)
                }
                selecting = false
            }
            Edit.PASTE -> {
                ic.performContextMenuAction(android.R.id.paste)
                selecting = false
            }
            Edit.UNDO -> press(ic, KeyEvent.KEYCODE_Z, CTRL)
            Edit.REDO -> press(ic, KeyEvent.KEYCODE_Z, CTRL or SHIFT)
        }
    }

    private fun arrow(ic: InputConnection, code: Int, forward: Boolean) {
        if (selecting) shifted(ic, code) else if (!atEdge(ic, forward)) press(ic, code)
    }

    /**
     * Una flecha que el campo no puede usar la usa la app para saltar al campo de al lado. Si no hay
     * forma de saber qué texto hay (un terminal, un juego), la flecha se manda igual.
     */
    private fun atEdge(ic: InputConnection, forward: Boolean): Boolean {
        val rest = if (forward) ic.getTextAfterCursor(1, 0) else ic.getTextBeforeCursor(1, 0)
        return rest?.length == 0 && ic.getSelectedText(0).isNullOrEmpty() && ic.getExtractedText(ExtractedTextRequest(), 0) != null
    }

    /** Al principio o al final de todo el texto: [to] recibe lo que mide. */
    private fun jump(ic: InputConnection, code: Int, to: (length: Int) -> Int) {
        // Seleccionando, solo el campo sabe desde qué extremo se estaba ampliando.
        if (selecting) return shifted(ic, code, CTRL)
        val all = ic.getExtractedText(ExtractedTextRequest(), 0)?.takeIf { it.text != null && it.partialStartOffset < 0 }
        if (all == null) return press(ic, code, CTRL)
        val position = to(all.startOffset + all.text.length)
        ic.setSelection(position, position)
    }

    /** Hay campos que solo miran si la tecla Mayús está bajada, no lo que diga la flecha. */
    private fun shifted(ic: InputConnection, code: Int, meta: Int = 0) {
        send(ic, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, SHIFT)
        press(ic, code, meta or SHIFT)
        send(ic, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0)
    }

    private fun press(ic: InputConnection, code: Int, meta: Int = 0) {
        send(ic, KeyEvent.ACTION_DOWN, code, meta)
        send(ic, KeyEvent.ACTION_UP, code, meta)
    }

    private fun send(ic: InputConnection, action: Int, code: Int, meta: Int) {
        val now = SystemClock.uptimeMillis()
        ic.sendKeyEvent(
            KeyEvent(
                now, now, action, code, 0, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE, InputDevice.SOURCE_KEYBOARD,
            ),
        )
    }

    private companion object {
        const val SHIFT = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        const val CTRL = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
    }
}
