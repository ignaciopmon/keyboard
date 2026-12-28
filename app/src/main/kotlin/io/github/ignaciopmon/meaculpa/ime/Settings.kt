package io.github.ignaciopmon.meaculpa.ime

import android.content.Context
import android.content.SharedPreferences
import java.util.Locale

enum class Theme { SYSTEM, LIGHT, DARK, BLACK }

/**
 * Ajustes, en el almacenamiento que Android abre nada más arrancar: así el teclado
 * también funciona antes de desbloquear el móvil por primera vez.
 */
class Settings(context: Context) {
    val prefs: SharedPreferences =
        context.createDeviceProtectedStorageContext().getSharedPreferences("settings", Context.MODE_PRIVATE)

    var adapt by flag("adapt", true)
    var correct by flag("correct", true)
    var suggest by flag("suggest", true)
    var vibrate by flag("vibrate", true)
    var footprints by flag("footprints", true)
    var confess by flag("confess", true)
    var numberRow by flag("numberRow", false)
    var wallpaper by flag("wallpaper", true)

    var theme: Theme
        get() = Theme.entries.getOrElse(prefs.getInt("theme", 0)) { Theme.SYSTEM }
        set(value) = prefs.edit().putInt("theme", value.ordinal).apply()

    /** Alto del teclado respecto al normal, en tanto por ciento. */
    var height: Int
        get() = prefs.getInt("height", 100).coerceIn(MIN_HEIGHT, MAX_HEIGHT)
        set(value) = prefs.edit().putInt("height", value).apply()

    var languages: Set<String>
        get() = prefs.getStringSet("languages", null)?.toSet() ?: defaultLanguages()
        set(value) = prefs.edit().putStringSet("languages", value).apply()

    /** Español siempre; además, los idiomas del móvil que conocemos. */
    private fun defaultLanguages(): Set<String> {
        val locales = android.content.res.Resources.getSystem().configuration.locales
        val phone = (0 until locales.size()).map { locales[it].language.lowercase(Locale.ROOT) }
        return (listOf("es") + phone.filter { it in LANGUAGES }).toSet()
    }

    private fun flag(name: String, default: Boolean) = object : kotlin.properties.ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = prefs.getBoolean(name, default)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: Boolean) =
            prefs.edit().putBoolean(name, value).apply()
    }

    companion object {
        /** Emojis recientes, separados por espacios. */
        const val EMOJI = "emoji"
        val LANGUAGES = listOf("es", "en", "pt")
        const val MIN_HEIGHT = 80
        const val MAX_HEIGHT = 130
    }
}
