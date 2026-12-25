package nod.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.logic.AttachmentLogic
import nod.client.logic.AttachmentLogic.FileType
import nod.client.logic.ChatRow
import nod.client.logic.ChatUiLogic
import nod.client.logic.ClipboardText
import nod.client.logic.FaceMood
import nod.client.logic.LiveAnswer
import nod.client.logic.OutgoingMessage
import nod.client.logic.SpokenText
import nod.client.logic.Wav
import nod.client.model.Artifact
import nod.client.model.Bot
import nod.client.model.ChatMessage
import nod.client.model.MessageReaction
import nod.client.model.ModelAlternative
import nod.client.model.PresentationBody
import nod.client.ui.components.BarIcon
import nod.client.ui.components.MainButton
import nod.client.ui.components.Pill
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SensitiveControl
import nod.client.ui.theme.MineBubble
import nod.client.ui.theme.MineBubbleFollowed
import nod.client.ui.theme.tones

/** What the place of a message in the chat allows. */
internal data class MessageOptions(
    val canRetry: Boolean = false,
    /** Nothing from the owner follows, so a draft or a hand-over still makes sense. */
    val latestWord: Boolean = false,
    val highlighted: Boolean = false,
)

@Composable
internal fun DayLabel(label: String) {
    Box(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 6.dp), contentAlignment = Alignment.Center) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
    }
}

@Composable
internal fun MessageItem(
    controller: NodController,
    row: ChatRow,
    bot: Bot?,
    options: MessageOptions,
    onActions: () -> Unit,
    onReply: (() -> Unit)? = null,
) {
    Column {
        row.dayLabel?.let { DayLabel(it) }
        val spot = if (options.highlighted) {
            Modifier.padding(top = 8.dp).background(MaterialTheme.tones.ask, MaterialTheme.shapes.medium).padding(8.dp)
        } else {
            Modifier
        }
        SwipeToReply(onReply) {
            if (row.message.isAssistant) {
                AnswerItem(controller, row, bot, options, onActions, spot)
            } else {
                OwnItem(controller, row, onActions, spot)
            }
        }
    }
}

/** A long press opens the actions. Buttons and links inside keep their own taps. */
@Composable
private fun Modifier.actions(onActions: () -> Unit): Modifier {
    val label = stringResource(R.string.message_actions)
    val haptic = LocalHapticFeedback.current
    val current = rememberUpdatedState(onActions)
    return pointerInput(Unit) {
        detectTapGestures(
            onLongPress = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                current.value()
            },
        )
    }.semantics {
        onLongClick(label) {
            current.value()
            true
        }
    }
}

