package io.github.ignaciopmon.meaculpa.ime

import android.annotation.SuppressLint
import android.content.Context
import android.view.View

/** El menú de accesos: dos columnas de píldoras, por páginas, que se pueden reordenar. */
@SuppressLint("ViewConstructor")
class ShortcutsPanel(context: Context, private val desk: Desk) : View(context), Panel {
    override val view get() = this
    override val coversStrip = false

    /** Abre directamente en modo de personalizar. */
    fun customize() = Unit
}
