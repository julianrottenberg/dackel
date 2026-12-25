package nod.client

import nod.client.logic.ChatLogic
import nod.client.logic.QuestionAnswer
import nod.client.model.AnswerChoice
import nod.client.model.Approval
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.UUID

private fun keys(obj: JSONObject): Set<String> {
    val result = LinkedHashSet<String>()
    val it = obj.keys()
    while (it.hasNext()) result += it.next()
    return result
}

@RunWith(RobolectricTestRunner::class)
class ChatLogicTest {
    private val approval = Approval(
        id = "approval-1",
        state = "pending",
        title = "Send an email to Ben",
        decline = "Cancel",
        app = "Mail",
        slug = "mail",
        fields = emptyList(),
        body = "",
        bodyCut = false,
    )

    private fun expectFailure(block: () -> Unit) {
        try {
            block()
            throw AssertionError("expected failure")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun approvalLabelsMatchTheWebClient() {
        assertEquals("Send", ChatLogic.approvalVerb(approval))
        assertEquals("Cancel", ChatLogic.approvalRefusal(approval))
        assertEquals("Send", ChatLogic.approvalAnswerText(approval, true))
        assertEquals("Cancel", ChatLogic.approvalAnswerText(approval, false))
    }

    @Test
    fun refusalFallsBackLikeTheWebClient() {
        assertEquals("No", ChatLogic.approvalRefusal(approval.copy(title = "Cancel the task", decline = null)))
        assertEquals("No", ChatLogic.approvalRefusal(approval.copy(title = "CANCEL", decline = null)))
        assertEquals("Cancel", ChatLogic.approvalRefusal(approval.copy(title = "Cancellation notice", decline = null)))
        assertEquals("Cancel", ChatLogic.approvalRefusal(approval.copy(title = "Delete file", decline = null)))
        assertEquals("Cancel", ChatLogic.approvalRefusal(approval.copy(decline = "  ")))
        assertEquals("Approve", ChatLogic.approvalVerb(approval.copy(title = "  ")))
    }

    @Test
    fun approvalPayloadCarriesApprovalAnswerAndMessageId() {
        val body = ChatLogic.approvalAnswerPayload(
            approval = approval,
            approved = false,
            messageId = "assistant-9",
            threadId = "thread-1",
            botId = null,
            seenMessageId = "assistant-9",
            clientMessageId = "client-9",
        )
        assertEquals("Cancel", body.getString("text"))
        assertEquals("assistant-9", body.getString("replyToMessageId"))
        assertEquals("approval-1", body.getJSONObject("approvalAnswer").getString("approvalId"))
        assertFalse(body.getJSONObject("approvalAnswer").getBoolean("approved"))
        assertEquals("thread-1", body.getString("threadId"))
        assertFalse(body.has("botId"))
        assertEquals(
            setOf("text", "replyToMessageId", "approvalAnswer", "clientMessageId", "threadId", "seenMessageId"),
            keys(body),
        )
        assertEquals(setOf("approvalId", "approved"), keys(body.getJSONObject("approvalAnswer")))
        assertTrue(ChatLogic.canAnswer(approval))
        assertFalse(ChatLogic.canAnswer(approval.copy(state = "done")))
        assertFalse(ChatLogic.canAnswer(approval.copy(id = "")))
    }

    @Test
    fun textPayloadTrimsAndRejectsEmptyMessages() {
        val body = ChatLogic.textPayload("  Hello Ada  ", "t", "b", "s", "c")
        assertEquals("Hello Ada", body.getString("text"))
        assertEquals("b", body.getString("botId"))
        expectFailure { ChatLogic.textPayload("   ", "t", null, null, "c") }
        expectFailure { ChatLogic.textPayload("Hi", "t", null, null, " ") }
        assertEquals(setOf("text", "clientMessageId", "threadId", "botId", "seenMessageId"),
            keys(ChatLogic.textPayload("x", "t", "b", "s", "c")))
    }

    @Test
    fun replyPayloadCarriesDisplayTextAndQuoteOnlyWhenShown() {
        val body = ChatLogic.textPayload(
            text = "Reply to Ada",
            threadId = "t",
            botId = null,
            seenMessageId = null,
            clientMessageId = "c",
            replyToMessageId = "m1",
            displayText = "Shown text",
            replyQuote = "  quoted line  ",
        )
        assertEquals("m1", body.getString("replyToMessageId"))
        assertEquals("Shown text", body.getString("displayText"))
        assertEquals("quoted line", body.getString("replyQuote"))
        assertEquals(
            setOf("text", "clientMessageId", "threadId", "replyToMessageId", "displayText", "replyQuote"),
            keys(body),
        )
        val plain = ChatLogic.textPayload(
            text = "Reply to Ada",
            threadId = "t",
            botId = null,
            seenMessageId = null,
            clientMessageId = "c",
            replyToMessageId = "m1",
            displayText = " ",
            replyQuote = "   ",
        )
        assertEquals(setOf("text", "clientMessageId", "threadId", "replyToMessageId"), keys(plain))
        val longQuote = ChatLogic.textPayload(
            text = "Reply",
            threadId = null,
            botId = null,
            seenMessageId = null,
            clientMessageId = "c",
            replyToMessageId = "m1",
            replyQuote = "x".repeat(5000),
        )
        assertEquals(4000, longQuote.getString("replyQuote").length)
        expectFailure {
            ChatLogic.textPayload("Hi", null, null, null, "c", replyQuote = "quote")
        }
    }

    @Test
    fun questionAnswerHasOnlyTheUpstreamShapes() {
        val picked = ChatLogic.questionAnswerJson(QuestionAnswer(choiceIds = listOf("a", "b")))
        assertEquals(setOf("choiceIds"), keys(picked))
        assertEquals(2, picked.getJSONArray("choiceIds").length())
        val pickedAndWritten = ChatLogic.questionAnswerJson(
            QuestionAnswer(choiceIds = listOf("a"), custom = true),
        )
        assertEquals(setOf("choiceIds", "custom"), keys(pickedAndWritten))
        assertTrue(pickedAndWritten.getBoolean("custom"))
        val written = ChatLogic.questionAnswerJson(QuestionAnswer(custom = true))
        assertEquals(setOf("custom"), keys(written))
        assertTrue(written.getBoolean("custom"))
        expectFailure { ChatLogic.questionAnswerJson(QuestionAnswer()) }
        expectFailure { ChatLogic.questionAnswerJson(QuestionAnswer(choiceIds = listOf(" "))) }
        expectFailure {
            ChatLogic.questionAnswerJson(QuestionAnswer(choiceIds = (1..7).map { it.toString() }))
        }
        val body = ChatLogic.textPayload(
            text = "Tea",
            threadId = "t",
            botId = null,
            seenMessageId = null,
            clientMessageId = "c",
            replyToMessageId = "m1",
            questionAnswer = QuestionAnswer(choiceIds = listOf("a")),
        )
        assertEquals(setOf("choiceIds"), keys(body.getJSONObject("questionAnswer")))
        expectFailure {
            ChatLogic.textPayload("Tea", "t", null, null, "c", questionAnswer = QuestionAnswer(custom = true))
        }
    }

    @Test
    fun questionAnswerValueCoversChoicesWrittenTextAndBoth() {
        val tea = AnswerChoice(id = "id-1", label = "Tea", description = "with Ada")
        val coffee = AnswerChoice(id = "id-2", label = "Coffee", description = "")
        val customOnly = ChatLogic.questionAnswerValue(emptyList(), "  Ben's note  ")
        assertEquals("Ben's note", customOnly?.first)
        assertEquals(QuestionAnswer(custom = true), customOnly?.second)
        val chosenOnly = ChatLogic.questionAnswerValue(listOf(tea), "")
        assertEquals("Tea: with Ada", chosenOnly?.first)
        assertEquals(QuestionAnswer(choiceIds = listOf("id-1")), chosenOnly?.second)
        val both = ChatLogic.questionAnswerValue(listOf(tea, coffee), "and cake")
        assertEquals("Tea: with Ada\nCoffee\nand cake", both?.first)
        assertEquals(QuestionAnswer(choiceIds = listOf("id-1", "id-2"), custom = true), both?.second)
        assertNull(ChatLogic.questionAnswerValue(emptyList(), "   "))
        val sameDetail = ChatLogic.questionAnswerValue(
            listOf(AnswerChoice(id = "id-3", label = "Tea", description = " tea ")),
            "",
        )
        assertEquals("Tea", sameDetail?.first)
    }

    @Test
    fun customAnswerSendsItsTextAndQuestionAnswerShape() {
        val (text, answer) = ChatLogic.questionAnswerValue(emptyList(), "Ben said tea")!!
        val body = ChatLogic.textPayload(
            text = text,
            threadId = "t",
            botId = "b",
            seenMessageId = null,
            clientMessageId = "c",
            replyToMessageId = "assistant-1",
            questionAnswer = answer,
        )
        assertEquals("Ben said tea", body.getString("text"))
        assertEquals("assistant-1", body.getString("replyToMessageId"))
        assertEquals(setOf("custom"), keys(body.getJSONObject("questionAnswer")))
        assertTrue(body.getJSONObject("questionAnswer").getBoolean("custom"))
        assertEquals(
            setOf("text", "clientMessageId", "threadId", "botId", "replyToMessageId", "questionAnswer"),
            keys(body),
        )
    }

    @Test
    fun cardChoiceRequiresAReplyTarget() {
        val body = ChatLogic.textPayload(
            text = "Tea",
            threadId = "t",
            botId = null,
            seenMessageId = null,
            clientMessageId = "c",
            replyToMessageId = "m1",
            cardChoice = true,
        )
        assertTrue(body.getBoolean("cardChoice"))
        assertEquals(setOf("text", "clientMessageId", "threadId", "replyToMessageId", "cardChoice"), keys(body))
        expectFailure {
            ChatLogic.textPayload("Tea", "t", null, null, "c", cardChoice = true)
        }
        expectFailure {
            ChatLogic.textPayload(
                "Tea",
                "t",
                null,
                null,
                "c",
                replyToMessageId = "m1",
                questionAnswer = QuestionAnswer(custom = true),
                cardChoice = true,
            )
        }
    }

    @Test
    fun stopPayloadHasOnlyTheRequestedScope() {
        assertEquals(emptySet<String>(), keys(ChatLogic.stopPayload()))
        val bot = ChatLogic.stopPayload(botId = "b")
        assertEquals(setOf("botId"), keys(bot))
        assertEquals("b", bot.getString("botId"))
        val all = ChatLogic.stopPayload(all = true)
        assertEquals(setOf("all"), keys(all))
        assertTrue(all.getBoolean("all"))
    }

    @Test
    fun attachmentPayloadAllowsEmptyTextAndSendsOrderedIds() {
        val first = "11111111-1111-4111-8111-111111111111"
        val second = "22222222-2222-4222-8222-222222222222"
        val body = ChatLogic.textPayload(
            text = "   ",
            threadId = "t",
            botId = null,
            seenMessageId = null,
            clientMessageId = "c",
            attachmentIds = listOf(first, second),
        )
        assertEquals("", body.getString("text"))
        assertEquals(2, body.getJSONArray("attachmentIds").length())
        assertEquals(first, body.getJSONArray("attachmentIds").getString(0))
        assertEquals(second, body.getJSONArray("attachmentIds").getString(1))
        assertEquals("c", body.getString("clientMessageId"))
        expectFailure {
            ChatLogic.textPayload("   ", "t", null, null, "c")
        }
        expectFailure {
            ChatLogic.textPayload("Hi", "t", null, null, "c", attachmentIds = listOf(" "))
        }
        assertFalse(
            ChatLogic.textPayload("Hi", "t", null, null, "c").has("attachmentIds"),
        )
    }

    @Test
    fun retryReusesClientMessageIdOnlyForTheSameDraft() {
        val firstKey = ChatLogic.sendAttemptKey("", "reply-1", null, listOf("a-1", "b-2"))
        val secondKey = ChatLogic.sendAttemptKey("", "reply-1", null, listOf("a-1", "b-2"))
        val firstId = ChatLogic.clientMessageIdFor(firstKey, null, null)
        assertEquals(firstId, ChatLogic.clientMessageIdFor(secondKey, firstKey, firstId))
        val changedText = ChatLogic.sendAttemptKey("Now with text", "reply-1", null, listOf("a-1"))
        assertFalse(firstId == ChatLogic.clientMessageIdFor(changedText, firstKey, firstId))
        val changedAttachment = ChatLogic.sendAttemptKey("", "reply-1", null, listOf("a-1", "c-3"))
        assertFalse(firstId == ChatLogic.clientMessageIdFor(changedAttachment, firstKey, firstId))
        assertEquals(
            firstId,
            ChatLogic.clientMessageIdFor(
                ChatLogic.sendAttemptKey("  hi  ", null, null, emptyList()),
                ChatLogic.sendAttemptKey("hi", null, null, emptyList()),
                firstId,
            ),
        )
    }

    @Test
    fun newClientMessageIdIsAUuid() {
        val first = ChatLogic.newClientMessageId()
        val second = ChatLogic.newClientMessageId()
        assertEquals(first, UUID.fromString(first).toString())
        assertFalse(first == second)
    }
}
