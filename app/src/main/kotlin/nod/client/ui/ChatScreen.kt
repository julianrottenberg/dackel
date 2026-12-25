package nod.client.ui

import android.view.ViewTreeObserver
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import nod.client.R
import nod.client.logic.AskLogic
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.runtime.rememberUpdatedState
import nod.client.logic.ChatRow
import androidx.lifecycle.compose.LifecycleStartEffect
import nod.client.data.DraftStore
import nod.client.logic.ChatRows
import nod.client.logic.ChatUiLogic
import nod.client.logic.ClipboardText
import nod.client.logic.ConnectionState
import nod.client.logic.FaceLogic
import nod.client.logic.FaceMood
import nod.client.logic.Outbox
import nod.client.logic.SpokenText
import nod.client.model.Bot
import nod.client.model.ChatMessage
import nod.client.ui.components.BarIcon
import nod.client.ui.components.EmptyPage
import nod.client.ui.components.MainButton
import nod.client.ui.components.Panel
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SensitiveControl
import nod.client.ui.components.TapGuard
import nod.client.ui.components.sideSpace

private val quickReactions = listOf("👍", "❤️", "😂", "🎉", "😮", "😢")

@Composable
internal fun ChatScreen(controller: NodController, route: Route.Chat, onOpenLogin: (String) -> Unit = {}) {
    val botId = route.botId
    val state = controller.appState
    val bot = state?.bots?.firstOrNull { it.id == botId }
    val focus = remember { FocusRequester() }
    var actionsFor by remember { mutableStateOf<ChatMessage?>(null) }
    val searching = route.messageId != null
    val activity = LocalActivity.current

    LaunchedEffect(route) {
        controller.prepareChat(botId)
        if (route.messageId != null) controller.loadAround(botId, route.messageId)
    }
    DisposableEffect(route) {
        onDispose {
            if (activity?.isChangingConfigurations != true) controller.stopReadingOnLeave(route)
        }
    }
    if (!searching) {
        LifecycleStartEffect(botId) {
            controller.unread.arrived(botId)
            onStopOrDispose {}
        }
    }
    // What is sent from an old place in the chat appears at its end, so the chat goes there.
    if (searching) {
        LaunchedEffect(botId) {
            val before = controller.outbox.mapTo(HashSet()) { it.clientId }
            snapshotFlow { Outbox.forChat(controller.outbox, botId).any { it.clientId !in before } }.first { it }
            controller.open(Route.Chat(botId))
        }
    }
    // The "New message" shortcut: the composer of Nod's own chat, with the keyboard up.
    val keyboard = LocalSoftwareKeyboardController.current
    val window = LocalWindowInfo.current
    LaunchedEffect(botId, searching) {
        if (botId != null || searching) return@LaunchedEffect
        // Android ignores the wish for a keyboard while the launcher still has the focus. The wish is
        // no key of this effect: taking it would end the effect before the field gets the focus.
        snapshotFlow { controller.composerWanted != 0L && window.isWindowFocused }.collect { wanted ->
            if (!wanted) return@collect
            controller.composerWanted = 0L
            withFrameNanos { }
            runCatching { focus.requestFocus() }
            keyboard?.show()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        topBar = { ChatBar(controller, botId, bot) },
        snackbarHost = { NoticeHost(controller) },
        bottomBar = {
            Column(Modifier.fillMaxWidth()) {
                if (searching) {
                    LatestBar { controller.open(Route.Chat(botId)) }
                }
                Composer(controller, botId, bot, focus)
                StillSendDialog(controller)
                if (botId == null) ClearDialog(controller)
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            ConnectionBanner(controller)
            MessageList(
                controller,
                route,
                bot,
                onOpenLogin,
                onActions = { actionsFor = it },
                onReply = { message ->
                    controller.reply(botId, ReplyTarget(message.id, ChatUiLogic.replyQuote(message)))
                    runCatching { focus.requestFocus() }
                },
            )
        }
    }

    actionsFor?.let { message ->
        MessageActions(
            controller = controller,
            message = message,
            botId = botId,
            canReply = !message.isUnsentDraft && (controller.storedChatsAt == null || !message.isQuestion),
            onReply = {
                controller.reply(botId, ReplyTarget(message.id, ChatUiLogic.replyQuote(message)))
                runCatching { focus.requestFocus() }
            },
            onClose = { actionsFor = null },
        )
    }
}

@Composable
private fun ChatBar(controller: NodController, botId: String?, bot: Bot?) {
    val working = controller.isWorking(botId)
    val name = if (botId == null) stringResource(R.string.chat_title_nod) else bot?.name ?: stringResource(R.string.helper_default)
    val line = when {
        controller.connectionState !is ConnectionState.Connected -> connectionWord(controller.connectionState)
        working -> controller.activityLine(botId) ?: stringResource(R.string.status_thinking)
        else -> bot?.job.orEmpty()
    }
    val mood = when {
        working -> FaceMood.WORKING
        bot != null -> FaceLogic.moodOf(bot.status)
        else -> FaceMood.IDLE
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .heightIn(min = 64.dp)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BarIcon(R.drawable.ic_arrow_back, stringResource(R.string.back_chats), onClick = controller::back)
        ChatFace(controller, bot, mood, 40.dp, Modifier.padding(start = 2.dp))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(
                text = ClipboardText.mark(name, keepEmoji = true),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            if (line.isNotBlank()) {
                Text(
                    text = ClipboardText.mark(line, keepEmoji = true),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        BarIcon(R.drawable.ic_search, stringResource(R.string.search_messages), onClick = {
            controller.open(Route.Search(botId))
        })
        ChatMenu(controller, botId)
    }
}

private enum class Confirm { RESET, RESTART }

@Composable
private fun ChatMenu(controller: NodController, botId: String?) {
    var open by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Confirm?>(null) }
    val state = controller.appState
    Box {
        BarIcon(R.drawable.ic_more_vert, stringResource(R.string.chat_menu), onClick = { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = MaterialTheme.shapes.medium) {
            MenuLine(R.drawable.ic_refresh, stringResource(R.string.refresh)) {
                open = false
                controller.refreshByHand()
            }
            if (botId == null && state?.chatRecoveryTurnId != null) {
                MenuLine(R.drawable.ic_play, stringResource(R.string.restart_context)) {
                    open = false
                    confirm = Confirm.RESTART
                }
            }
            if (botId == null && state?.conversationResetEnabled == true && state.threadId.isNotBlank()) {
                MenuLine(R.drawable.ic_delete, stringResource(R.string.reset_conversation)) {
                    open = false
                    confirm = Confirm.RESET
                }
            }
        }
    }
    when (confirm) {
        Confirm.RESET -> ConfirmDialog(
            title = stringResource(R.string.reset_conversation_title),
            text = stringResource(R.string.reset_conversation_text),
            action = stringResource(R.string.reset_conversation_action),
            danger = true,
            onConfirm = controller::resetConversation,
            onClose = { confirm = null },
        )
        Confirm.RESTART -> ConfirmDialog(
            title = stringResource(R.string.restart_context_title),
            text = stringResource(R.string.restart_context_text),
            action = stringResource(R.string.restart_context_action),
            onConfirm = controller::restartContext,
            onClose = { confirm = null },
        )
        null -> Unit
    }
}

@Composable
internal fun MenuLine(icon: Int, text: String, onClick: () -> Unit) = MenuLine(icon, text, guard = null, onClick = onClick)

@Composable
internal fun MenuLine(icon: Int, text: String, guard: TapGuard?, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text, style = MaterialTheme.typography.bodyMedium) },
        leadingIcon = { Icon(painterResource(icon), contentDescription = null) },
        onClick = { if (guard == null) onClick() else guard.tap(onClick) },
        enabled = guard?.ready != false,
    )
}

@Composable
internal fun ConfirmDialog(
    title: String,
    text: String,
    action: String,
    onConfirm: () -> Unit,
    onClose: () -> Unit,
    danger: Boolean = false,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            // The second tap of a double tap must not confirm what the first one asked for (ACT-12).
            SensitiveControl { guard ->
                QuietButton(
                    text = action,
                    color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    guard = guard,
                    onClick = {
                        onClose()
                        onConfirm()
                    },
                )
            }
        },
        dismissButton = { QuietButton(stringResource(R.string.cancel), onClick = onClose) },
    )
}

