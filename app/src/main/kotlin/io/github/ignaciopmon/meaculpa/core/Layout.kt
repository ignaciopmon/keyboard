package io.github.ignaciopmon.meaculpa.core

enum class KeyKind { CHAR, SPACE, SHIFT, BACKSPACE, PAGE, EMOJI, ENTER }

/**
 * Una tecla en su posición "de fábrica".
 *
 * Todas las coordenadas del núcleo usan unidades de tecla: 1 en horizontal es el
 * ancho de una letra (un décimo del teclado) y 1 en vertical, el alto de una fila.
 * Así lo aprendido sirve aunque cambie el tamaño del teclado.
 */
class Key(
    val id: String,
    val kind: KeyKind,
    val label: String,
    val row: Int,
    val left: Float,
    val width: Float,
    val alternates: List<String> = emptyList(),
    val hint: String? = null,
) {
    val right get() = left + width
    val cx get() = left + width / 2f
    val cy get() = row + 0.5f

    /** Solo las teclas de ancho normal aprenden en horizontal: en la barra se pulsa en cualquier sitio. */
    val learnsX get() = kind == KeyKind.CHAR
    val learnsY get() = kind == KeyKind.CHAR || kind == KeyKind.SPACE

    val char: Char? get() = when (kind) {
        KeyKind.CHAR -> id[0]
        KeyKind.SPACE -> ' '
        else -> null
    }

    /** Distancia horizontal al centro; en teclas anchas, a la franja central. */
    fun offsetX(x: Float): Float {
        val slack = (width - 1f) / 2f
        val d = x - cx
        return if (slack <= 0f) d else Math.signum(d) * maxOf(0f, Math.abs(d) - slack)
    }

    override fun toString() = "Key($id)"
}

class KeyLayout(val rows: List<List<Key>>) {
    val keys: List<Key> = rows.flatten()
    val columns = COLUMNS
    val rowCount = rows.size
    private val byChar = keys.filter { it.char != null }.associateBy { it.char!! }

    fun keyFor(char: Char): Key? = byChar[char] ?: byChar[Letters.base(char)]

    companion object {
        const val COLUMNS = 10f
    }
}

enum class Page { LETTERS, SYMBOLS, SYMBOLS_MORE, NUMBERS }

object Layouts {
    private val ACCENTS = mapOf(
        'a' to "áàäâãåæª", 'e' to "éèëêę€", 'i' to "íìïî", 'o' to "óòöôõøœº", 'u' to "úüùû",
        'c' to "ç", 'n' to "ñ", 's' to "ß", 'y' to "ý", 'l' to "·",
    )

    private val SYMBOL_ALTERNATES = mapOf(
        ":" to ";", "€" to "$£¥", "?" to "¿", "!" to "¡", "-" to "–—_", "\"" to "“”«»",
        "'" to "‘’`", "(" to "[{<", ")" to "]}>", "+" to "±×", "/" to "\\|", "0" to "º∞", "1" to "½¼¹", "2" to "²", "3" to "³¾",
        "%" to "‰", "*" to "†•",
    )

    fun of(page: Page, numberRow: Boolean): KeyLayout = when (page) {
        Page.LETTERS -> letters(numberRow)
        Page.SYMBOLS -> symbols(
            listOf("1234567890", "@#€&-+*()/", "_\"':¿?¡!"), "abc", "=\\<", numberRow,
        )
        Page.SYMBOLS_MORE -> symbols(
            listOf("~`|•√π÷×¶∆", "£$¥^°={}\\%", "©®™✓[]<>"), "abc", "?123", numberRow,
        )
        Page.NUMBERS -> numbers()
    }

    /** Para campos de números y teléfonos: cinco columnas de teclas grandes. */
    private fun numbers(): KeyLayout {
        fun char(c: Char, row: Int, column: Int, alternates: String = "") =
            Key(c.toString(), KeyKind.CHAR, c.toString(), row, column * 2f, 2f, alternates.map { it.toString() })
        fun digits(from: Char, row: Int) = List(3) { char(from + it, row, it + 1) }
        return KeyLayout(
            listOf(
                listOf(char('+', 0, 0, "()")) + digits('1', 0) + Key("backspace", KeyKind.BACKSPACE, "", 0, 8f, 2f),
                listOf(char('-', 1, 0, "/_")) + digits('4', 1) + Key("space", KeyKind.SPACE, "", 1, 8f, 2f),
                listOf(char('*', 2, 0, "×")) + digits('7', 2) + char('#', 2, 4, "%"),
                listOf(
                    Key("page", KeyKind.PAGE, "abc", 3, 0f, 2f), char(',', 3, 1, ":;"), char('0', 3, 2),
                    char('.', 3, 3, ":/"), Key("enter", KeyKind.ENTER, "", 3, 8f, 2f),
                ),
            ),
        )
    }

