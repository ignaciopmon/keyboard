package io.github.ignaciopmon.meaculpa.ime

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import androidx.annotation.ColorInt
import androidx.annotation.ColorRes
import androidx.annotation.RequiresApi

/**
 * Colores del teclado y de la app, con los papeles de Material 3 que usan los teclados de Android.
 * Con Android 12 o más salen del fondo de pantalla.
 */
data class Palette(
    val dark: Boolean,
    @ColorInt val background: Int,
    /** Teclas de letra, barra espaciadora, círculo del micrófono y píldoras de los paneles. */
    @ColorInt val key: Int,
    @ColorInt val keyPressed: Int,
    /** Mayúsculas, borrar, ?123, coma, punto e Intro. */
    @ColorInt val special: Int,
    @ColorInt val onSpecial: Int,
    @ColorInt val text: Int,
    @ColorInt val muted: Int,
    /** Lo elegido: interruptores, pestaña activa, variante bajo el dedo. */
    @ColorInt val accent: Int,
    @ColorInt val onAccent: Int,
    /** Lo elegido, en suave: categoría activa, botón de cerrar un panel. */
    @ColorInt val tonal: Int,
    @ColorInt val onTonal: Int,
    @ColorInt val popup: Int,
    @ColorInt val outline: Int,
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
        val base = when {
            !wallpaper || Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> own(dark)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> roles(context, dark)
            else -> tones(context, dark)
        }
        return if (theme == Theme.BLACK) base.black() else base
    }

    /** Sin colores del fondo: el azul neutro de serie. */
    private fun own(dark: Boolean) = if (dark) Palette(
        dark = true,
        background = 0xFF1A1C1E.toInt(), key = 0xFF35393D.toInt(), keyPressed = 0xFF50555A.toInt(),
        special = 0xFF004A77.toInt(), onSpecial = 0xFFC2E7FF.toInt(),
        text = 0xFFE3E3E3.toInt(), muted = 0xFFC4C7C5.toInt(),
        accent = 0xFFA8C7FA.toInt(), onAccent = 0xFF062E6F.toInt(),
        tonal = 0xFF0842A0.toInt(), onTonal = 0xFFD3E3FD.toInt(),
        popup = 0xFF44494E.toInt(), outline = 0xFF444746.toInt(),
        blame = BLAME_DARK, onBlame = ON_BLAME_DARK,
    ) else Palette(
        dark = false,
        background = 0xFFE7EEF6.toInt(), key = Color.WHITE, keyPressed = 0xFFD5DBE3.toInt(),
        special = 0xFFD3E3FD.toInt(), onSpecial = 0xFF0842A0.toInt(),
        text = 0xFF1B1B1B.toInt(), muted = 0xFF444746.toInt(),
        accent = 0xFF0B57D0.toInt(), onAccent = Color.WHITE,
        tonal = 0xFFD3E3FD.toInt(), onTonal = 0xFF0842A0.toInt(),
        popup = Color.WHITE, outline = 0xFFC4C7C5.toInt(),
        blame = BLAME_LIGHT, onBlame = Color.WHITE,
    )

    /** Desde Android 14 el sistema publica cada papel ya calculado. */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun roles(context: Context, dark: Boolean): Palette {
        fun c(@ColorRes light: Int, @ColorRes night: Int) = context.getColor(if (dark) night else light)
        val key = c(android.R.color.system_surface_container_lowest_light, android.R.color.system_surface_bright_dark)
        val text = c(android.R.color.system_on_surface_light, android.R.color.system_on_surface_dark)
        return Palette(
            dark = dark,
            background = c(android.R.color.system_surface_container_light, android.R.color.system_surface_container_dark),
            key = key,
            keyPressed = mix(key, text, 0.16f),
            special = c(android.R.color.system_secondary_container_light, android.R.color.system_secondary_container_dark),
            onSpecial = c(android.R.color.system_on_secondary_container_light, android.R.color.system_on_secondary_container_dark),
            text = text,
            muted = c(android.R.color.system_on_surface_variant_light, android.R.color.system_on_surface_variant_dark),
            accent = c(android.R.color.system_primary_light, android.R.color.system_primary_dark),
            onAccent = c(android.R.color.system_on_primary_light, android.R.color.system_on_primary_dark),
            tonal = c(android.R.color.system_primary_container_light, android.R.color.system_primary_container_dark),
            onTonal = c(android.R.color.system_on_primary_container_light, android.R.color.system_on_primary_container_dark),
            popup = if (dark) mix(key, text, 0.08f) else key,
            outline = c(android.R.color.system_outline_variant_light, android.R.color.system_outline_variant_dark),
            blame = if (dark) BLAME_DARK else BLAME_LIGHT, onBlame = if (dark) ON_BLAME_DARK else Color.WHITE,
        )
    }

    /** En Android 12 y 13 solo hay escalas de tonos: los papeles se sacan de ellas. */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun tones(context: Context, dark: Boolean): Palette {
        fun c(@ColorRes id: Int) = context.getColor(id)
        val key = if (dark) mix(c(android.R.color.system_neutral1_800), c(android.R.color.system_neutral1_700), 0.4f) else c(android.R.color.system_neutral1_0)
        val text = c(if (dark) android.R.color.system_neutral1_100 else android.R.color.system_neutral1_900)
        return if (dark) Palette(
            dark = true,
            background = mix(c(android.R.color.system_neutral1_900), c(android.R.color.system_neutral1_800), 0.2f), key = key, keyPressed = mix(key, text, 0.16f),
            special = c(android.R.color.system_accent2_700), onSpecial = c(android.R.color.system_accent2_100),
            text = text, muted = c(android.R.color.system_neutral2_200),
            accent = c(android.R.color.system_accent1_200), onAccent = c(android.R.color.system_accent1_800),
            tonal = c(android.R.color.system_accent1_700), onTonal = c(android.R.color.system_accent1_100),
            popup = mix(key, text, 0.08f), outline = c(android.R.color.system_neutral2_700),
            blame = BLAME_DARK, onBlame = ON_BLAME_DARK,
        ) else Palette(
            dark = false,
            background = mix(c(android.R.color.system_neutral1_50), c(android.R.color.system_neutral1_100), 0.2f),
            key = key, keyPressed = mix(key, text, 0.16f),
            special = c(android.R.color.system_accent2_100), onSpecial = c(android.R.color.system_accent2_900),
            text = text, muted = c(android.R.color.system_neutral2_700),
            accent = c(android.R.color.system_accent1_600), onAccent = c(android.R.color.system_accent1_0),
            tonal = c(android.R.color.system_accent1_100), onTonal = c(android.R.color.system_accent1_900),
            popup = key, outline = c(android.R.color.system_neutral2_200),
            blame = BLAME_LIGHT, onBlame = Color.WHITE,
        )
    }

    private fun Palette.black() = copy(
        background = Color.BLACK, key = mix(Color.BLACK, key, 0.7f), special = mix(Color.BLACK, special, 0.75f),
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
