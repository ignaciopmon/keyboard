package io.github.ignaciopmon.meaculpa.ime

import android.content.Context
import android.content.SharedPreferences
import android.graphics.PointF
import java.util.Locale
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

enum class Theme { SYSTEM, LIGHT, DARK, BLACK }

/** Forma de las teclas: rectángulos de esquinas suaves o píldoras. */
enum class KeyShape { CLASSIC, ROUND }

/** Teclado encogido hacia un lado para llegar a todo con un pulgar. */
enum class Hand { BOTH, LEFT, RIGHT }

/**
 * Ajustes, en el almacenamiento que Android abre nada más arrancar: así el teclado
 * también funciona antes de desbloquear el móvil por primera vez.
 */
class Settings(context: Context) {
    val prefs: SharedPreferences =
        context.createDeviceProtectedStorageContext().getSharedPreferences("settings", Context.MODE_PRIVATE)

    // --- Escritura
    var adapt by flag("adapt", true)
    var correct by flag("correct", true)
    var suggest by flag("suggest", true)
    var predict by flag("predict", true)
    var confess by flag("confess", true)
    /** Escribir sin levantar el dedo de una letra a otra, y borrar palabras deslizando desde borrar. */
    var glide by flag("glide", true)
    var glideTrail by flag("glideTrail", true)
    /** Aquí se cambia cómo se porta Intro mientras no se elija otra cosa en la app. */
    var enter by choice("enter", EnterMode.entries, EnterMode.APP)
    /** Mientras está puesto no se aprende ni se guarda nada. */
    var incognito by flag("incognito", false)

    // --- Aspecto
    var theme by choice("theme", Theme.entries, Theme.SYSTEM)
    var keyShape by choice("keyShape", KeyShape.entries, KeyShape.CLASSIC)
    var wallpaper by flag("wallpaper", true)
    var borders by flag("borders", true)
    var numberRow by flag("numberRow", false)
    /** Tecla de emojis junto a la barra; sin ella, los emojis salen al mantener pulsada la coma. */
    var emojiKey by flag("emojiKey", false)
    var popups by flag("popups", true)
    var vibrate by flag("vibrate", true)
    /** Dibujar las teclas con la forma aprendida en vez de rectas. */
    var molded by flag("molded", false)
    var footprints by flag("footprints", false)

    // --- Tamaño y sitio
    /** Alto del teclado respecto al normal, en tanto por ciento. */
    var height: Int
        get() = prefs.getInt("height", 100).coerceIn(MIN_HEIGHT, MAX_HEIGHT)
        set(value) = prefs.edit().putInt("height", value).apply()
    var hand by choice("hand", Hand.entries, Hand.BOTH)
    /** Ancho del teclado a una mano, en tanto por ciento de la pantalla. */
    var handWidth: Int
        get() = prefs.getInt("handWidth", HAND_WIDTH).coerceIn(MIN_HAND_WIDTH, MAX_HAND_WIDTH)
        set(value) = prefs.edit().putInt("handWidth", value).apply()
    /** La última mano usada: a la que se vuelve desde la tira. */
    var lastHand by choice("lastHand", Hand.entries, Hand.RIGHT)
    /** Aire entre las teclas y el borde de abajo, en dp. */
    var lift: Int
        get() = prefs.getInt("lift", 0).coerceIn(0, MAX_LIFT)
        set(value) = prefs.edit().putInt("lift", value).apply()
    var floating by flag("floating", false)
    /** Ancho del teclado flotante, en tanto por ciento del lado corto de la pantalla. */
    var floatWidth: Int
        get() = prefs.getInt("floatWidth", FLOAT_WIDTH).coerceIn(MIN_FLOAT_WIDTH, MAX_FLOAT_WIDTH)
        set(value) = prefs.edit().putInt("floatWidth", value).apply()

