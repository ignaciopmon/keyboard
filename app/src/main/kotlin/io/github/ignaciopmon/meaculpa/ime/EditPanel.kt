package io.github.ignaciopmon.meaculpa.ime

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.view.inputmethod.InputConnection

/** Edición de texto: mover el cursor, seleccionar, copiar, cortar y pegar. */
@SuppressLint("ViewConstructor")
class EditPanel(context: Context, private val desk: Desk) : View(context), Panel {
    override val view get() = this
    override val coversStrip = true
}

/** Órdenes de edición sobre el campo de la app. */
class Editing(private val connection: () -> InputConnection?) {
    fun perform(action: Edit) = Unit
}
