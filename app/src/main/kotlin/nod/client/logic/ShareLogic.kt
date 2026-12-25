package nod.client.logic

import java.util.ArrayDeque
import nod.client.data.VoiceFile

/** One file on its way to Nod, encrypted in the app's cache under a random name. */
data class StagedFile(
    val sealed: VoiceFile,
    val name: String,
    val mimeType: String,
    val size: Long,
    /** The place, the time and the camera are out of it already, or the owner wants them in. */
    val cleaned: Boolean = false,
)

/** What another app shared, ready for the share page. It sends nothing by itself (APP-3). */
data class SharedItems(
    val id: String,
    /** The sharing app's name, when Android names it. */
    val from: String?,
    val text: String,
    val files: List<StagedFile>,
    /** Items that were too large, too many, of a kind Nod does not take, or unreadable. */
    val leftOut: Int = 0,
    val textCut: Boolean = false,
    /** The text looked like a code and was dropped (ACT-9). */
    val codeDropped: Boolean = false,
    /** The sharing app's package. Any app can call itself "Mail"; its package says which one it is. */
    val fromPackage: String? = null,
)

/** The rules of the share sheet (APP-3). */
object ShareLogic {
    const val MAX_TEXT = 10_000
    const val MAX_ITEMS = 20
    const val MAX_ITEM_BYTES = AttachmentLogic.MAX_UPLOAD_BYTES
    const val MAX_TOTAL_BYTES = 200L * 1000L * 1000L
    const val PER_MINUTE = 5
    const val MAX_SENDER = 50

    /** How long another app may take to hand over one file. */
    const val ITEM_MS = 30_000L

    private val ACCEPTED = setOf("text", "image", "audio", "video", "application")

    /** text, image, audio, video and application types. A mixed share may say * / * for the whole. */
    fun acceptsType(mimeType: String?, whole: Boolean = false): Boolean {
        val type = mimeType?.trim()?.lowercase().orEmpty()
        if (whole && type == "*/*") return true
        val top = type.substringBefore('/', "")
        return top in ACCEPTED && type.substringAfter('/', "").isNotEmpty()
    }

    /**
     * Only another app's content: no file:// address and nothing from this app's own providers,
     * so a share can never make the app send its own files.
     */
    fun acceptsAddress(scheme: String?, authority: String?, ownAuthorities: Set<String>, ownPackage: String): Boolean {
        if (scheme != "content" || authority.isNullOrBlank()) return false
        val names = authority.split(';').map { it.trim().lowercase() }
        val own = ownAuthorities.map { it.lowercase() }.toSet()
        return names.none { it in own || it == ownPackage.lowercase() || it.startsWith(ownPackage.lowercase() + ".") }
    }

    /** An app's own name for itself, on one line and cut short. Null when nothing is left of it. */
    fun senderName(label: String?): String? {
        val line = label.orEmpty().replace(Regex("\\s+"), " ").trim()
        val cut = if (line.length <= MAX_SENDER) line else line.take(MAX_SENDER).dropLastWhile { it.isHighSurrogate() } + "…"
        return cut.takeIf { it.isNotEmpty() }
    }

    /** The subject, then the text, without saying the same thing twice. */
    fun joinText(subject: String?, text: String?): String {
        val head = subject?.trim().orEmpty()
        val body = text?.trim().orEmpty()
        return when {
            head.isEmpty() -> body
            body.isEmpty() -> head
            body.contains(head) -> body
            else -> "$head\n$body"
        }
    }

    /** The shared text as a quote, so Nod reads it as something shared and never as the owner's command. */
    fun quote(text: String, header: String): String {
        val body = text.trim()
        if (body.isEmpty()) return ""
        return header + "\n" + body.lines().joinToString("\n") { "> $it".trimEnd() }
    }

    /** Adds the quote below what the owner already typed in that chat. */
    fun intoField(typed: String, quote: String): String = when {
        quote.isEmpty() -> typed
        typed.isBlank() -> quote
        else -> typed.trimEnd() + "\n\n" + quote
    }
}

/** At most [perMinute] shares a minute from each app, and as many again from apps without a name (APP-3). */
class ShareRate(private val perMinute: Int = ShareLogic.PER_MINUTE) {
    private val times = HashMap<String, ArrayDeque<Long>>()

    @Synchronized
    fun allow(sender: String?, now: Long): Boolean {
        val key = sender?.takeIf { it.isNotBlank() } ?: UNNAMED
        val recent = times.getOrPut(key) { ArrayDeque() }
        while (recent.isNotEmpty() && now - recent.peekFirst() >= MINUTE_MS) recent.removeFirst()
        if (recent.size >= perMinute) return false
        recent.addLast(now)
        return true
    }

    private companion object {
        const val UNNAMED = "\u0000unnamed"
        const val MINUTE_MS = 60_000L
    }
}

/** The one share in progress. Process memory only: after a restart its files are deleted (APP-3). */
object PendingShare {
    private var held: SharedItems? = null
    private var fresh = false

    /** False while another share is still open: one at a time. */
    @Synchronized
    fun offer(items: SharedItems): Boolean {
        if (held != null) return false
        held = items
        fresh = true
        return true
    }

    @Synchronized
    fun busy(): Boolean = held != null

    @Synchronized
    fun current(): SharedItems? = held

    /** Opens the share page again, for a second share that has to wait. */
    @Synchronized
    fun remind() {
        if (held != null) fresh = true
    }

    /** The share that just arrived, once. */
    @Synchronized
    fun takeFresh(): SharedItems? = if (fresh) held.also { fresh = false } else null

    /** Ends the share. Its files are the caller's to delete. */
    @Synchronized
    fun done(id: String): SharedItems? {
        val current = held ?: return null
        if (current.id != id) return null
        held = null
        fresh = false
        return current
    }
}