    /** Dónde flota en cada postura: qué parte del hueco libre le queda a la izquierda y qué parte encima. */
    fun floatAt(landscape: Boolean) = PointF(
        prefs.getFloat("floatX$landscape", 0.5f).coerceIn(0f, 1f), prefs.getFloat("floatY$landscape", 0.8f).coerceIn(0f, 1f),
    )
    fun setFloatAt(landscape: Boolean, x: Float, y: Float) =
        prefs.edit().putFloat("floatX$landscape", x).putFloat("floatY$landscape", y).apply()

    // --- Portapapeles, traducción
    var clipboard by flag("clipboard", true)
    var clipboardChip by flag("clipboardChip", true)
    var translateFrom by word("translateFrom", "es")
    var translateTo by word("translateTo", "en")
    /** Últimos idiomas usados al traducir, separados por espacios. */
    var translateRecent by word("translateRecent", "")

    /** Accesos en el orden elegido: los primeros [STRIP_SIZE] van en la tira y el resto en el menú. */
    var shortcuts: List<Shortcut>
        get() {
            val saved = prefs.getString("shortcuts", null)?.split(' ')?.mapNotNull { name -> Shortcut.entries.firstOrNull { it.name == name } }.orEmpty().distinct()
            return saved + (Shortcut.entries - saved.toSet())
        }
        set(value) = prefs.edit().putString("shortcuts", value.joinToString(" ") { it.name }).apply()

    var languages: Set<String>
        get() = prefs.getStringSet("languages", null)?.toSet() ?: defaultLanguages()
        set(value) = prefs.edit().putStringSet("languages", value).apply()

    /** Español siempre; además, los idiomas del móvil que conocemos. */
    private fun defaultLanguages(): Set<String> {
        val locales = android.content.res.Resources.getSystem().configuration.locales
        val phone = (0 until locales.size()).map { locales[it].language.lowercase(Locale.ROOT) }
        return (listOf("es") + phone.filter { it in LANGUAGES }).toSet()
    }

    private fun flag(name: String, default: Boolean) = property({ prefs.getBoolean(name, default) }) { putBoolean(name, it) }
    private fun word(name: String, default: String) = property({ prefs.getString(name, null) ?: default }) { putString(name, it) }

    /** Se guarda el ordinal: no reordenar los valores de un ajuste ya publicado. */
    private fun <T : Enum<T>> choice(name: String, values: List<T>, default: T) =
        property({ values.getOrElse(prefs.getInt(name, default.ordinal)) { default } }) { putInt(name, it.ordinal) }

    private fun <T> property(read: () -> T, write: SharedPreferences.Editor.(T) -> Unit) = object : ReadWriteProperty<Any?, T> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = read()
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) = prefs.edit().apply { write(value) }.apply()
    }

    companion object {
        /** Emojis recientes, separados por espacios. */
        const val EMOJI = "emoji"
        /** Emoticonos recientes, uno por línea. */
        const val KAOMOJI = "kaomoji"
        /** Emojis con tono o persona elegidos: el emoji y su variante, por parejas. */
        const val EMOJI_CHOSEN = "emojiChosen"
        val EMOJI_KEYS = setOf(EMOJI, KAOMOJI, EMOJI_CHOSEN)
        val LANGUAGES = listOf("es", "en", "pt")
        const val MIN_HEIGHT = 80
        const val MAX_HEIGHT = 130
        const val HAND_WIDTH = 82
        const val MIN_HAND_WIDTH = 60
        const val MAX_HAND_WIDTH = 92
        const val MAX_LIFT = 80
        const val FLOAT_WIDTH = 78
        const val MIN_FLOAT_WIDTH = 60
        const val MAX_FLOAT_WIDTH = 96
        /** Los que solo mueven o estiran el teclado: se aplican sin interrumpir lo que se escribe. */
        val PLACING = setOf("height", "hand", "handWidth", "lastHand", "lift", "floating", "floatWidth", "floatXtrue", "floatYtrue", "floatXfalse", "floatYfalse")
        const val STRIP_SIZE = 4
    }
}
