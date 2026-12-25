package nod.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import nod.client.R
import nod.client.logic.ClipboardText
import nod.client.model.ChatMessage
import nod.client.model.ModelAlternative
import nod.client.net.chooseModel
import nod.client.ui.components.QuietButton

/** Chooses the other model Nod offers, waits until Nod has it, then retries the failed answer. */
internal fun useModelAndRetry(controller: NodController, alternative: ModelAlternative, message: ChatMessage?, botId: String?) {
    if (controller.sampleMode) {
        controller.appState = controller.appState?.copy(modelAlternative = null, modelIssue = null)
        if (message != null) controller.retryTurn(message, botId)
        return
    }
    if (controller.modelSwitching) return
    controller.modelSwitching = true
    controller.viewModelScope.launch {
        val outcome = controller.guarded { controller.runningApi().chooseModel(alternative.selection) }
        outcome.fold(
            onSuccess = { view ->
                controller.setup.helpers.models.data = view
                controller.appState = controller.appState?.copy(modelAlternative = null)
                if (message != null) controller.retryTurn(message, botId)
            },
            onFailure = { controller.notice = controller.friendly(it) },
        )
        controller.refreshNow()
    }.invokeOnCompletion { controller.modelSwitching = false }
}

/** Shown above the composer while Nod has no model or reports a problem with it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModelIssueBar(controller: NodController, botId: String?) {
    val state = controller.appState ?: return
    if (controller.storedChatsAt != null) return
    val issue = state.modelIssue
    val text = when {
        issue != null -> stringResource(R.string.model_issue_title) + " " + ClipboardText.mark(issue.reason)
        !state.llmReady -> stringResource(R.string.model_missing)
        else -> return
    }
    val alternative = state.modelAlternative
    // Tried again only when nothing came after it.
    val failed = controller.messagesOf(botId)?.messages?.lastOrNull()?.takeIf { it.isAssistant && it.retryable }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
    ) {
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp)) {
            Text(text, style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (alternative != null) {
                    QuietButton(
                        text = stringResource(R.string.model_use, alternative.label),
                        onClick = { useModelAndRetry(controller, alternative, failed, botId) },
                        enabled = !controller.modelSwitching,
                        flush = true,
                    )
                }
                QuietButton(
                    text = stringResource(R.string.model_open),
                    onClick = { controller.open(Route.Setup(SetupPage.MODELS)) },
                    flush = true,
                )
            }
        }
    }
}
