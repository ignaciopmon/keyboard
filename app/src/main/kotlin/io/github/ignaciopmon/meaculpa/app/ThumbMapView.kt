package io.github.ignaciopmon.meaculpa.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import io.github.ignaciopmon.meaculpa.core.Geometry
import io.github.ignaciopmon.meaculpa.core.Key
import io.github.ignaciopmon.meaculpa.core.KeyKind
import io.github.ignaciopmon.meaculpa.core.KeyLayout
import io.github.ignaciopmon.meaculpa.ime.KeyboardPainter
import io.github.ignaciopmon.meaculpa.ime.Palette
import io.github.ignaciopmon.meaculpa.ime.alpha
import io.github.ignaciopmon.meaculpa.ime.mix
import kotlin.math.min

/** Mapa de los pulgares: las teclas de fábrica en línea fina, las tuyas encima y una mancha donde cae el dedo. */
@SuppressLint("ViewConstructor")
class ThumbMapView(context: Context, palette: Palette, private val layout: KeyLayout) : View(context) {
    private val painter = KeyboardPainter(context, palette)
    private val factory = KeyboardPainter(context, palette)
    private val density = resources.displayMetrics.density
    private var geometry = Geometry(layout)
    private var selected: Key? = null

    /** Sin toques todavía no hay manchas que enseñar. */
    var learned = false
        set(value) { field = value; invalidate() }
    var onSelect: ((Key) -> Unit)? = null

    fun show(geometry: Geometry) {
        this.geometry = geometry
        place()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        setMeasuredDimension(w, (w / 10f * 1.4f * layout.rowCount).toInt() + (8 * density).toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = place()

    private fun place() {
        if (width == 0) return
        val pad = 4 * density
        val ux = (width - 2 * pad) / layout.columns
        val uy = (height - 2 * pad) / layout.rowCount
        painter.place(geometry, pad, pad, ux, uy)
        factory.place(Geometry(layout), pad, pad, ux, uy)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val p = painter.palette
        for (key in painter.keys) {
            val base = if (key.key.kind == KeyKind.ENTER) p.special else painter.baseColor(key.key)
            painter.shape(canvas, key, if (key.key === selected) mix(base, p.accent, 0.4f) else base)
        }
        if (learned) layout.keys.forEachIndexed { i, key ->
            val fit = geometry.fits[i]
            if (key.kind != KeyKind.CHAR) return@forEachIndexed
            val x = painter.toPxX(key.cx + fit.dx)
            val y = painter.toPxY(key.cy + fit.dy)
            painter.ellipse(canvas, x, y, fit.sx * painter.unitX, fit.sy * painter.unitY, alpha(p.accent, 0.26f))
            painter.ellipse(canvas, x, y, fit.sx * painter.unitX * 0.5f, fit.sy * painter.unitY * 0.5f, alpha(p.accent, 0.3f))
        }
        for (key in factory.keys) {
            if (key.key.learnsY) painter.outline(canvas, key, alpha(p.muted, 0.38f), 1f * density)
            if (key.key.kind == KeyKind.CHAR) {
                painter.text(canvas, key.key.label, key.cx, key.cy, min(painter.unitX, painter.unitY) * 0.5f, p.text)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) return true
        if (event.actionMasked != MotionEvent.ACTION_UP) return false
        val key = geometry.hitTest(painter.toUnitX(event.x), painter.toUnitY(event.y))
        if (key.learnsY) {
            selected = key
            onSelect?.invoke(key)
            invalidate()
        }
        return true
    }
}
