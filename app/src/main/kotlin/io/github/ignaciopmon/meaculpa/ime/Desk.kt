package io.github.ignaciopmon.meaculpa.ime

import android.content.Intent
import android.view.View
import android.view.inputmethod.EditorInfo
import io.github.ignaciopmon.meaculpa.R

/** Los accesos de la tira y del menú, en su orden de serie. */
enum class Shortcut(val icon: Int, val label: Int, /** Abre un panel: en el menú lleva una flecha. */ val opens: Boolean = false) {
    CLIPBOARD(R.drawable.ic_clipboard, R.string.shortcut_clipboard, true),
    TRANSLATE(R.drawable.ic_translate, R.string.shortcut_translate),
    UNDO(R.drawable.ic_undo, R.string.shortcut_undo),
    SETTINGS(R.drawable.ic_settings, R.string.shortcut_settings),
    EDIT(R.drawable.ic_text_edit, R.string.shortcut_edit, true),
    EMOJI(R.drawable.ic_emoji, R.string.shortcut_emoji, true),
    ONE_HANDED(R.drawable.ic_one_hand, R.string.shortcut_one_handed),
    RESIZE(R.drawable.ic_resize, R.string.shortcut_resize),
    FLOATING(R.drawable.ic_floating, R.string.shortcut_floating),
    THEME(R.drawable.ic_theme, R.string.shortcut_theme),
    INCOGNITO(R.drawable.ic_incognito, R.string.shortcut_incognito),
    KEYBOARDS(R.drawable.ic_keyboard, R.string.shortcut_keyboards),
}

/** Lo que hay donde las teclas. */
enum class Place { KEYS, SHORTCUTS, CLIPBOARD, EDITING, EMOJI }

/** Órdenes sobre el texto de la app. */
enum class Edit { LEFT, RIGHT, UP, DOWN, START, END, SELECT, SELECT_ALL, COPY, CUT, PASTE, UNDO, REDO }

/** Un panel que ocupa el sitio de las teclas mientras está abierto. */
interface Panel {
    val view: View
    /** Trae su propia cabecera y tapa también la tira. Si cambia estando abierto, basta con `requestLayout()`. */
    val coversStrip: Boolean
    fun onOpen() = Unit
    fun onClose() = Unit
}

/** Lo que la tira, los paneles y la traducción pueden pedir. Lo cumple el servicio. */
interface Desk {
    val settings: Settings
    val palette: Palette
    /** El campo de la app; null si aún no hay ninguno. */
    val editor: EditorInfo?
    /** False en contraseñas, campos privados y modo incógnito: no se guarda nada de lo que se use. */
    val remembers: Boolean
    /** Accesos que ahora mismo están puestos. */
    val active: Set<Shortcut> get() = emptySet()
    /** Quien cumple [edit]: dice si se está seleccionando y si hay algo seleccionado. */
    val editing: Editing? get() = null

    fun show(place: Place)
    fun run(shortcut: Shortcut)
    fun edit(action: Edit)
    /** Escribe texto que no sale de las teclas: un emoji, algo pegado, un dictado. */
    fun insert(text: String)
    fun backspace(repeating: Boolean)
    /** Mensaje breve en la tira. */
    fun say(text: String)
    /** Abre una pantalla fuera del teclado. */
    fun launch(intent: Intent)
}
