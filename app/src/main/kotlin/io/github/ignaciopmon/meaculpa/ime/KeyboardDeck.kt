package io.github.ignaciopmon.meaculpa.ime

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.view.ViewGroup

/**
 * Todo lo que se ve del teclado: una barra opcional arriba (traducir), la tira, y debajo las teclas
 * o el panel que se haya abierto en su sitio.
 */
@SuppressLint("ViewConstructor")
class KeyboardDeck(context: Context, palette: Palette) : ViewGroup(context) {
    val strip = StripView(context, palette)
    val keys = KeyboardView(context, palette)

    /** Barra por encima de la tira; el teclado crece para hacerle sitio. */
    var bar: View? = null
        set(value) {
            if (field === value) return
            field?.let(::removeView)
            field = value
            value?.let { addView(it) }
        }

    var panel: Panel? = null
        set(value) {
            if (field === value) return
            field?.let { it.onClose(); removeView(it.view) }
            field = value
            value?.let { addView(it.view); it.onOpen() }
            keys.visibility = if (value == null) View.VISIBLE else View.INVISIBLE
            strip.visibility = if (value?.coversStrip == true) View.INVISIBLE else View.VISIBLE
            strip.closing = value != null
        }

    /** Píxeles de más por abajo; ver `MeaCulpaService.nudge`. */
    var slack = 0
        set(value) { if (field != value) { field = value; requestLayout() } }

    /**
     * Margen inferior para la barra de navegación. Llega con la ventana ya medida, y en esa pasada
     * el sistema no la deja crecer: hay que volver a pedirlo después o las teclas saldrían aplastadas.
     */
    var bottomInset = 0
        set(value) { if (field != value) { field = value; requestLayout(); post { requestLayout() } } }

    init {
        setBackgroundColor(palette.background)
        // Los globos de la primera fila se dibujan sobre la tira.
        clipChildren = false
        addView(strip)
        addView(keys)
    }

    private fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
    private val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        val w = exactly(width)
        bar?.measure(w, free)
        strip.measure(w, free)
        keys.measure(w, free)
        panel?.let {
            val room = keys.measuredHeight + if (it.coversStrip) strip.measuredHeight else 0
            it.view.measure(w, exactly(room))
        }
        val pad = (2 * resources.displayMetrics.density).toInt()
        setMeasuredDimension(width, (bar?.measuredHeight ?: 0) + strip.measuredHeight + keys.measuredHeight + pad + bottomInset + slack)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        var y = 0
        bar?.let { it.layout(0, 0, w, it.measuredHeight); y = it.measuredHeight }
        val body = y + strip.measuredHeight
        strip.layout(0, y, w, body)
        keys.layout(0, body, w, body + keys.measuredHeight)
        panel?.let { it.view.layout(0, if (it.coversStrip) y else body, w, body + keys.measuredHeight) }
    }
}
