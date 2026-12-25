package nod.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.logic.ClipboardText
import nod.client.logic.FaceMood
import nod.client.model.ChatMessage
import nod.client.model.NodTask
import nod.client.ui.components.MainButton
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SensitiveControl

/** What a helper asks the owner, read from the helper's chat. Without a [message], [error] says why. */
data class HelperAsk(val message: ChatMessage?, val error: String? = null)

/** A helper works for Nod's chat and needs the owner. The question can be answered here, with the same cards as in the helper's chat. */
@Composable
internal fun HelperAskItem(controller: NodController, task: NodTask) {
    val botId = task.botId ?: return
    val messageId = task.questionMessageId ?: return
    val bot = controller.appState?.bots?.firstOrNull { it.id == botId }
    val name = ClipboardText.mark(bot?.name ?: task.delegatedTo?.ifBlank { null } ?: stringResource(R.string.helper_default))
    val ask = controller.helperAsks[messageId]
    val message = ask?.message
    // Next to the button only a few letters of the title would fit.
    val largeLetters = LocalDensity.current.fontScale > 1.4f
    val openChat = { controller.open(Route.Chat(botId, askId = messageId)) }
    val openBrowser = { controller.open(Route.Browser(messageId)) }
    if (!task.browserHandoff) LaunchedEffect(messageId, task.updatedAt) { controller.loadHelperAsk(botId, messageId) }
    Column(Modifier.fillMaxWidth().padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ChatFace(controller, bot, FaceMood.NEEDS_YOU, 30.dp)
            Text(
                text = stringResource(if (message?.approval != null) R.string.ask_approval else R.string.ask_question, name),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
            )
            if (!task.browserHandoff && !largeLetters) QuietButton(stringResource(R.string.helper_open_chat), onClick = openChat)
        }
        if (!task.browserHandoff && largeLetters) QuietButton(stringResource(R.string.helper_open_chat), onClick = openChat, flush = true)
        val question = message?.shownText?.ifBlank { null } ?: task.question
        if (question.isNotBlank()) MarkdownText(question, controller = controller)
        when {
            task.browserHandoff -> MainButton(stringResource(R.string.browser_open), onClick = openBrowser)
            message != null -> Answers(controller, message, botId)
            ask?.error != null -> Text(ask.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            else -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
    }
}

@Composable
private fun Answers(controller: NodController, message: ChatMessage, botId: String) {
    val busy = message.id in controller.answering
    val begun = controller.begunAnswers[message.id] ?: BegunAnswer()
    val change = { next: BegunAnswer -> controller.begunAnswers[message.id] = next }
    val approval = message.approval
    val choices = message.answerChoices
    when {
        approval != null -> ApprovalCard(message, approval, busy, onAnswer = { controller.answerApproval(message, it, botId) })
        choices != null -> ChoicesCard(
            message = message,
            choices = choices,
            busy = busy,
            begun = begun,
            onChange = change,
            onAnswer = { text, answer -> controller.answerQuestion(message, answer, text, botId) },
            onDismiss = if (message.canDismiss) ({ controller.dismiss(message.copy(botId = botId)) }) else null,
        )
        else -> AskPanel {
            AnswerField(begun.written, enabled = !busy) { change(begun.copy(written = it.take(4_000))) }
            SensitiveControl { guard ->
                MainButton(
                    text = stringResource(R.string.send_answer),
                    onClick = { controller.replyToHelper(message, begun.written, botId) },
                    enabled = begun.written.isNotBlank(),
                    busy = busy,
                    guard = guard,
                )
            }
        }
    }
}
