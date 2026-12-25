package nod.client.ui

import nod.client.model.Artifact

/** The screens of the app. The controller keeps them as a stack, so back always has one answer. */
sealed interface Route {
    /** The four places in the bottom bar. */
    sealed interface Tab : Route

    data object Chats : Tab
    data object Tasks : Tab
    data object Files : Tab
    data object Settings : Tab

    /**
     * [messageId] opens the part of the chat around a search result. [askId] opens the end of
     * the chat and scrolls to a card that waits for an answer.
     */
    data class Chat(val botId: String?, val messageId: String? = null, val askId: String? = null) : Route
    data class Search(val botId: String?) : Route

    /** The search over Nod's chat and all helpers. */
    data object SearchAll : Route
    data class File(val artifact: Artifact) : Route
    data class Page(val page: SettingsPage) : Route
    data class Setup(val page: SetupPage) : Route

    /** One message by itself, to mark words in it. */
    data class Words(val botId: String?, val messageId: String) : Route

    /** What Nod did in the turn behind one answer. */
    data class Steps(val turnId: String) : Route

    /** One task: how it stands and what happened in it. */
    data class Task(val id: String) : Route

    /** What Nod got ready by itself. */
    data class Prepared(val id: String) : Route

    /** Making a schedule ([id] null) or changing one. */
    data class Schedule(val id: String?) : Route

    /** What another app shared, before the owner picks a chat for it (APP-3). */
    data object Share : Route

    /** [askId] is the message whose request the owner follows. Only that one hands over control. */
    data class Browser(val askId: String? = null) : Route
}

enum class SettingsPage { CONNECTION, NOTIFICATIONS, APPEARANCE, HOME, ALOUD, PRIVACY, SERVER, ABOUT }

/** Nod's own setup pages. On a [secret] one the owner types or sees something that opens other doors. */
enum class SetupPage(val secret: Boolean = false) {
    MEMORY,
    NOTE,
    SKILL,
    VAULT(secret = true),
    VAULT_ENTRY(secret = true),
    APPS,
    APP_SIGN_IN(secret = true),
    CHANNELS,
    TELEGRAM(secret = true),
    USAGE,
    ACTIONS,
    AGENTS,
    AGENT,
    MODELS,
    MODEL_KEY(secret = true),

    /** Nod's quiet hours, own work and spoken replies. */
    NOD,
}
