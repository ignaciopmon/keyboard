package io.github.ignaciopmon.meaculpa.ime

import android.content.Context
import android.graphics.Typeface
import android.util.Log
import io.github.ignaciopmon.meaculpa.R

/** Google Sans Flex (licencia OFL) para todo el teclado y la app. */
class Fonts private constructor(val regular: Typeface, val medium: Typeface) {
    companion object {
        private var loaded: Fonts? = null

        fun of(context: Context): Fonts = loaded ?: runCatching {
            Fonts(context.resources.getFont(R.font.flex_regular), context.resources.getFont(R.font.flex_medium)).also { loaded = it }
        }.getOrElse {
            Log.e("MeaCulpa", "No se puede cargar la letra", it)
            Fonts(Typeface.create("sans-serif", Typeface.NORMAL), Typeface.create("sans-serif-medium", Typeface.NORMAL))
        }
    }
}