@Composable
private fun LatestBar(onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(12.dp),
        contentAlignment = Alignment.Center,
    ) { MainButton(stringResource(R.string.back_to_latest), onClick) }
}

@Composable
private fun MessageList(
    controller: NodController,
    route: Route.Chat,
    bot: Bot?,
    onOpenLogin: (String) -> Unit,
    onActions: (ChatMessage) -> Unit,
    onReply: (ChatMessage) -> Unit,
) {
    val botId = route.botId
    val state = controller.appState
    val page = controller.messagesOf(botId, route.messageId)
    val today = stringResource(R.string.today)
    val yesterday = stringResource(R.string.yesterday)
    val messages = page?.messages.orEmpty()
    val twentyFour = phoneUses24Hours()
    val rows = remember(messages, today, yesterday, twentyFour) { ChatRows.of(messages, today, yesterday, twentyFour).asReversed() }
    val searching = route.messageId != null
    val live = if (searching) emptyList() else controller.live.forChat(botId)
        .filter { answer -> messages.none { it.streamId == answer.id } }
    val outbox = if (searching) emptyList() else Outbox.forChat(controller.outbox, botId)
        .filter { sent -> messages.none { it.id == sent.clientId } }
    val working = !searching && controller.isWorking(botId) && live.none { !it.done }
    val recovery = !searching && botId == null && state?.chatRecoveryTurnId != null
    val asks = remember(state, searching, botId, controller.storedChatsAt) {
        if (searching || botId != null || controller.storedChatsAt != null) emptyList() else AskLogic.ofHelpers(state?.tasks.orEmpty())
    }

    if (page?.error != null && route.messageId != null) {
        EmptyPage(FaceMood.ASLEEP, stringResource(R.string.unreachable_title), page.error) {
            MainButton(stringResource(R.string.retry), onClick = { controller.retryAround(botId, route.messageId) })
        }
        return
    }
    if (page == null && outbox.isEmpty()) {
        when {
            state == null && controller.connectionState !is ConnectionState.Connected -> NotConnected(controller, onOpenLogin)
            state != null && botId != null && bot == null -> EmptyPage(
                mood = FaceMood.ASLEEP,
                title = stringResource(R.string.helper_gone_title),
                text = stringResource(R.string.helper_gone_text),
            ) { MainButton(stringResource(R.string.back_chats), onClick = controller::back) }
            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                // The bar above says so when Nod can't be reached.
                if (controller.connectionState !is ConnectionState.Failed) CircularProgressIndicator(Modifier.size(30.dp))
            }
        }
        return
    }
    if (rows.isEmpty() && live.isEmpty() && outbox.isEmpty() && !working && asks.isEmpty()) {
        EmptyPage(
            mood = FaceMood.IDLE,
            title = if (botId == null) stringResource(R.string.empty_chat_title) else stringResource(R.string.empty_helper_title, bot?.name.orEmpty()),
            text = if (botId == null) stringResource(R.string.empty_chat_text) else bot?.job.orEmpty(),
        )
        return
    }

    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val atEnd by remember { derivedStateOf { list.isAtEnd() } }
    // Of the chat itself: a place found by the search may lie far behind it.
    val newestId = controller.messagesOf(botId)?.messages?.lastOrNull()?.id
    val place = rememberReadingPlace(list)
    val ownerSpokeLast = messages.indexOfLast { !it.isAssistant }
    val quiet = state?.llmReady == true && state.turns.none { it.isActive }

    val chatKey = DraftStore.chatKey(botId)
    val before = asks.size + live.size + outbox.size + listOf(working, recovery).count { it }
    val unread = controller.unread
    val firstUnread = if (searching) null else unread.goesTo(chatKey)
    val holds = !searching && unread.holds(chatKey)

    KeepAtEnd(
        list = list,
        newest = "${asks.lastOrNull()?.questionMessageId}/${working || recovery}/${outbox.lastOrNull()?.clientId}/${live.lastOrNull()?.id}/${rows.firstOrNull()?.key}",
        enabled = !searching && firstUnread == null,
    )
    val lastSent = outbox.lastOrNull()?.clientId
    var knownSent by remember { mutableStateOf(lastSent) }
    LaunchedEffect(lastSent) {
        // Whoever writes wants to be at the end.
        if (lastSent != null && lastSent != knownSent) unread.settle(chatKey)
        knownSent = lastSent
        if (outbox.isNotEmpty()) list.scrollToItem(0)
    }
    StartAt(list, rows.map { it.message.id }, route.askId ?: route.messageId, before = before)
    StartAtUnread(controller, list, rows, before, chatKey, firstUnread, given = route.askId != null)
    if (!searching) {
        val newestAnswer = messages.lastOrNull { it.isAssistant }?.id
        LaunchedEffect(atEnd, newestAnswer, holds) { if (atEnd && !holds) controller.markSeen(botId) }
        ReadSoFar(list, rows, before, enabled = !holds) { controller.markSeenUpTo(botId, it) }
        LaunchedEffect(list, page?.hasMore) {
            if (page?.hasMore != true) return@LaunchedEffect
            snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
                .distinctUntilChanged()
                .filter { it > 0 && it >= list.layoutInfo.totalItemsCount - 4 }
                .collect { controller.loadOlder(botId) }
        }
    }

    Box(Modifier.fillMaxSize()) {
        if (!searching) FinishedAnswerAnnouncer(messages, live)
        ChatTextScale(controller.settings?.chatText?.scale ?: 1f) {
            LazyColumn(
                state = list,
                reverseLayout = true,
                contentPadding = PaddingValues(start = sideSpace(18.dp), end = sideSpace(18.dp), top = 8.dp, bottom = 14.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    // The end of the chat must not flash up on the way to the first unread answer.
                    .drawWithContent { if (firstUnread == null) drawContent() },
            ) {
                if (recovery) item(key = "recovery") { RecoveryCard(controller) }
                items(asks.asReversed(), key = { "ask-${it.id}" }) { HelperAskItem(controller, it) }
                if (working) {
                    item(key = "working") {
                        WorkingItem(controller, bot, controller.activityLine(botId) ?: stringResource(R.string.status_thinking))
                    }
                }
                items(outbox.asReversed(), key = { it.clientId }) { OutgoingItem(controller, it) }
                itemsIndexed(live.asReversed(), key = { _, answer -> answer.id }) { index, answer ->
                    LiveItem(
                        controller = controller,
                        answer = answer,
                        bot = bot,
                        headed = index == live.lastIndex && rows.firstOrNull()?.message?.isAssistant != true,
                        modifier = Modifier.onSizeChanged { place.grew(answer.id, it.height) }.onPlaced { place.keep() },
                    )
                }
                itemsIndexed(rows, key = { _, row -> row.key }) { index, row ->
                    val position = messages.lastIndex - index
                    val newFromHere = !searching && unread.place?.let { it.chatKey == chatKey && it.messageId == row.message.id } == true
                    Column {
                        if (newFromHere) NewFromHere()
                        MessageItem(
                            controller = controller,
                            row = row,
                            bot = bot,
                            options = MessageOptions(
                                canRetry = row.message.retryable && row.message.id == newestId && quiet && outbox.isEmpty() &&
                                    controller.storedChatsAt == null,
                                latestWord = position > ownerSpokeLast && !searching,
                                highlighted = row.message.id == route.messageId,
                            ),
                            onActions = { onActions(row.message) },
                            // The same messages the options' "Reply" is offered for.
                            onReply = { onReply(row.message) }.takeIf {
                                !row.message.isUnsentDraft && (controller.storedChatsAt == null || !row.message.isQuestion)
                            },
                        )
                    }
                }
                if (page?.hasMore == true) {
                    item(key = "older") {
                        Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                            if (controller.loadingOlder) {
                                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                            } else {
                                QuietButton(stringResource(R.string.load_older), onClick = { controller.loadOlder(botId) })
                            }
                        }
                    }
                }
        }
        }
        val far by remember { derivedStateOf { list.firstVisibleItemIndex > 1 || list.firstVisibleItemScrollOffset > list.layoutInfo.viewportSize.height } }
        if (far && !searching) {
            val label = stringResource(R.string.jump_to_latest)
            SmallFloatingActionButton(
                onClick = { scope.launch { list.animateScrollToItem(0) } },
                shape = CircleShape,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 10.dp)
                    .size(48.dp)
                    .semantics { contentDescription = label },
            ) { Icon(painterResource(R.drawable.ic_arrow_down), contentDescription = null) }
        }
    }
}

