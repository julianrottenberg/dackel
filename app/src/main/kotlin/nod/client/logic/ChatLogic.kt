package nod.client.logic

import nod.client.model.AnswerChoice
import nod.client.model.Approval
import nod.client.model.Artifact
import nod.client.model.TrustCheck
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

data class ApprovalAnswer(
    val approvalId: String,
    val approved: Boolean,
    val replyToMessageId: String,
)

data class QuestionAnswer(
    val choiceIds: List<String> = emptyList(),
    val custom: Boolean = false,
)

data class UploadedAttachment(
    val artifact: Artifact,
    val uploadedAtMs: Long,
)

data class SendAttemptKey(
    val text: String,
    val replyToMessageId: String?,
    val replyQuote: String?,
    val attachmentIds: List<String>,
)

enum class ApprovalReason { UNREQUESTED, RULE, BACKGROUND, SCHEDULE, CHECK_FAILED, ANSWER_REJECTED }

object ChatLogic {
    private val cancelTitle = Regex("^cancel\\b", RegexOption.IGNORE_CASE)
    private const val LONGEST_LABEL = 40
    private val variation = "\uFE0F"

    fun newClientMessageId(): String = UUID.randomUUID().toString()

    /** Why Nod asks before an action, as the web names the six reasons. */
    fun approvalReason(reason: String?): ApprovalReason? = when (reason?.trim()?.lowercase()) {
        "unrequested" -> ApprovalReason.UNREQUESTED
        "rule" -> ApprovalReason.RULE
        "background" -> ApprovalReason.BACKGROUND
        "schedule" -> ApprovalReason.SCHEDULE
        "check_failed" -> ApprovalReason.CHECK_FAILED
        "answer_rejected" -> ApprovalReason.ANSWER_REJECTED
        else -> null
    }

    /** The detail of a failed or refused action check, as the web shows it beside the reason. */
    fun trustCheckDetail(check: TrustCheck?): String? {
        if (check == null) return null
        if (check.rejection.isNotBlank()) return check.rejection
        return listOfNotNull(
            check.errorClass.takeIf { it.isNotBlank() },
            check.status?.let { "HTTP $it" },
            check.code.takeIf { it.isNotBlank() },
        ).joinToString(", ").takeIf { it.isNotBlank() }
    }

    /** The web's toggle: tapping your own reaction again takes it away. */
    fun nextReaction(current: String?, selected: String): String? {
        val picked = selected.trim()
        if (picked.isEmpty()) return null
        val before = current?.trim()?.takeIf { it.isNotEmpty() }
        if (before == null) return picked
        return if (before.replace(variation, "") == picked.replace(variation, "")) null else picked
    }

    fun sendAttemptKey(
        text: String,
        replyToMessageId: String?,
        replyQuote: String?,
        attachmentIds: List<String>,
    ): SendAttemptKey = SendAttemptKey(
        text = text.trim(),
        replyToMessageId = replyToMessageId?.takeIf { it.isNotBlank() },
        replyQuote = replyQuote?.trim()?.takeIf { it.isNotEmpty() }?.take(4000),
        attachmentIds = attachmentIds.map { it.trim() }.filter { it.isNotEmpty() },
    )

    fun clientMessageIdFor(
        key: SendAttemptKey,
        previousKey: SendAttemptKey?,
        previousId: String?,
    ): String =
        if (key == previousKey && !previousId.isNullOrBlank()) previousId else newClientMessageId()

    /** Cuts what Nod cuts. JavaScript's trim takes U+FEFF too. */
    fun nodTrim(text: String): String = text.trim { (it.isWhitespace() && it !in '\u001C'..'\u001F') || it == '\uFEFF' }

    /** Nod's own test for the command that starts the chat afresh (ACT-8). */
    fun isClear(text: String): Boolean = nodTrim(text).lowercase(Locale.ROOT) == "/clear"

