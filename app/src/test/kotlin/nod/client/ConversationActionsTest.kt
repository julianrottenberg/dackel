package nod.client

import nod.client.model.ModelParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ConversationActionsTest {
    @Test
    fun stateCarriesTheRecoveryTurnOnlyWhileTheServerOffersIt() {
        val recovering = ModelParser.parseState(
            JSONObject("""{"threadId":"thread-1","chatRecovery":{"turnId":"turn-9"}}"""),
        )
        assertEquals("turn-9", recovering.chatRecoveryTurnId)
        assertEquals("thread-1", recovering.threadId)

        val healthy = ModelParser.parseState(JSONObject("""{"threadId":"thread-1"}"""))
        assertNull(healthy.chatRecoveryTurnId)
    }

    @Test
    fun aPendingQuestionCanBeDismissed() {
        val question = ModelParser.parseMessage(
            JSONObject(
                """{"id":"m-1","role":"assistant","text":"Tea?","answerChoicesPending":true}""",
            ),
        )
        assertTrue(question.canDismiss)
        assertFalse(question.canPassNow)

        val plain = ModelParser.parseMessage(
            JSONObject("""{"id":"m-2","role":"assistant","text":"Hello"}"""),
        )
        assertFalse(plain.canDismiss)
        assertFalse(plain.canPassNow)
    }

    @Test
    fun anOpenInteractionCarriesItsIdForTheDismissRoute() {
        val open = ModelParser.parseMessage(
            JSONObject(
                """{"id":"m-3","role":"assistant","interaction":{"id":"i-1","status":"open"}}""",
            ),
        )
        assertTrue(open.canDismiss)
        assertEquals("i-1", open.interactionId)

        val answered = ModelParser.parseMessage(
            JSONObject(
                """{"id":"m-4","role":"assistant","interaction":{"id":"i-2","status":"selected"}}""",
            ),
        )
        assertFalse(answered.canDismiss)
        assertEquals("i-2", answered.interactionId)
    }

    @Test
    fun onlyAnUnhandledPassCardCanBePassed() {
        val card = ModelParser.parseMessage(
            JSONObject(
                """{"id":"m-5","role":"assistant","presentation":{"type":"pass","botId":"$BOT","body":"Take this"}}""",
            ),
        )
        assertTrue(card.isPassCard)
        assertTrue(card.canPassNow)

        val alreadyPassed = ModelParser.parseMessage(
            JSONObject(
                """{"id":"m-6","role":"assistant","presentation":{"type":"pass"},"passed":true}""",
            ),
        )
        assertTrue(alreadyPassed.isPassCard)
        assertFalse(alreadyPassed.canPassNow)
    }

    @Test
    fun serverInfoParsesThePublicConfigurationAndTheDesktopStatus() {
        val info = ModelParser.parseConfiguration(
            JSONObject(
                """{"provider":"openai","model":"gpt","llmReady":true,"integrationsReady":false,"conversationResetEnabled":true}""",
            ),
            ModelParser.parseDesktopStatus(
                JSONObject("""{"running":[],"next":null,"channels":["telegram","matrix"]}"""),
            ),
        )
        assertEquals("openai", info.provider)
        assertEquals("gpt", info.model)
        assertTrue(info.llmReady)
        assertFalse(info.integrationsReady)
        assertTrue(info.conversationResetEnabled)
        val status = info.desktop!!
        assertEquals(0, status.running)
        assertEquals("", status.nextTitle)
        assertEquals(listOf("telegram", "matrix"), status.channels)

        val withoutDesktop = ModelParser.parseConfiguration(JSONObject("{}"))
        assertNull(withoutDesktop.desktop)
        assertFalse(withoutDesktop.llmReady)
        assertFalse(withoutDesktop.conversationResetEnabled)
    }

    private companion object {
        const val BOT = "22222222-2222-4222-8222-222222222222"
    }
}