private fun LazyListState.isAtEnd(): Boolean = firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset < 80

/**
 * The list counts from its end, so every word added to an answer would push the lines above it
 * up. While the owner reads further up, the list moves along and the lines stay where they are.
 */
private class ReadingPlace(private val list: LazyListState) {
    private val heights = HashMap<String, Int>()
    private var change = 0
    private var moved = false

    fun grew(id: String, height: Int) {
        change += height - (heights.put(id, height) ?: return)
    }

    /** Not before the lines are placed: the list writes down its old place after it has measured them. */
    fun keep() {
        val by = change.also { change = 0 }
        if (by == 0 || list.isAtEnd() || list.isScrollInProgress) return
        list.requestScrollToItem(list.firstVisibleItemIndex, (list.firstVisibleItemScrollOffset + by).coerceAtLeast(0))
        moved = true
    }

    /** The new place counts from the next frame on. This one would show the lines in the wrong place. */
    fun mayDraw(): Boolean = !moved.also { moved = false }
}

@Composable
private fun rememberReadingPlace(list: LazyListState): ReadingPlace {
    val view = LocalView.current
    val place = remember(list) { ReadingPlace(list) }
    DisposableEffect(view, place) {
        val check = ViewTreeObserver.OnPreDrawListener { place.mayDraw() }
        view.viewTreeObserver.addOnPreDrawListener(check)
        onDispose { view.viewTreeObserver.removeOnPreDrawListener(check) }
    }
    return place
}