    /** What the button says. "Cancel" alone would read like the way out, so there the whole title stands. */
    fun approvalLabel(approval: Approval, fallback: String): String {
        val title = approval.title.trim()
        if (!cancelTitle.containsMatchIn(title)) return approvalVerb(approval, fallback)
        return if (title.length <= LONGEST_LABEL) title else title.take(LONGEST_LABEL).substringBeforeLast(' ').trimEnd() + "…"
    }

    fun approvalVerb(approval: Approval, fallback: String = "Approve"): String =
        approval.title.trim().split(Regex("\\s+")).firstOrNull()?.takeIf { it.isNotBlank() } ?: fallback

    fun approvalRefusal(approval: Approval, fallbackNo: String = "No", fallbackCancel: String = "Cancel"): String {
        approval.decline?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return if (cancelTitle.containsMatchIn(approval.title)) fallbackNo else fallbackCancel
    }

    fun approvalAnswerText(approval: Approval, approved: Boolean): String =
        if (approved) approvalVerb(approval) else approvalRefusal(approval)

    fun choiceAnswerText(choice: AnswerChoice): String {
        val label = choice.label.trim()
        val detail = choice.description.trim()
        return if (detail.isNotEmpty() && !detail.equals(label, ignoreCase = true)) {
            "$label: $detail"
        } else {
            label
        }
    }

    fun questionAnswerValue(chosen: List<AnswerChoice>, written: String): Pair<String, QuestionAnswer>? {
        val typed = written.trim()
        if (chosen.isEmpty() && typed.isEmpty()) return null
        val choiceIds = chosen.map { it.id }
        val answer = when {
            chosen.isEmpty() -> QuestionAnswer(custom = true)
            typed.isNotEmpty() -> QuestionAnswer(choiceIds = choiceIds, custom = true)
            else -> QuestionAnswer(choiceIds = choiceIds)
        }
        val lines = ArrayList<String>()
        if (chosen.isNotEmpty()) lines += chosen.joinToString("\n") { choiceAnswerText(it) }
        if (typed.isNotEmpty()) lines += typed
        return lines.joinToString("\n") to answer
    }

    fun questionAnswerJson(answer: QuestionAnswer): JSONObject {
        require(answer.choiceIds.isNotEmpty() || answer.custom) { "Question answer is empty" }
        require(answer.choiceIds.size <= 6) { "Too many chosen answers" }
        require(answer.choiceIds.all { it.isNotBlank() }) { "Choice id missing" }
        return JSONObject().apply {
            if (answer.choiceIds.isNotEmpty()) put("choiceIds", JSONArray(answer.choiceIds))
            if (answer.custom) put("custom", true)
        }
    }

    fun textPayload(
        text: String,
        threadId: String?,
        botId: String?,
        seenMessageId: String?,
        clientMessageId: String,
        replyToMessageId: String? = null,
        displayText: String? = null,
        replyQuote: String? = null,
        questionAnswer: QuestionAnswer? = null,
        cardChoice: Boolean = false,
        attachmentIds: List<String> = emptyList(),
    ): JSONObject {
        val trimmed = text.trim()
        val ids = attachmentIds.map { it.trim() }
        require(trimmed.isNotEmpty() || ids.isNotEmpty()) { "Message is empty" }
        require(ids.all { it.isNotEmpty() }) { "Attachment id missing" }
        require(clientMessageId.isNotBlank()) { "Client message id missing" }
        val replyId = replyToMessageId?.takeIf { it.isNotBlank() }
        val quote = replyQuote?.trim()?.takeIf { it.isNotEmpty() }?.take(4000)
        if (quote != null) require(replyId != null) { "Reply quote needs a reply target" }
        if (questionAnswer != null) require(replyId != null) { "Question answer needs a reply target" }
        if (cardChoice) require(replyId != null) { "Card choice needs a reply target" }
        require(!(cardChoice && questionAnswer != null)) { "Card choice cannot be a question answer" }
        val answerJson = questionAnswer?.let(::questionAnswerJson)
        val shownText = displayText?.takeIf { it.isNotBlank() }
        return JSONObject().apply {
            put("text", trimmed)
            put("clientMessageId", clientMessageId)
            if (!threadId.isNullOrBlank()) put("threadId", threadId)
            if (!botId.isNullOrBlank()) put("botId", botId)
            if (!seenMessageId.isNullOrBlank()) put("seenMessageId", seenMessageId)
            if (replyId != null) put("replyToMessageId", replyId)
            if (shownText != null) put("displayText", shownText)
            if (quote != null) put("replyQuote", quote)
            if (answerJson != null) put("questionAnswer", answerJson)
            if (cardChoice) put("cardChoice", true)
            if (ids.isNotEmpty()) put("attachmentIds", JSONArray(ids))
        }
    }

