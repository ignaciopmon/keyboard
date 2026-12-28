package io.github.ignaciopmon.meaculpa.ime

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import io.github.ignaciopmon.meaculpa.core.LocalField

/** La barra de traducir mientras se escribe: idiomas y la frase original; la traducción va a la app. */
@SuppressLint("ViewConstructor")
class TranslateBar(context: Context, private val desk: Desk, private val listener: Listener) : View(context) {
    interface Listener {
        /** La traducción de lo que hay en el campo; con [done], definitiva. */
        fun onTranslation(text: String, done: Boolean)
        fun onCloseTranslation()
    }

    /** Lo que se teclea mientras la barra está abierta. */
    val field = LocalField()

    /** Da por escrita la traducción y empieza otra frase: se ha tocado en otro sitio de la app. */
    fun restart() = Unit
}