/** The list keeps its place by item. At the end of a chat the place is the end, so new items move it. */
@Composable
private fun KeepAtEnd(list: LazyListState, newest: String, enabled: Boolean) {
    var known by remember { mutableStateOf(newest) }
    SideEffect {
        if (newest == known) return@SideEffect
        known = newest
        val near = list.firstVisibleItemIndex <= 1 && list.firstVisibleItemScrollOffset < 200
        if (enabled && near && !list.isScrollInProgress) list.requestScrollToItem(0)
    }
}

/** Opens the chat at a certain message, once. */
@Composable
private fun StartAt(list: LazyListState, ids: List<String>, wanted: String?, before: Int) {
    var done by rememberSaveable(wanted) { mutableStateOf(wanted == null) }
    LaunchedEffect(wanted, ids) {
        if (done) return@LaunchedEffect
        val index = ids.indexOf(wanted)
        if (index < 0) return@LaunchedEffect
        done = true
        list.scrollToItem(index + before)
    }
}

/** Shows the first unread answer from its beginning, once per visit. */
@Composable
private fun StartAtUnread(
    controller: NodController,
    list: LazyListState,
    rows: List<ChatRow>,
    before: Int,
    chatKey: String,
    wanted: String?,
    given: Boolean,
) {
    val unread = controller.unread
    LaunchedEffect(given) { if (given) unread.settle(chatKey) }
    LaunchedEffect(wanted, rows) {
        val index = rows.indexOfFirst { it.message.id == (wanted ?: return@LaunchedEffect) }
        // Coming back to a chat that was opened at a question finds an unread answer too. The question keeps its place.
        if (index >= 0 && !given) list.showTop(index + before)
        unread.settle(chatKey)
    }
    LaunchedEffect(list, chatKey) {
        list.interactionSource.interactions.collect { if (it is DragInteraction.Start) unread.settle(chatKey) }
    }
}

