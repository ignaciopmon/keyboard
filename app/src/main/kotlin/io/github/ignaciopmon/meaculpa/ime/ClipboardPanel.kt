package io.github.ignaciopmon.meaculpa.ime

import android.annotation.SuppressLint
import android.content.Context
import android.view.View

/** El historial del portapapeles. */
@SuppressLint("ViewConstructor")
class ClipboardPanel(context: Context, private val desk: Desk) : View(context), Panel {
    override val view get() = this
    override val coversStrip = true
}
