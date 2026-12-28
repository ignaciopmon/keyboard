package io.github.ignaciopmon.meaculpa.ime

import android.content.Context
import android.graphics.Typeface
import android.util.Log
import io.github.ignaciopmon.meaculpa.R

/** Google Sans de 17 puntos (licencia OFL) para todo el teclado y la app. [bold] solo tiene cifras: las de las esquinas. */
class Fonts private constructor(val regular: Typeface, val medium: Typeface, val bold: Typeface) {
    companion object {
        private var loaded: Fonts? = null

        fun of(context: Context): Fonts = loaded ?: runCatching {
            val from = context.resources
            Fonts(from.getFont(R.font.sans_regular), from.getFont(R.font.sans_medium), from.getFont(R.font.sans_bold)).also { loaded = it }
        }.getOrElse {
            Log.e("MeaCulpa", "No se puede cargar la letra", it)
            Fonts(Typeface.create("sans-serif", Typeface.NORMAL), Typeface.create("sans-serif-medium", Typeface.NORMAL), Typeface.DEFAULT_BOLD)
        }
    }
}