    fun letters(numberRow: Boolean): KeyLayout {
        val rows = mutableListOf<List<Key>>()
        if (numberRow) rows += charRow("1234567890", rows.size, 0f)
        val top = "qwertyuiop"
        rows += top.mapIndexed { i, c ->
            val digit = "1234567890"[i].toString().takeIf { !numberRow }
            val accents = ACCENTS[c].orEmpty().map { it.toString() }
            Key(c.toString(), KeyKind.CHAR, c.toString(), rows.size, i.toFloat(), 1f, listOfNotNull(digit) + accents, digit)
        }
        rows += charRow("asdfghjklñ", rows.size, 0f)
        val r = rows.size
        rows += listOf(Key("shift", KeyKind.SHIFT, "", r, 0f, 1.5f)) +
            charRow("zxcvbnm", r, 1.5f) +
            Key("backspace", KeyKind.BACKSPACE, "", r, 8.5f, 1.5f)
        rows += bottomRow(rows.size, "?123")
        return KeyLayout(rows)
    }

    private fun symbols(chars: List<String>, letters: String, more: String, numberRow: Boolean): KeyLayout {
        val rows = mutableListOf<List<Key>>()
        // Con fila de números el teclado tiene cinco filas: se rellena para no cambiar de alto.
        if (numberRow) rows += charRow(if (more == "?123") "¹²³⁴⁵⁶⁷⁸⁹⁰" else "[]{}<>\\|~^", 0, 0f)
        rows += charRow(chars[0], rows.size, 0f)
        rows += charRow(chars[1], rows.size, 0f)
        val r = rows.size
        rows += listOf(Key("more", KeyKind.PAGE, more, r, 0f, 1f)) +
            charRow(chars[2], r, 1f) +
            Key("backspace", KeyKind.BACKSPACE, "", r, 9f, 1f)
        rows += bottomRow(rows.size, letters)
        return KeyLayout(rows)
    }

    private fun charRow(chars: String, row: Int, left: Float) = chars.mapIndexed { i, c ->
        val alternates = (ACCENTS[c] ?: SYMBOL_ALTERNATES[c.toString()]).orEmpty()
        Key(c.toString(), KeyKind.CHAR, c.toString(), row, left + i, 1f, alternates.map { it.toString() })
    }

    private fun bottomRow(row: Int, pageLabel: String) = listOf(
        Key("page", KeyKind.PAGE, pageLabel, row, 0f, 1.5f),
        Key(",", KeyKind.CHAR, ",", row, 1.5f, 1f, listOf(";", ":", "¿", "¡", "(", ")", "\"")),
        Key("emoji", KeyKind.EMOJI, "", row, 2.5f, 1f),
        Key("space", KeyKind.SPACE, "", row, 3.5f, 4f),
        Key(".", KeyKind.CHAR, ".", row, 7.5f, 1f, listOf("?", "!", "…", "-", "@", "#", "/")),
        Key("enter", KeyKind.ENTER, "", row, 8.5f, 1.5f),
    )
}

object Letters {
    private const val ACCENTED = "áàäâãåéèëêęíìïîóòöôõøúüùûçý"
    private const val PLAIN = "aaaaaaeeeeeiiiioooooouuuucy"

    /** Letra de la tecla con la que se escribe [c]: á → a, pero ñ → ñ porque tiene tecla propia. */
    fun base(c: Char): Char {
        val lower = Character.toLowerCase(c)
        val i = ACCENTED.indexOf(lower)
        return if (i >= 0) PLAIN[i] else lower
    }

    fun fold(word: String): String = buildString(word.length) { word.forEach { append(base(it)) } }

    /** Como [fold], pero también con la ñ: "manana" y "mañana" son la misma palabra mal acentuada. */
    fun bare(word: String): String = fold(word).replace('ñ', 'n')

    fun isWordChar(c: Char) = Character.isLetter(c)

    /** Aplica a [word] las mayúsculas con las que se tecleó [typed]. */
    fun matchCase(word: String, typed: String): String = when {
        typed.isEmpty() -> word
        typed.length > 1 && typed.all { !Character.isLetter(it) || Character.isUpperCase(it) } -> word.uppercase()
        // "iPhone" empieza la frase tal cual.
        Character.isLowerCase(word[0]) && word.any(Character::isUpperCase) -> word
        Character.isUpperCase(typed[0]) -> word.replaceFirstChar { it.uppercaseChar() }
        else -> word
    }
}
