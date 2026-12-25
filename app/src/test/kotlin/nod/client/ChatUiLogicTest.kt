package nod.client

import nod.client.logic.ApprovalStatus
import nod.client.logic.ChatUiLogic
import nod.client.logic.shouldShowJumpToLatest
import nod.client.model.Approval
import nod.client.model.ChatMessage
import nod.client.model.MessageReaction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatUiLogicTest {
    private fun approval(state: String = "pending", title: String = "Send a mail to Ben") = Approval(
        id = "approval-1",
        state = state,
        title = title,
        decline = null,
        app = "Mail",
        slug = "mail",
        fields = emptyList(),
        body = "",
        bodyCut = false,
    )

    private fun message(text: String, role: String = "assistant") = ChatMessage(
        id = "m1",
        role = role,
        text = text,
        createdAt = "2026-12-18T10:00:00Z",
        turnId = null,
        botId = null,
        approval = null,
        answerChoicesPending = false,
        interactionOpen = false,
    )

    @Test
    fun approvalStatusCoversEveryStateOfTheServer() {
        assertEquals(ApprovalStatus.PENDING, ChatUiLogic.approvalStatus(approval("pending")))
        assertEquals(ApprovalStatus.APPROVED, ChatUiLogic.approvalStatus(approval("done")))
        assertEquals(ApprovalStatus.DECLINED, ChatUiLogic.approvalStatus(approval("declined")))
        assertEquals(ApprovalStatus.WORKING, ChatUiLogic.approvalStatus(approval("working")))
        assertEquals(ApprovalStatus.EXPIRED, ChatUiLogic.approvalStatus(approval("expired")))
        assertEquals(ApprovalStatus.UNCERTAIN, ChatUiLogic.approvalStatus(approval("uncertain")))
        assertEquals(ApprovalStatus.UNCERTAIN, ChatUiLogic.approvalStatus(approval("something new")))
    }

    @Test
    fun approvalButtonsDisableAfterAnAnswerOrWhileBusy() {
        assertTrue(ChatUiLogic.approvalButtonsEnabled(approval("pending"), busy = false))
        assertFalse(ChatUiLogic.approvalButtonsEnabled(approval("pending"), busy = true))
        assertFalse(ChatUiLogic.approvalButtonsEnabled(approval("done"), busy = false))
        assertFalse(ChatUiLogic.approvalButtonsEnabled(approval("declined"), busy = false))
        assertFalse(ChatUiLogic.approvalButtonsEnabled(approval("pending").copy(id = ""), busy = false))
    }

    @Test
    fun approvalBodyMarksACutBody() {
        val full = approval().copy(body = "Hello Ben")
        assertEquals("Hello Ben", ChatUiLogic.approvalBody(full))
        assertEquals("Hello Ben…", ChatUiLogic.approvalBody(full.copy(bodyCut = true)))
        assertEquals("Hello Ben…", ChatUiLogic.approvalBody(full.copy(body = "Hello Ben…", bodyCut = true)))
        assertEquals("", ChatUiLogic.approvalBody(full.copy(body = "   ")))
    }

    @Test
    fun replyQuoteStripsMarkdownAndStaysShort() {
        val quoted = ChatUiLogic.replyQuote(message("# Title\n\nA **bold** note for [Ben](https://example.org)."))
        assertEquals("Title A bold note for Ben.", quoted)
        val long = ChatUiLogic.replyQuote(message("word ".repeat(100)))
        assertTrue(long.length <= 201)
        assertTrue(long.endsWith("…"))
        val fromTitle = ChatUiLogic.replyQuote(message("").copy(approval = approval(title = "Send a mail to Ada")))
        assertEquals("Send a mail to Ada", fromTitle)
    }

    @Test
    fun reactionCountsGroupByEmojiAndKeepTheUsersOwnReaction() {
        val counts = ChatUiLogic.reactionCounts(
            listOf(
                MessageReaction("👍", "assistant"),
                MessageReaction("🎉", "user"),
                MessageReaction("👍", "user"),
            ),
        )
        assertEquals(listOf("👍", "🎉"), counts.map { it.emoji })
        assertEquals(listOf(2, 1), counts.map { it.count })
        assertEquals(listOf(true, true), counts.map { it.mine })

        val assistantOnly = ChatUiLogic.reactionCounts(listOf(MessageReaction("👍", "assistant")))
        assertEquals(1, assistantOnly.single().count)
        assertFalse(assistantOnly.single().mine)
    }

    @Test
    fun messagePreviewHasNoMarkdownSymbols() {
        val preview = ChatUiLogic.messagePreview(
            message("## Plans\n\n- **Ada** and *Ben*\n- `code` and [notes](https://example.org)"),
        )
        assertEquals("Plans Ada and Ben code and notes", preview)
        assertFalse(preview.contains("**"))
        assertFalse(preview.contains("#"))
        assertFalse(preview.contains("]("))
    }

    @Test
    fun emptyChatWithNoRunningTurnShowsTheEmptyLine() {
        assertTrue(ChatUiLogic.showEmptyChatLine(hasMessages = false, isThinking = false))
        assertFalse(ChatUiLogic.showEmptyChatLine(hasMessages = false, isThinking = true))
        assertFalse(ChatUiLogic.showEmptyChatLine(hasMessages = true, isThinking = false))
        assertFalse(ChatUiLogic.showEmptyChatLine(hasMessages = true, isThinking = true))
    }

    @Test
    fun jumpToLatestHidesAtTheNewestMessage() {
        assertFalse(shouldShowJumpToLatest(true, 0, 0))
        assertTrue(shouldShowJumpToLatest(true, 0, 1))
        assertTrue(shouldShowJumpToLatest(true, 1, 0))
        assertFalse(shouldShowJumpToLatest(false, 1, 0))
    }
}