/** The list counts from its end, so the top of an item is as far from there as the item is high. */
private suspend fun LazyListState.showTop(index: Int) {
    scrollToItem(index)
    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
    val room = layoutInfo.viewportSize.height - layoutInfo.beforeContentPadding - layoutInfo.afterContentPadding
    scrollToItem(index, item.size - room)
}

/** An answer counts as read once its end was on the screen. */
@Composable
private fun ReadSoFar(list: LazyListState, rows: List<ChatRow>, before: Int, enabled: Boolean, onRead: (ChatMessage) -> Unit) {
    val shown by rememberUpdatedState(rows)
    val offset by rememberUpdatedState(before)
    val read by rememberUpdatedState(onRead)
    LaunchedEffect(list, enabled) {
        if (!enabled) return@LaunchedEffect
        snapshotFlow {
            val lowest = list.firstVisibleItemIndex + if (list.firstVisibleItemScrollOffset < 80) 0 else 1
            val highest = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            // Only what is on the screen: above a long message of the owner's own there may be an answer nobody saw.
            shown.take((highest - offset + 1).coerceAtLeast(0)).drop((lowest - offset).coerceAtLeast(0))
                .firstOrNull { it.message.isAssistant }?.message
        }.distinctUntilChanged().collect { if (it != null) read(it) }
    }
}

