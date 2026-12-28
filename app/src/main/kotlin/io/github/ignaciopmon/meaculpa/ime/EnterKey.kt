package io.github.ignaciopmon.meaculpa.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo

/**
 * Cómo se porta Intro donde caben varias líneas. APP: lo que pida el campo, que en un chat o una nota es saltar de
 * línea y en un buscador, buscar. SEND: como la de un ordenador, envía aunque el campo pida saltos, si la app sabe
 * enviar. Mantenerla pulsada hace siempre lo contrario.
 */
enum class EnterMode { APP, SEND }

enum class EnterAction { NEW_LINE, GO, NEXT, SEARCH, SEND, DONE }

/** Qué hace Intro en un campo al tocarla y al mantenerla pulsada. */
class EnterKey(info: EditorInfo?, mode: EnterMode) {
    /** De qué manera: la acción del campo, la tecla de verdad, esa tecla con Mayús o un salto escrito como texto. */
    enum class Way { ACTION, KEY, SHIFTED, TEXT }

    private val type = info?.inputType ?: InputType.TYPE_CLASS_TEXT
    private val options = info?.imeOptions ?: 0
    /** Android se lo pone a todo campo de varias líneas, lo haya pedido la app o no. */
    private val discreet = options and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0

    /** La acción que ha declarado la app; NEW_LINE si no hay ninguna. */
    private val declared = when (options and EditorInfo.IME_MASK_ACTION) {
        EditorInfo.IME_ACTION_GO -> EnterAction.GO
        EditorInfo.IME_ACTION_SEARCH -> EnterAction.SEARCH
        EditorInfo.IME_ACTION_SEND -> EnterAction.SEND
        // A un campo de varias líneas sin acción Android le pone una de estas dos: en una nota, cambiarían de
        // casilla o esconderían el teclado.
        EditorInfo.IME_ACTION_NEXT -> EnterAction.NEXT.takeUnless { discreet }
        EditorInfo.IME_ACTION_DONE -> EnterAction.DONE.takeUnless { discreet }
        else -> null
    } ?: if (info?.actionLabel != null) EnterAction.GO else EnterAction.NEW_LINE

    private val acts = declared != EnterAction.NEW_LINE
    private val isText = type and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT
    private val isWeb = isText && type and InputType.TYPE_MASK_VARIATION == InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT
    private val isPassword = info != null && EditorTarget.isPassword(info)

    /**
     * ¿Tiene sentido un salto de línea? Hay chats que dicen ser de una línea para que se vea su «enviar», y
     * Firefox marca los suyos de otra manera.
     */
    private val hasLines = type == InputType.TYPE_NULL || isText && (
        type and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0 || declared == EnterAction.SEND && !isPassword ||
            !acts && type and InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE != 0
        )

    /**
     * El salto de línea a mano. Chrome convierte un "\n" en la tecla Intro, que en un editor con formato es un
     * párrafo nuevo y en muchos chats, enviar; con Mayús es solo un salto. Y si Intro ya es la tecla de verdad
     * porque la app no declara nada, algunas (Telegram) también envían al ver llegar un "\n".
     */
    private val line = when {
        isWeb && hasLines || type == InputType.TYPE_NULL -> Way.SHIFTED
        mode == EnterMode.SEND && !acts -> Way.SHIFTED
        else -> Way.TEXT
    }

    /** Un buscador o una dirección no quieren líneas, aunque a la app se le haya olvidado decir que tienen una sola. */
    private val seeks = options and EditorInfo.IME_MASK_ACTION in listOf(EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_GO)

    val tap = when {
        acts && (mode == EnterMode.SEND || !discreet || seeks) -> Way.ACTION
        // En una página, la tecla de verdad: es la web quien sabe si toca párrafo, otro punto de la lista o enviar.
        mode == EnterMode.SEND || !hasLines || type == InputType.TYPE_NULL || isWeb && !acts -> Way.KEY
        else -> line
    }

    /** null si no hay otra cosa que hacer: mantenerla pulsada es tocarla. */
    val hold = when {
        !hasLines -> null
        tap != line -> line
        acts -> Way.ACTION
        else -> Way.KEY
    }

    /** Lo que tiene que enseñar la tecla, y su globo al mantenerla. */
    val shown = icon(tap)
    val held = hold?.let(::icon)

    private fun icon(way: Way) = if (way == Way.ACTION) declared else EnterAction.NEW_LINE
}
