package io.github.ignaciopmon.meaculpa.core

/** Caracteres visibles: un emoji compuesto, una bandera o una letra con tilde suelta ocupan varios `Char`. */
object Graphemes {
    /** Longitud del último carácter visible de [text]. */
    fun last(text: String): Int {
        val end = text.length
        if (end == 0) return 0
        var start = previous(text, end)
        while (start > 0) {
            val before = previous(text, start)
            if (!joins(text, before, start)) break
            start = before
        }
        return end - start
    }

    /** Longitud del primer carácter visible de [text]. */
    fun first(text: String): Int {
        if (text.isEmpty()) return 0
        var end = next(text, 0)
        while (end < text.length && joins(text, previous(text, end), end)) end = next(text, end)
        return end
    }

    private fun previous(text: String, at: Int) = at - Character.charCount(Character.codePointBefore(text, at))
    private fun next(text: String, at: Int) = at + Character.charCount(Character.codePointAt(text, at))

    /** ¿Van juntos el carácter que empieza en [a] y el siguiente, que empieza en [b]? */
    private fun joins(text: String, a: Int, b: Int): Boolean {
        val left = Character.codePointAt(text, a)
        val right = Character.codePointAt(text, b)
        return when {
            left == ZWJ || right == ZWJ -> true
            right == 0xFE0F || right == 0x20E3 || right in 0x1F3FB..0x1F3FF || right in 0xE0020..0xE007F -> true
            Character.getType(right) == Character.NON_SPACING_MARK.toInt() -> true
            left in FLAGS && right in FLAGS -> {
                // Las banderas son parejas: cuenta cuántas mitades hay antes de esta.
                var n = 0
                var i = b
                while (i > 0) {
                    i = previous(text, i)
                    if (Character.codePointAt(text, i) !in FLAGS) break
                    n++
                }
                n % 2 == 1
            }
            else -> false
        }
    }

    private const val ZWJ = 0x200D
    private val FLAGS = 0x1F1E6..0x1F1FF
}