/** Nod's words stand on the page at full width. A run of them starts with the face and the time. */
@Composable
private fun AnswerItem(
    controller: NodController,
    row: ChatRow,
    bot: Bot?,
    options: MessageOptions,
    onActions: () -> Unit,
    modifier: Modifier,
) {
    val message = row.message
    val botId = message.botId
    val busy = message.id in controller.answering
    Column(
        modifier = modifier.fillMaxWidth().padding(top = if (row.first) 16.dp else 8.dp).actions(onActions),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (row.first) {
            val mood = if (message.isFailure) FaceMood.FAILED else FaceMood.IDLE
            if (message.speakerBotId == null) AnswerHead(controller, bot, mood, row.time) else SpeakerHead(controller, message, mood, row.time)
        }
        if (message.isFailure) {
            // Only where trying again still makes sense. Older failures stay a plain note.
            val alternative = controller.appState?.modelAlternative.takeIf { options.canRetry }
            FailureNote(
                text = message.shownText,
                onRetry = if (options.canRetry) ({ controller.retryTurn(message, botId) }) else null,
                alternative = alternative,
                onUseAlternative = alternative?.let { alt -> { useModelAndRetry(controller, alt, message, botId) } },
                onOpenModels = if (options.canRetry) ({ controller.open(Route.Setup(SetupPage.MODELS)) }) else null,
                enabled = !controller.modelSwitching,
            )
        } else {
            message.replyQuote?.takeIf { it.isNotBlank() }?.let { quote ->
                Quote(remember(quote) { ChatUiLogic.stripMarkdown(quote) }, bar = MaterialTheme.tones.nod, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (message.shownText.isNotBlank()) {
                val reader = controller.reader.takeIf { controller.reading?.messageId == message.id }
                MarkdownText(message.shownText, controller = controller, reader = reader)
            }
        }
        message.presentation?.let { presentation ->
            PresentationCard(controller, presentation)
            (presentation.body as? PresentationBody.Pass)?.let { PassRow(controller, message, it, options.latestWord) }
        }
        val drawn = ChatUiLogic.drawnArtifactIds(message.presentation)
        Files(controller, message.attachments.filterNot { it.id in drawn })
        message.approval?.let { approval ->
            ApprovalCard(
                message,
                approval,
                busy,
                onAnswer = { controller.answerApproval(message, it, botId) },
                answersEnabled = controller.storedChatsAt == null,
            )
        }
        val choices = message.answerChoices
        if (choices != null) {
            ChoicesCard(
                message = message,
                choices = choices,
                busy = busy,
                begun = controller.begunAnswers[message.id] ?: BegunAnswer(),
                onChange = { controller.begunAnswers[message.id] = it },
                onAnswer = { text, answer -> controller.answerQuestion(message, answer, text, botId) },
                answersEnabled = controller.storedChatsAt == null,
                onDismiss = if (message.canDismiss) ({ controller.dismiss(message) }) else null,
            )
        }
        if (message.canDismiss && message.approval == null && choices == null) {
            Row {
                if (!message.isUnsentDraft) {
                    QuietButton(
                        stringResource(R.string.reply),
                        onClick = { controller.reply(botId, ReplyTarget(message.id, ChatUiLogic.replyQuote(message))) },
                        enabled = controller.storedChatsAt == null || !message.isQuestion,
                        flush = true,
                    )
                }
                QuietButton(
                    text = stringResource(R.string.dismiss_message),
                    onClick = { controller.dismiss(message) },
                    enabled = controller.storedChatsAt == null,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    flush = true,
                )
            }
        }
        if (controller.isHandoff(message)) {
            MainButton(stringResource(R.string.browser_open), onClick = { controller.open(Route.Browser(message.id)) })
        }
        if (options.latestWord) ReadButton(controller, message, message.botId ?: bot?.id)
        Reactions(
            controller = controller,
            message = message,
            botId = message.botId ?: bot?.id,
            enabled = message.takesReaction && controller.storedChatsAt == null,
        )
    }
}

/** Reads the newest answers aloud with one tap. Older ones have it in their menu. */
@Composable
private fun ReadButton(controller: NodController, message: ChatMessage, botId: String?) {
    val codeLabel = stringResource(R.string.aloud_code_block)
    if (remember(message, codeLabel) { SpokenText.of(message, codeLabel) } == null) return
    val on = controller.reading?.messageId == message.id
    BarIcon(
        icon = if (on) R.drawable.ic_stop else R.drawable.ic_volume_up,
        label = stringResource(if (on) R.string.aloud_stop else R.string.aloud_read),
        onClick = { if (on) controller.stopReading() else controller.readAloud(message, botId) },
        modifier = Modifier.offset(x = (-12).dp),
    )
}

private val ChatMessage.isFailure: Boolean
    get() = retryable || streamId.orEmpty().let { id -> failureStreams.any { id.startsWith(it) } }

private val failureStreams = listOf("failure:", "model-failure", "offline-failure")

@Composable
private fun AnswerHead(controller: NodController, bot: Bot?, mood: FaceMood, time: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        ChatFace(controller, bot, mood, 26.dp)
        Text(
            text = time,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A helper's words in Nod's own chat. The name leads to the helper. */
@Composable
private fun SpeakerHead(controller: NodController, message: ChatMessage, mood: FaceMood, time: String) {
    val bot = controller.appState?.bots?.firstOrNull { it.id == message.speakerBotId }
    val name = ClipboardText.mark(bot?.name ?: message.speakerName ?: stringResource(R.string.helper_default))
    Row(
        modifier = if (bot == null) {
            Modifier
        } else {
            Modifier.heightIn(min = 48.dp).clickable(role = Role.Button) { controller.open(Route.Chat(bot.id)) }
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        if (bot != null) ChatFace(controller, bot, mood, 26.dp)
        Text(name, style = MaterialTheme.typography.labelLarge)
        Text(time, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FailureNote(
    text: String,
    onRetry: (() -> Unit)?,
    alternative: ModelAlternative? = null,
    onUseAlternative: (() -> Unit)? = null,
    onOpenModels: (() -> Unit)? = null,
    enabled: Boolean = true,
) {
    val hasActions = onRetry != null || onUseAlternative != null || onOpenModels != null
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = if (hasActions) 4.dp else 12.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            if (hasActions) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                    if (onUseAlternative != null && alternative != null) {
                        QuietButton(
                            text = stringResource(R.string.model_use, alternative.label),
                            onClick = onUseAlternative,
                            enabled = enabled,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                    if (onRetry != null) {
                        QuietButton(
                            text = stringResource(R.string.retry_turn),
                            onClick = onRetry,
                            enabled = enabled,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                    if (onOpenModels != null) {
                        QuietButton(
                            text = stringResource(R.string.model_open),
                            onClick = onOpenModels,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PassRow(controller: NodController, message: ChatMessage, pass: PresentationBody.Pass, latestWord: Boolean) {
    val name = controller.appState?.bots?.firstOrNull { it.id == pass.botId }?.name
        ?: stringResource(R.string.helper_default)
    if (message.passed) {
        Pill(
            text = stringResource(R.string.passed_to, name),
            color = MaterialTheme.tones.goodContainer,
            contentColor = MaterialTheme.tones.onGoodContainer,
        )
    } else if (latestWord) {
        // It starts work, so a page that still moves takes no tap (ACT-12).
        SensitiveControl { guard ->
            MainButton(stringResource(R.string.pass_to, name), onClick = { controller.pass(message) }, guard = guard)
        }
    }
}

@Composable
private fun Files(controller: NodController, attachments: List<Artifact>) {
    for (artifact in attachments) {
        when {
            AttachmentLogic.isDisplayableImage(artifact.mimeType) ->
                ChatPicture(controller, artifact.id, artifact.name, known = artifact)
            AttachmentLogic.fileType(artifact.mimeType) == FileType.AUDIO -> AudioPlayer(controller, artifact)
            else -> FileCard(artifact, onOpen = { controller.open(Route.File(artifact)) })
        }
    }
}

@Composable
private fun OwnItem(controller: NodController, row: ChatRow, onActions: () -> Unit, modifier: Modifier) {
    val message = row.message
    OwnColumn(modifier.padding(top = if (row.first) 14.dp else 4.dp).actions(onActions)) {
        if (message.attachments.isNotEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth(0.84f),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) { Files(controller, message.attachments) }
        }
        if (message.shownText.isNotBlank()) {
            OwnBubble(
                controller = controller,
                text = message.shownText,
                quote = message.replyQuote,
                spoken = message.audioCaption != null,
                last = row.last,
            )
        }
        Reactions(controller, message, message.botId, enabled = false)
        if (row.last && row.time.isNotBlank()) OwnNote(row.time)
    }
}

@Composable
private fun OwnColumn(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(5.dp),
        content = content,
    )
}

@Composable
private fun OwnNote(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        modifier = Modifier.padding(end = 4.dp),
    )
}

@Composable
private fun OwnBubble(
    controller: NodController,
    text: String,
    quote: String?,
    spoken: Boolean,
    last: Boolean,
    modifier: Modifier = Modifier,
) {
    val tones = MaterialTheme.tones
    Surface(
        modifier = modifier.fillMaxWidth(0.84f).wrapContentWidth(Alignment.End),
        shape = if (last) MineBubble else MineBubbleFollowed,
        color = tones.mine,
        contentColor = tones.onMine,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!quote.isNullOrBlank()) Quote(remember(quote) { ChatUiLogic.stripMarkdown(quote) }, bar = tones.nod, color = tones.onMineSoft)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (spoken) {
                    Icon(
                        painter = painterResource(R.drawable.ic_mic),
                        contentDescription = stringResource(R.string.voice_message),
                        tint = tones.onMineSoft,
                        modifier = Modifier.padding(top = 3.dp).size(18.dp),
                    )
                }
                MarkdownText(
                    text = text,
                    color = tones.onMine,
                    linkColor = tones.onMine,
                    codeBackground = Color.Black.copy(alpha = 0.18f),
                    controller = controller,
                )
            }
        }
    }
}

/** The message an answer refers to. */
@Composable
internal fun Quote(text: String, bar: Color, color: Color, modifier: Modifier = Modifier, maxLines: Int = 3) {
    Row(modifier.height(IntrinsicSize.Min)) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(bar, CircleShape))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = color,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 9.dp),
        )
    }
}

@Composable
private fun Reactions(controller: NodController, message: ChatMessage, botId: String?, enabled: Boolean) {
    val counts = remember(message.reactions) { ChatUiLogic.reactionCounts(message.reactions) }
    if (counts.isEmpty()) return
    // Not drawn paler: the chat scrolls all the time, and these are read more often than tapped.
    SensitiveControl(dim = false) { guard ->
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            for (reaction in counts) {
                val colors = MaterialTheme.colorScheme
                val label = if (reaction.count > 1) "${reaction.emoji} ${reaction.count}" else reaction.emoji
                val back = if (reaction.mine) colors.primaryContainer else colors.surfaceContainerHigh
                val front = if (reaction.mine) colors.onPrimaryContainer else colors.onSurface
                if (enabled) {
                    val description = if (reaction.mine) {
                        stringResource(R.string.reaction_remove, reaction.emoji)
                    } else {
                        stringResource(R.string.react_with, reaction.emoji)
                    }
                    Box(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .widthIn(min = 48.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) { guard.tap { controller.react(message, reaction.emoji, botId) } }
                            .semantics {
                                contentDescription = description
                                stateDescription = reaction.count.toString()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Pill(text = label, color = back, contentColor = front)
                    }
                } else {
                    Pill(text = label, color = back, contentColor = front)
                }
            }
        }
    }
}

/** Announces a finished answer to TalkBack once, not on every streamed word. */
@Composable
internal fun FinishedAnswerAnnouncer(messages: List<ChatMessage>, live: List<LiveAnswer>) {
    val stored = messages.lastOrNull { it.isAssistant && !it.isFailure && it.shownText.isNotBlank() }
    val doneLive = live.firstOrNull { it.done && it.text.isNotBlank() }
    val key = doneLive?.id ?: stored?.let { it.streamId ?: it.id }
    val words = doneLive?.text ?: stored?.shownText.orEmpty()
    var heard by rememberSaveable { mutableStateOf(key) }
    // What is there when the chat first has messages is old.
    var loaded by rememberSaveable { mutableStateOf(messages.isNotEmpty()) }
    var announcement by remember { mutableStateOf("") }
    val code = stringResource(R.string.aloud_code_block)
    LaunchedEffect(key, messages.isNotEmpty()) {
        if (!loaded) {
            loaded = messages.isNotEmpty()
            heard = key
            return@LaunchedEffect
        }
        if (key == null || key == heard) return@LaunchedEffect
        heard = key
        announcement = SpokenText.plain(words, code)
    }
    if (announcement.isNotEmpty()) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .semantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = announcement
                },
        )
    }
}

/** A message that Nod has not stored yet. It looks like the others, with a word on its state. */
@Composable
internal fun OutgoingItem(controller: NodController, message: OutgoingMessage) {
    var deleting by remember(message.clientId) { mutableStateOf(false) }
    if (deleting) {
        ConfirmDialog(
            title = stringResource(R.string.recording_delete_title),
            text = stringResource(R.string.recording_delete_text),
            action = stringResource(R.string.files_delete),
            danger = true,
            onConfirm = { controller.discard(message) },
            onClose = { deleting = false },
        )
    }
    OwnColumn(Modifier.padding(top = 14.dp)) {
        if (message.attachments.isNotEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth(0.84f),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) { Files(controller, message.attachments.map { it.artifact }) }
        }
        val spoken = message.recording != null
        val text = message.recording?.let { stringResource(R.string.voice_message_of, Wav.clock(it.millis)) }
            ?: message.displayText?.takeIf { it.isNotBlank() } ?: message.text
        if (text.isNotBlank()) {
            OwnBubble(
                controller = controller,
                text = text,
                quote = message.replyQuote,
                spoken = spoken,
                last = true,
                modifier = Modifier.alpha(if (message.failed) 1f else 0.75f),
            )
        }
        val error = message.error
        if (error == null) {
            OwnNote(stringResource(R.string.sending))
        } else {
            OwnNote(stringResource(R.string.not_sent, error), MaterialTheme.colorScheme.error)
            Row {
                QuietButton(
                    text = stringResource(if (spoken) R.string.files_delete else R.string.edit_message),
                    // The words of a recording exist nowhere else.
                    onClick = { if (spoken) deleting = true else controller.discard(message) },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SensitiveControl { guard ->
                    QuietButton(
                        text = stringResource(if (message.conflict) R.string.send_as_new else R.string.try_again),
                        guard = guard,
                        onClick = { if (message.conflict) controller.resendAsNew(message) else controller.resend(message) },
                    )
                }
            }
        }
    }
}

/** An answer while Nod writes it. */
@Composable
internal fun LiveItem(controller: NodController, answer: LiveAnswer, bot: Bot?, headed: Boolean, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth().padding(top = if (headed) 16.dp else 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (headed) {
            AnswerHead(controller, bot, if (answer.done) FaceMood.IDLE else FaceMood.WORKING, stringResource(R.string.writing))
        }
        MarkdownText(answer.text, controller = controller)
    }
}

/** At the end of the chat while nothing is written yet: the face nods and says what it does. */
@Composable
internal fun WorkingItem(controller: NodController, bot: Bot?, line: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ChatFace(controller, bot, FaceMood.WORKING, 30.dp)
        Text(
            text = line,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}
