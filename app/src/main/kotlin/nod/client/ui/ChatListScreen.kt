package nod.client.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.logic.AskLogic
import nod.client.logic.ChatUiLogic
import nod.client.logic.ClipboardText
import nod.client.logic.ConnectionState
import nod.client.logic.DayWords
import nod.client.logic.FaceLogic
import nod.client.logic.FaceMood
import nod.client.logic.HomeLogic
import nod.client.logic.Moments
import nod.client.logic.OpenAsk
import nod.client.model.AppState
import nod.client.model.Bot
import nod.client.ui.components.BarIcon
import nod.client.ui.components.EmptyPage
import nod.client.ui.components.MainButton
import nod.client.ui.components.NewsDot
import nod.client.ui.components.NodFace
import nod.client.ui.components.Panel
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SectionLabel
import nod.client.ui.components.TabHeader
import nod.client.ui.components.sideSpace
import nod.client.ui.theme.tones

@Composable
internal fun dayWords(): DayWords = DayWords(
    today = stringResource(R.string.today),
    yesterday = stringResource(R.string.yesterday),
    tomorrow = stringResource(R.string.tomorrow),
    twentyFour = phoneUses24Hours(),
)

/** The phone's own 12 or 24 hour setting. */
@Composable
internal fun phoneUses24Hours(): Boolean = android.text.format.DateFormat.is24HourFormat(LocalContext.current)

/** A page of the bottom bar: title, content, notices and the bar itself. */
@Composable
internal fun TabPage(
    controller: NodController,
    title: String,
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        topBar = { TabHeader(title, actions = actions) },
        bottomBar = { NodBottomBar(controller) },
        snackbarHost = { NoticeHost(controller) },
        content = content,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatListScreen(controller: NodController, onOpenLogin: (String) -> Unit) {
    TabPage(
        controller = controller,
        title = stringResource(R.string.tab_chats),
        actions = {
            if (controller.appState != null) {
                BarIcon(R.drawable.ic_search, stringResource(R.string.search_all), onClick = { controller.open(Route.SearchAll) })
            }
        },
    ) { padding ->
        val state = controller.appState
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (state == null) {
                NotConnected(controller, onOpenLogin, onWrite = { controller.open(Route.Chat(null)) })
            } else {
                Column {
                    ConnectionBanner(controller)
                    PullToRefreshBox(isRefreshing = controller.refreshing, onRefresh = controller::refreshByHand) {
                        ChatList(controller, state)
                    }
                }
            }
        }
    }
}

/** Instead of a page that has nothing to show yet: why, and what to do about it. */
@Composable
internal fun NotConnected(controller: NodController, onOpenLogin: (String) -> Unit, onWrite: (() -> Unit)? = null) {
    when (val connection = controller.connectionState) {
        ConnectionState.NotSetUp, ConnectionState.Connecting, ConnectionState.Connected -> EmptyPage(
            mood = FaceMood.WORKING,
            title = stringResource(R.string.connecting_title),
            text = stringResource(R.string.connecting_tailscale),
        )
        ConnectionState.NeedsSignIn -> EmptyPage(
            mood = FaceMood.NEEDS_YOU,
            title = stringResource(R.string.tailscale_sign_in),
            text = stringResource(R.string.sign_in_text),
        ) {
            if (controller.loginUrl.isNotBlank()) {
                MainButton(stringResource(R.string.open_sign_in), onClick = { onOpenLogin(controller.loginUrl) })
            }
            QuietButton(
                text = stringResource(R.string.check_again),
                onClick = controller.connection::checkAgain,
                enabled = !controller.connecting,
            )
        }
        is ConnectionState.Failed -> EmptyPage(
            mood = FaceMood.ASLEEP,
            title = stringResource(R.string.unreachable_title),
            text = connection.reason,
        ) {
            MainButton(stringResource(R.string.retry), onClick = controller::refreshByHand, busy = controller.refreshing)
            // It waits on the phone until the owner sends it.
            if (onWrite != null) QuietButton(stringResource(R.string.write_offline), onClick = onWrite)
            QuietButton(
                text = stringResource(R.string.connection_settings),
                onClick = { controller.open(Route.Page(SettingsPage.CONNECTION)) },
            )
            if (controller.settings?.keepChats == false) {
                QuietButton(stringResource(R.string.keep_chats), onClick = { controller.open(Route.Page(SettingsPage.PRIVACY)) })
            }
        }
    }
}

