package nod.client.logic

/** Characters nobody sees: taken out of copied text (APP-5), made visible where the owner decides (CON-2). */
object ClipboardText {
    /** Removes invisible and bidi control characters, leaving visible text unchanged. */
    fun stripInvisible(text: String): String {
        if (text.isEmpty()) return text
        val result = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            if (!isInvisible(codePoint)) result.appendCodePoint(codePoint)
            index += Character.charCount(codePoint)
        }
        return result.toString()
    }

    /**
     * Shows every invisible character as a marker such as [U+202E]. With [keepEmoji], the ones
     * that only join or colour an emoji stay, because there they have a visible effect.
     */
    fun mark(text: String, keepEmoji: Boolean = false): String {
        if (text.isEmpty()) return text
        val result = StringBuilder(text.length)
        var index = 0
        var before = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            val end = index + Character.charCount(codePoint)
            val partOfEmoji = keepEmoji && when (codePoint) {
                EMOJI_STYLE -> isPicture(before)
                JOINER -> (isPicture(before) || before == EMOJI_STYLE) && end < text.length && isPicture(text.codePointAt(end))
                else -> false
            }
            if (isInvisible(codePoint) && !partOfEmoji) {
                result.append("[U+").append("%04X".format(codePoint)).append(']')
            } else {
                result.appendCodePoint(codePoint)
            }
            before = codePoint
            index = end
        }
        return result.toString()
    }

    /** Takes the markers of [mark] out again, for what is copied from a marked text on the screen. */
    fun unmark(text: String): String = MARKER.replace(text) { if (isInvisible(it.groupValues[1].toInt(16))) "" else it.value }

    private val MARKER = Regex("\\[U\\+([0-9A-F]{4,5})]")

    /** Emoji are symbols to Unicode. The exact question, isEmoji, needs Android 16. */
    private fun isPicture(codePoint: Int): Boolean = when (Character.getType(codePoint).toByte()) {
        Character.OTHER_SYMBOL, Character.MODIFIER_SYMBOL, Character.MATH_SYMBOL -> true
        else -> false
    }

    private const val EMOJI_STYLE = 0xFE0F
    private const val JOINER = 0x200D

    private fun isInvisible(codePoint: Int): Boolean =
        codePoint == 0x00AD ||
            codePoint == 0x034F ||
            codePoint == 0x061C ||
            codePoint == 0x180E ||
            codePoint == 0xFEFF ||
            codePoint in 0x200B..0x200F ||
            codePoint in 0x202A..0x202E ||
            codePoint in 0x2060..0x2065 ||
            codePoint in 0x2066..0x206F ||
            codePoint in 0xFE00..0xFE0F ||
            codePoint in 0xE0000..0xE007F ||
            codePoint in 0xE0100..0xE01EF
}
