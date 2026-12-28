package io.github.ignaciopmon.meaculpa.ime

import android.content.Context

/** Escribir por voz. */
class Dictation(private val context: Context, private val desk: Desk, private val listener: Listener) {
    interface Listener {
        fun onListening(on: Boolean)
        fun onHeard(text: String, done: Boolean)
    }

    fun toggle() = Unit
    fun stop() = Unit
}