    /**
     * Names the /clear the owner's words came after, "" for none. Nod then refuses words that were meant
     * for what a clear has removed since (ACT-10). Null leaves it out; a helper's chat has no clear.
     */
    fun markClear(payload: JSONObject, clearedAt: String?): JSONObject = payload.apply {
        if (clearedAt != null && !has("botId")) put("chatClearedAt", clearedAt.ifEmpty { JSONObject.NULL })
    }

    /** The message part of a voice message. Nod fills in the text once it has written it down. */
    fun recordingPayload(
        threadId: String,
        botId: String?,
        seenMessageId: String?,
        clientMessageId: String,
        replyToMessageId: String?,
        replyQuote: String?,
    ): JSONObject {
        require(threadId.isNotBlank()) { "Thread id missing" }
        require(clientMessageId.isNotBlank()) { "Client message id missing" }
        val replyId = replyToMessageId?.takeIf { it.isNotBlank() }
        return JSONObject().apply {
            put("text", "")
            put("clientMessageId", clientMessageId)
            put("threadId", threadId)
            if (!botId.isNullOrBlank()) put("botId", botId)
            if (!seenMessageId.isNullOrBlank()) put("seenMessageId", seenMessageId)
            if (replyId != null) {
                put("replyToMessageId", replyId)
                replyQuote?.trim()?.takeIf { it.isNotEmpty() }?.let { put("replyQuote", it.take(4000)) }
            }
        }
    }

    fun approvalAnswerPayload(
        answer: ApprovalAnswer,
        threadId: String?,
        botId: String?,
        seenMessageId: String?,
        clientMessageId: String,
    ): JSONObject {
        require(answer.approvalId.isNotBlank()) { "Approval id missing" }
        require(answer.replyToMessageId.isNotBlank()) { "Approval message id missing" }
        require(clientMessageId.isNotBlank()) { "Client message id missing" }
        val text = if (answer.approved) "Approve" else "Decline"
        return JSONObject().apply {
            put("text", text)
            put("replyToMessageId", answer.replyToMessageId)
            put("approvalAnswer", JSONObject().put("approvalId", answer.approvalId).put("approved", answer.approved))
            put("clientMessageId", clientMessageId)
            if (!threadId.isNullOrBlank()) put("threadId", threadId)
            if (!botId.isNullOrBlank()) put("botId", botId)
            if (!seenMessageId.isNullOrBlank()) put("seenMessageId", seenMessageId)
        }
    }

    fun approvalAnswerPayload(
        approval: Approval,
        approved: Boolean,
        messageId: String,
        threadId: String?,
        botId: String?,
        seenMessageId: String?,
        clientMessageId: String,
    ): JSONObject {
        val text = approvalAnswerText(approval, approved)
        val answer = ApprovalAnswer(approvalId = approval.id, approved = approved, replyToMessageId = messageId)
        return approvalAnswerPayload(answer, threadId, botId, seenMessageId, clientMessageId).put("text", text)
    }

    fun stopPayload(botId: String? = null, all: Boolean = false): JSONObject =
        JSONObject().apply {
            if (!botId.isNullOrBlank()) put("botId", botId)
            if (all) put("all", true)
        }

    fun canAnswer(approval: Approval): Boolean = approval.isPending && approval.id.isNotBlank()
}
