package nod.client.logic

sealed interface ConnectionState {
    data object NotSetUp : ConnectionState
    data object Connecting : ConnectionState
    data object Connected : ConnectionState
    data object NeedsSignIn : ConnectionState
    data class Failed(val reason: String) : ConnectionState
}

object ConnectionLogic {
    const val TIMEOUT_MS = 30_000L

    fun initialState(validSettings: Boolean): ConnectionState =
        if (validSettings) ConnectionState.Connecting else ConnectionState.NotSetUp
}
