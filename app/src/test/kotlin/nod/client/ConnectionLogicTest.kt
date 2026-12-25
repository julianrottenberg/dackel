package nod.client

import nod.client.logic.ConnectionLogic
import nod.client.logic.ConnectionState
import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionLogicTest {
    @Test
    fun theFirstStateFollowsTheSettings() {
        assertEquals(ConnectionState.NotSetUp, ConnectionLogic.initialState(false))
        assertEquals(ConnectionState.Connecting, ConnectionLogic.initialState(true))
    }

    @Test
    fun waitingEndsAfterThirtySeconds() {
        assertEquals(30_000L, ConnectionLogic.TIMEOUT_MS)
    }
}
