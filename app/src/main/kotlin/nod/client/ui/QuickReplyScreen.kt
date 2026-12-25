package nod.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.logic.ClipboardText
import nod.client.logic.QuickAction
import nod.client.notify.QuickReplyModel
import nod.client.notify.QuickReplyModel.Phase
import nod.client.ui.components.MainButton
import nod.client.ui.components.QuietButton

/** The small window a notification's Reply, Approve or Decline opens. Nothing goes out without a tap here (ACT-6). */
@Composable
internal fun QuickReplyScreen(model: QuickReplyModel, onClose: () -> Unit) {
    val request = model.request ?: return
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxSize()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                // A tap on the window itself is not a tap outside it.
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = colors.surfaceContainerLow,
        ) {
            Column(
                Modifier
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val title = when (request.action) {
                        QuickAction.REPLY -> R.string.quick_reply_to
                        QuickAction.APPROVE, QuickAction.DECLINE -> R.string.quick_decide_for
                    }
                    Text(
                        text = if (model.chatName.isEmpty()) "" else stringResource(title, ClipboardText.mark(model.chatName)),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { heading() },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    IconButton(onClick = onClose) {
                        Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.close))
                    }
                }
                Column(Modifier.padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    when (model.phase) {
                        Phase.LOADING, Phase.DONE, Phase.OPEN_CHAT -> Waiting()
                        Phase.UNREACHABLE -> Problem(model.error.orEmpty(), onRetry = model::retryLoad, onOpenChat = model::openChat)
                        Phase.ANSWERED -> Problem(stringResource(R.string.quick_answered), onRetry = null, onOpenChat = model::openChat)
                        Phase.READY, Phase.SENDING -> when (request.action) {
                            QuickAction.REPLY -> ReplyPart(model)
                            QuickAction.APPROVE, QuickAction.DECLINE -> DecidePart(model)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Waiting() {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(stringResource(R.string.quick_connecting), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Problem(text: String, onRetry: (() -> Unit)?, onOpenChat: () -> Unit) {
    Text(text, style = MaterialTheme.typography.bodyMedium)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        QuietButton(stringResource(R.string.quick_open_chat), onClick = onOpenChat)
        if (onRetry != null) MainButton(stringResource(R.string.retry), onClick = onRetry)
    }
}

@Composable
private fun ReplyPart(model: QuickReplyModel) {
    val colors = MaterialTheme.colorScheme
    val sending = model.phase == Phase.SENDING
    model.last?.let { last ->
        Text(
            text = ClipboardText.mark(last.shownText),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 6,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 160.dp)
                .background(colors.surfaceContainerHigh, RoundedCornerShape(16.dp))
                .padding(12.dp),
        )
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    OutlinedTextField(
        value = model.text,
        onValueChange = { model.type(it) },
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focus),
        enabled = !sending,
        placeholder = { Text(stringResource(R.string.quick_reply_hint)) },
        maxLines = 5,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { model.send() }),
    )
    model.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.error) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        QuietButton(stringResource(R.string.quick_open_chat), onClick = model::openChat, enabled = !sending)
        MainButton(
            text = stringResource(if (model.error != null) R.string.retry else R.string.send),
            onClick = model::send,
            enabled = model.text.isNotBlank(),
            busy = sending,
        )
    }
}

@Composable
private fun DecidePart(model: QuickReplyModel) {
    val (message, approval) = model.approval ?: return
    Text(stringResource(R.string.quick_decide_line), style = MaterialTheme.typography.bodyMedium)
    ApprovalCard(message, approval, busy = model.phase == Phase.SENDING, onAnswer = model::decide)
    model.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        QuietButton(stringResource(R.string.quick_open_chat), onClick = model::openChat, enabled = model.phase != Phase.SENDING)
    }
}
