package io.github.ignaciopmon.meaculpa.ime

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import androidx.annotation.ColorInt
import androidx.annotation.ColorRes

/** Colores del teclado y de la app. Con Android 12 o más salen del fondo de pantalla. */
data class Palette(
    val dark: Boolean,
    @ColorInt val background: Int,
    @ColorInt val key: Int,
    @ColorInt val keyPressed: Int,
    @ColorInt val special: Int,
    @ColorInt val text: Int,
    @ColorInt val muted: Int,
    @ColorInt val accent: Int,
    @ColorInt val onAccent: Int,
    @ColorInt val popup: Int,
    /** El color de "ha sido culpa mía". */
    @ColorInt val blame: Int,
    @ColorInt val onBlame: Int,
)

object Palettes {
    fun of(context: Context, theme: Theme, wallpaper: Boolean): Palette {
        val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        val dark = when (theme) {
            Theme.SYSTEM -> night
            Theme.LIGHT -> false
            Theme.DARK, Theme.BLACK -> true
        }
        val base = if (wallpaper && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) dynamic(context, dark) else own(dark)
        return if (theme == Theme.BLACK) base.black() else base
    }

    private fun own(dark: Boolean) = if (dark) Palette(
        dark = true,
        background = 0xFF14191C.toInt(), key = 0xFF2A3237.toInt(), keyPressed = 0xFF46535B.toInt(),
        special = 0xFF1E2529.toInt(), text = 0xFFE8EEF0.toInt(), muted = 0xFF93A1A8.toInt(),
        accent = 0xFF7FD1C7.toInt(), onAccent = 0xFF06302C.toInt(), popup = 0xFF3A454B.toInt(),
        blame = BLAME_DARK, onBlame = ON_BLAME_DARK,
    ) else Palette(
        dark = false,
        background = 0xFFDCE4E6.toInt(), key = 0xFFFBFDFD.toInt(), keyPressed = 0xFFB9C8CC.toInt(),
        special = 0xFFC8D4D7.toInt(), text = 0xFF152023.toInt(), muted = 0xFF56676D.toInt(),
        accent = 0xFF0E6E64.toInt(), onAccent = Color.WHITE, popup = 0xFFFFFFFF.toInt(),
        blame = BLAME_LIGHT, onBlame = Color.WHITE,
    )

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
    private fun dynamic(context: Context, dark: Boolean): Palette {
        fun c(@ColorRes id: Int) = context.getColor(id)
        return if (dark) Palette(
            dark = true,
            background = c(android.R.color.system_neutral1_900), key = c(android.R.color.system_neutral2_800),
            keyPressed = c(android.R.color.system_neutral2_600), special = mix(c(android.R.color.system_neutral1_900), c(android.R.color.system_neutral2_800), 0.45f),
            text = c(android.R.color.system_neutral1_50), muted = c(android.R.color.system_neutral2_400),
            accent = c(android.R.color.system_accent1_200), onAccent = c(android.R.color.system_accent1_800),
            popup = c(android.R.color.system_neutral2_700), blame = BLAME_DARK, onBlame = ON_BLAME_DARK,
        ) else Palette(
            dark = false,
            background = c(android.R.color.system_neutral2_100), key = c(android.R.color.system_neutral1_10),
            keyPressed = c(android.R.color.system_neutral2_300), special = c(android.R.color.system_neutral2_200),
            text = c(android.R.color.system_neutral1_900), muted = c(android.R.color.system_neutral2_600),
            accent = c(android.R.color.system_accent1_600), onAccent = c(android.R.color.system_accent1_0),
            popup = c(android.R.color.system_neutral1_0), blame = BLAME_LIGHT, onBlame = Color.WHITE,
        )
    }

    private fun Palette.black() = Palette(
        true, Color.BLACK, mix(Color.BLACK, key, 0.7f), keyPressed, mix(Color.BLACK, special, 0.55f),
        text, muted, accent, onAccent, popup, blame, onBlame,
    )

    private const val BLAME_LIGHT = 0xFFC23B22.toInt()
    private const val BLAME_DARK = 0xFFFF8A70.toInt()
    private const val ON_BLAME_DARK = 0xFF3D0B02.toInt()
}

@ColorInt
fun mix(@ColorInt from: Int, @ColorInt to: Int, t: Float): Int {
    val k = t.coerceIn(0f, 1f)
    fun ch(a: Int, b: Int) = (a + (b - a) * k).toInt()
    return Color.argb(
        ch(Color.alpha(from), Color.alpha(to)), ch(Color.red(from), Color.red(to)),
        ch(Color.green(from), Color.green(to)), ch(Color.blue(from), Color.blue(to)),
    )
}

@ColorInt
fun alpha(@ColorInt color: Int, a: Float): Int =
    Color.argb((Color.alpha(color) * a.coerceIn(0f, 1f)).toInt(), Color.red(color), Color.green(color), Color.blue(color))
