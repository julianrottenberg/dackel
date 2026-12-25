package nod.client

import nod.client.logic.NotificationRouting
import nod.client.logic.PendingChat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationRoutingTest {
    @Test
    fun ignoresMissingAndBlankChatIds() {
        assertNull(NotificationRouting.chatKey(null))
        assertNull(NotificationRouting.chatKey(""))
        assertNull(NotificationRouting.chatKey("   "))
    }

    @Test
    fun keepsAValidChatId() {
        assertEquals("main", NotificationRouting.chatKey("main"))
        assertEquals("bot-ben", NotificationRouting.chatKey("bot-ben"))
    }

    @Test
    fun pendingChatIsTakenOnce() {
        PendingChat.set(null)
        PendingChat.set("bot-ada")
        assertEquals("bot-ada", PendingChat.take())
        assertNull(PendingChat.take())
    }

    @Test
    fun pendingChatDropsBlankValues() {
        PendingChat.set("bot-ada")
        PendingChat.set(" ")
        assertNull(PendingChat.take())
    }
}
