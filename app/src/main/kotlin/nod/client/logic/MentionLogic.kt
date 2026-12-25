package nod.client.logic

import nod.client.model.Bot

/** An "@" the owner is writing behind: where it stands, where the cursor is, and the words between them. */
data class OpenMention(val start: Int, val end: Int, val words: String)

/** Names a helper in Nod's own chat. Nod finds "@Ada" in the text by itself, so the app only helps to write it. */
object MentionLogic {
    private val open = Regex("(?:^|[\\s(])@([^@\\n]{0,40})$")
    private const val OFFERED = 5

    fun openAt(text: String, cursor: Int): OpenMention? {
        if (cursor !in 0..text.length) return null
        val words = open.find(text.substring(0, cursor))?.groupValues?.get(1) ?: return null
        if (words.startsWith(" ")) return null
        return OpenMention(cursor - words.length - 1, cursor, words)
    }

    /** Helpers whose name or job has the words in it, names first. None once a whole name stands there and more follows. */
    fun offered(bots: List<Bot>, mention: OpenMention?): List<Bot> {
        val words = mention?.words ?: return emptyList()
        val done = bots.any { bot ->
            bot.name.isNotBlank() && words.length > bot.name.length && words.startsWith(bot.name, ignoreCase = true) &&
                !words[bot.name.length].isLetterOrDigit()
        }
        if (done) return emptyList()
        val sought = words.trim()
        return bots.filter { it.name.isNotBlank() }
            .filter { it.name.contains(sought, ignoreCase = true) || it.job.contains(sought, ignoreCase = true) }
            .sortedByDescending { it.name.startsWith(sought, ignoreCase = true) }
            .take(OFFERED)
    }

    /** The text with the name in it, and where the cursor goes. */
    fun put(text: String, mention: OpenMention, name: String): Pair<String, Int> {
        val before = text.substring(0, mention.start) + "@" + name + " "
        return before + text.substring(mention.end).removePrefix(" ") to before.length
    }
}