@Composable
private fun ChatList(controller: NodController, state: AppState) {
    val settings = controller.settings
    val showAsks = settings?.homeAsks != false
    val asks = remember(state, showAsks) { if (showAsks) AskLogic.openAsks(state) else emptyList() }
    val open = remember(state, settings?.homeTasks) { if (settings?.homeTasks != false) HomeLogic.openTasks(state.tasks) else emptyList() }
    val schedules = controller.work.schedules
    val next = remember(schedules, settings?.homeSchedules) {
        if (settings?.homeSchedules == true) HomeLogic.nextSchedules(schedules.orEmpty()) else emptyList()
    }
    val words = dayWords()
    val side = sideSpace(14.dp)
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = side, end = side, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val unsent = controller.outbox.filter { it.failed }
        if (unsent.isNotEmpty()) {
            item(key = "unsent") {
                Row(Modifier.fillMaxWidth().padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = pluralStringResource(R.plurals.waiting_to_send, unsent.size, unsent.size),
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.weight(1f),
                    )
                    QuietButton(stringResource(R.string.open_unsent), onClick = { controller.open(Route.Chat(unsent.first().botId)) })
                }
            }
        }
        if (settings != null && !settings.keepChats && !settings.keepChatsOffered && !controller.sampleMode) {
            item(key = "keep-chats") {
                Panel {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.keep_chats_offer), style = MaterialTheme.typography.labelLarge)
                        Text(stringResource(R.string.keep_chats_offer_text), style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            QuietButton(stringResource(R.string.keep_chats_offer_yes), flush = true, onClick = {
                                controller.setHome { it.copy(keepChatsOffered = true) }
                                controller.open(Route.Page(SettingsPage.PRIVACY))
                            })
                            QuietButton(stringResource(R.string.keep_chats_offer_no), onClick = { controller.setHome { it.copy(keepChatsOffered = true) } })
                        }
                    }
                }
            }
        }
        items(asks, key = { "ask-${it.messageId}-${it.botId}" }) { ask ->
            AskTile(controller, ask, state.bots.firstOrNull { it.id == ask.botId })
        }
        item(key = "nod") { NodTile(controller, words) }
        if (open.isNotEmpty()) {
            item(key = "open-tasks") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel(stringResource(R.string.home_tasks), Modifier.weight(1f))
                    QuietButton(stringResource(R.string.home_all_tasks), onClick = { controller.open(Route.Tasks) })
                }
            }
            items(open, key = { "task-${it.first.id}" }) { (task, group) -> TaskCard(controller, task, group, words) }
        }
        if (next.isNotEmpty()) {
            item(key = "next-schedules") { SectionLabel(stringResource(R.string.home_schedules)) }
            items(next, key = { "schedule-${it.id}" }) { ScheduleCard(controller, it, words) }
        }
        if (state.bots.isNotEmpty()) {
            item(key = "helpers") { SectionLabel(stringResource(R.string.helpers)) }
            items(state.bots, key = { it.id }) { HelperRow(controller, it, words) }
        }
    }
}

/** Something waits for the owner. A tap opens the chat at the card. */
@Composable
private fun AskTile(controller: NodController, ask: OpenAsk, bot: Bot?) {
    val tones = MaterialTheme.tones
    val name = bot?.name ?: stringResource(R.string.chat_title_nod)
    Surface(
        onClick = { controller.open(Route.Chat(ask.botId, askId = ask.messageId.ifBlank { null })) },
        shape = MaterialTheme.shapes.large,
        color = tones.ask,
        contentColor = tones.onAsk,
        border = BorderStroke(1.dp, tones.askEdge),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ChatFace(controller, bot, FaceMood.NEEDS_YOU, 42.dp)
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(if (ask.isApproval) R.string.ask_approval else R.string.ask_question, name),
                    style = MaterialTheme.typography.labelMedium,
                    color = tones.onAskSoft,
                )
                Text(
                    text = ask.text,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Nod's own chat is the reason for the app, so it gets the large tile. */
@Composable
private fun NodTile(controller: NodController, words: DayWords) {
    val tones = MaterialTheme.tones
    val last = controller.messagesOf(null)?.messages?.lastOrNull()
    val working = controller.isWorking(null)
    val news = controller.hasNews(null)
    val preview = when {
        working -> controller.activityLine(null) ?: stringResource(R.string.status_thinking)
        last == null -> stringResource(R.string.empty_chat_text)
        else -> {
            val line = ChatUiLogic.messagePreview(last)
            if (last.isAssistant) line else stringResource(R.string.you_said, line)
        }
    }
    Surface(
        onClick = { controller.open(Route.Chat(null)) },
        shape = MaterialTheme.shapes.extraLarge,
        color = tones.hero,
        contentColor = tones.onHero,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 138.dp).padding(horizontal = 20.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            NodFace(if (working) FaceMood.WORKING else FaceMood.IDLE, 76.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.chat_title_nod),
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = Moments.short(last?.createdAt, words),
                        style = MaterialTheme.typography.labelSmall,
                        color = tones.onHeroSoft,
                    )
                    if (news) NewsDot(stringResource(R.string.unread_indicator))
                }
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (news) tones.onHero else tones.onHeroSoft,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun HelperRow(controller: NodController, bot: Bot, words: DayWords) {
    val colors = MaterialTheme.colorScheme
    val working = controller.isWorking(bot.id)
    val news = controller.hasNews(bot.id)
    val preview = when {
        working -> controller.activityLine(bot.id) ?: stringResource(R.string.status_thinking)
        bot.needsYou && bot.question.isNotBlank() -> bot.question
        bot.lastMessageText.isBlank() -> bot.job
        bot.lastMessageMine -> stringResource(R.string.you_said, ChatUiLogic.stripMarkdown(bot.lastMessageText))
        else -> ChatUiLogic.stripMarkdown(bot.lastMessageText)
    }
    Surface(
        onClick = { controller.open(Route.Chat(bot.id)) },
        shape = MaterialTheme.shapes.large,
        color = Color.Transparent,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 6.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ChatFace(controller, bot, if (working) FaceMood.WORKING else FaceLogic.moodOf(bot.status), 52.dp)
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = ClipboardText.mark(bot.name, keepEmoji = true),
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = Moments.short(bot.lastMessageAt, words),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                    )
                    if (news) NewsDot(stringResource(R.string.unread_indicator))
                }
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = if (news) FontWeight.SemiBold else null,
                    color = if (news) colors.onSurface else colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