@Composable
private fun NewFromHere() {
    val color = MaterialTheme.colorScheme.primary
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        HorizontalDivider(Modifier.weight(1f), color = color.copy(alpha = 0.4f))
        Text(stringResource(R.string.new_from_here), style = MaterialTheme.typography.labelMedium, color = color)
        HorizontalDivider(Modifier.weight(1f), color = color.copy(alpha = 0.4f))
    }
}

@Composable
private fun RecoveryCard(controller: NodController) {
    Panel(Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Text(stringResource(R.string.recovery_title), style = MaterialTheme.typography.titleSmall)
        Text(
            text = stringResource(R.string.recovery_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )
        MainButton(stringResource(R.string.restart_context), onClick = controller::restartContext)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MessageActions(
    controller: NodController,
    message: ChatMessage,
    botId: String?,
    canReply: Boolean,
    onReply: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val mine = message.reactions.firstOrNull { it.actor == "user" }?.emoji
    val codeLabel = stringResource(R.string.aloud_code_block)
    val readable = remember(message, codeLabel) { SpokenText.of(message, codeLabel) != null }
    val readingThis = controller.reading?.messageId == message.id
    ModalBottomSheet(onDismissRequest = onClose, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 20.dp)) {
            if (message.takesReaction && controller.storedChatsAt == null) {
                Text(
                    text = stringResource(R.string.reaction_is_reply),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
                )
                // Nod may take one as a yes, so the sheet has to stand still first (ACT-12).
                SensitiveControl { guard ->
                    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                        for (emoji in quickReactions) {
                            val label = stringResource(R.string.react_with, emoji)
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .selectable(selected = emoji == mine, enabled = guard.ready, role = Role.Button) {
                                        onClose()
                                        controller.react(message, emoji, botId)
                                    }
                                    .semantics { contentDescription = label },
                                contentAlignment = Alignment.Center,
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = if (emoji == mine) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                                    modifier = Modifier.size(46.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(emoji, style = MaterialTheme.typography.headlineSmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (canReply) {
                MenuLine(R.drawable.ic_reply, stringResource(R.string.reply)) {
                    onClose()
                    onReply()
                }
            }
            if (readingThis) {
                MenuLine(R.drawable.ic_stop, stringResource(R.string.aloud_stop)) {
                    onClose()
                    controller.stopReading()
                }
            } else if (readable) {
                MenuLine(R.drawable.ic_volume_up, stringResource(R.string.aloud_read)) {
                    onClose()
                    controller.readAloud(message, botId)
                }
            }
            if (message.shownText.isNotBlank()) {
                MenuLine(R.drawable.ic_copy, stringResource(R.string.copy_message)) {
                    onClose()
                    copySensitiveText(context, "message", message.shownText)
                }
                MenuLine(R.drawable.ic_share, stringResource(R.string.share_message)) {
                    onClose()
                    shareText(context, message.shownText)
                }
                if (message.id.isNotBlank()) {
                    MenuLine(R.drawable.ic_select_text, stringResource(R.string.select_text)) {
                        onClose()
                        controller.open(Route.Words(botId, message.id))
                    }
                }
            }
            val turnId = message.turnId
            if (message.isAssistant && turnId != null && controller.storedChatsAt == null) {
                MenuLine(R.drawable.ic_usage, stringResource(R.string.steps_title)) {
                    onClose()
                    controller.setup.showSteps(turnId)
                }
            }
            if (message.canDismiss && controller.storedChatsAt == null) {
                MenuLine(R.drawable.ic_close, stringResource(R.string.dismiss_message)) {
                    onClose()
                    controller.dismiss(message)
                }
            }
        }
    }
}
