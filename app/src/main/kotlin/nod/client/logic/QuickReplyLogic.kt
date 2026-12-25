package nod.client.logic

import nod.client.model.Approval
import nod.client.model.ChatMessage
import java.security.MessageDigest
import java.util.Locale

/** The buttons a notification can carry. Each opens the quick reply screen; none acts by itself. */
enum class QuickAction(val path: String) {
    REPLY("reply"),
    APPROVE("approve"),
    DECLINE("decline"),
    ;

    companion object {
        fun of(path: String?): QuickAction? = entries.firstOrNull { it.path == path }
    }
}

/** What a notification button hands to the quick reply screen: the chat, the button and the message or approval. */
data class QuickRequest(val chatKey: String, val action: QuickAction, val itemId: String) {
    val botId: String? get() = chatKey.takeUnless { it == NotificationLogic.MAIN_CHAT }
}

/** Decisions for quick reply (ACT-6). Only the app's own immutable PendingIntents reach its screen (APP-2). */
object QuickReplyLogic {
    const val EXTRA_CHAT_ID = "chat_id"
    const val EXTRA_ITEM_ID = "item_id"
    private const val PREFIX = "nod-internal://notification/"

    /**
     * One address per chat, message and button. Android tells PendingIntents apart by it and not by
     * their extras, and two messages can get the same notification id. Without the message in the
     * address, the second would turn the first one's Reply towards its own chat.
     */
    fun dataUri(notificationId: Int, chatKey: String, itemId: String, action: QuickAction): String =
        address(notificationId, chatKey, itemId, action.path)

    /** The address of a tap on the notification itself. */
    fun tapUri(notificationId: Int, chatKey: String, itemId: String): String = address(notificationId, chatKey, itemId, "tap")

    private fun address(notificationId: Int, chatKey: String, itemId: String, path: String): String =
        "$PREFIX$notificationId/${digest(chatKey, itemId)}/$path"

    /** Names the message without saying which one, as an address may turn up in system logs. */
    private fun digest(chatKey: String, itemId: String): String =
        MessageDigest.getInstance("SHA-256").digest("$chatKey\u0000$itemId".toByteArray())
            .take(DIGEST_BYTES).joinToString("") { "%02x".format(Locale.ROOT, it) }

    fun request(data: String?, chatKey: String?, itemId: String?): QuickRequest? {
        val parts = data?.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.split('/') ?: return null
        if (parts.size != 3) return null
        val action = QuickAction.of(parts[2]) ?: return null
        val chat = NotificationRouting.chatKey(chatKey) ?: return null
        val item = itemId?.takeIf { it.isNotBlank() } ?: return null
        // The chat and the message must be the ones the button was made for.
        if (parts[1] != digest(chat, item)) return null
        return QuickRequest(chat, action, item)
    }

    /** Anything in the chat that still waits for the owner is answered in the full chat, where it can be read whole. */
    fun needsFullChat(messages: List<ChatMessage>): Boolean =
        messages.any { it.isAssistant && (it.approval?.isPending == true || it.isQuestion) }

    /** The newest answer, shown above the field so the owner knows what they reply to. */
    fun lastAnswer(messages: List<ChatMessage>): ChatMessage? =
        messages.lastOrNull { it.isAssistant && it.shownText.isNotBlank() }

    /** A slash command such as /clear changes the whole conversation. Whatever starts like one goes through the full chat. */
    fun isCommand(text: String): Boolean = ChatLogic.nodTrim(text).startsWith("/")

    /** A short run of digits may be a card or sign-in code. Quick reply never sends one (ACT-9). */
    fun looksLikeCode(text: String): Boolean {
        val compact = text.trim().replace(SEPARATORS, "")
        return compact.length in 3..8 && compact.all { it in '0'..'9' }
    }

    /**
     * Text that may carry a card: a bare code, a labelled security code, or a card number. It is never
     * written down on the phone, neither as a draft nor as a message on its way (ACT-9).
     */
    fun carriesCardData(text: String): Boolean =
        looksLikeCode(text) || SECURITY_CODE.containsMatchIn(text) || CARD_NUMBER.findAll(text).any { isCardNumber(it.value) }

    /** The check digit every payment card has. A phone number or a booking number rarely passes it. */
    private fun isCardNumber(text: String): Boolean {
        val digits = text.filter { it in '0'..'9' }.map { it - '0' }
        if (digits.size !in 13..19 || digits.all { it == 0 }) return false
        return digits.reversed().mapIndexed { index, digit ->
            val doubled = if (index % 2 == 1) digit * 2 else digit
            if (doubled > 9) doubled - 9 else doubled
        }.sum() % 10 == 0
    }

    /** Whether Send may send from here. Otherwise it opens the full chat. */
    fun sendsHere(text: String): Boolean = text.isNotBlank() && !isCommand(text) && !carriesCardData(text)

    fun approvalIn(messages: List<ChatMessage>, approvalId: String): Pair<ChatMessage, Approval>? =
        messages.firstNotNullOfOrNull { message ->
            message.approval?.takeIf { it.id == approvalId }?.let { message to it }
        }

    /** The messages of one chat. Nod's own chat is every message without a helper. */
    fun chatMessages(all: List<ChatMessage>, chatKey: String): List<ChatMessage> =
        all.filter { NotificationRouting.chatKeyOf(it.botId) == chatKey }

    private const val DIGEST_BYTES = 16
    private val SEPARATORS = Regex("[\\s-]")

    // Nod's own rule for a labelled code (src/shared/verification-code.ts), with the German names beside it.
    private val SECURITY_CODE = Regex(
        "\\b(?:security\\s+code|cvv|cvc|sicherheitscode|pr(?:ü|ue)fnummer|kartenpr(?:ü|ue)fnummer)(?:\\s+(?:is|ist|lautet))?(?:\\s*[:=]\\s*|\\s+)\\d{3,4}(?!\\d)",
        RegexOption.IGNORE_CASE,
    )
    private val CARD_NUMBER = Regex("(?<!\\d)\\d(?:[ -]?\\d){12,18}(?!\\d)")
}
