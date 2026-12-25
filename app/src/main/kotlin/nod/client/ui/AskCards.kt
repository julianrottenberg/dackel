package nod.client.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.logic.ApprovalReason
import nod.client.logic.ApprovalStatus
import nod.client.logic.ChatLogic
import nod.client.logic.ChatUiLogic
import nod.client.logic.ClipboardText
import nod.client.logic.QuestionAnswer
import nod.client.model.AnswerChoice
import nod.client.model.AnswerChoices
import nod.client.model.Approval
import nod.client.model.ChatMessage
import nod.client.ui.components.MainButton
import nod.client.ui.components.Panel
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SensitiveControl
import nod.client.ui.theme.tones

/** The sunflower card. Everything on it waits for the owner. */
@Composable
internal fun AskPanel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val tones = MaterialTheme.tones
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = tones.ask,
        contentColor = tones.onAsk,
        border = BorderStroke(1.dp, tones.askEdge),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ApprovalCard(
    message: ChatMessage,
    approval: Approval,
    busy: Boolean,
    onAnswer: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    answersEnabled: Boolean = true,
) {
    val status = ChatUiLogic.approvalStatus(approval)
    if (status != ApprovalStatus.PENDING) {
        SettledApproval(message, approval, status, modifier)
        return
    }
    AskPanel(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = if (approval.app.isBlank()) {
                    stringResource(R.string.approval_needed)
                } else {
                    stringResource(R.string.approval_needed_in, ClipboardText.mark(approval.app))
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.tones.onAskSoft,
            )
            Text(ClipboardText.mark(approval.title), style = MaterialTheme.typography.titleMedium)
        }
        ApprovalReasonLine(approval, MaterialTheme.tones.onAskSoft)
        ApprovalDetails(approval, MaterialTheme.tones.onAskSoft)
        if (!answersEnabled) {
            Text(
                stringResource(R.string.stored_answer_unavailable),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.tones.onAskSoft,
            )
        }
        SensitiveControl { guard ->
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val enabled = answersEnabled && ChatUiLogic.approvalButtonsEnabled(approval, busy)
                MainButton(
                    text = ClipboardText.mark(ChatLogic.approvalLabel(approval, stringResource(R.string.approval_approve))),
                    guard = guard,
                    onClick = { onAnswer(true) },
                    enabled = enabled,
                    busy = busy,
                    colors = if (ChatUiLogic.isDestructive(approval)) {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        )
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                )
                QuietButton(
                    text = ClipboardText.mark(
                        ChatLogic.approvalRefusal(
                            approval,
                            stringResource(R.string.approval_no),
                            stringResource(R.string.cancel),
                        ),
                    ),
                    guard = guard,
                    onClick = { onAnswer(false) },
                    enabled = enabled,
                    color = MaterialTheme.tones.onAsk,
                )
            }
        }
    }
}

/** Why Nod asks first, in the phone's language, with the check's own detail beside it. */
@Composable
private fun ApprovalReasonLine(approval: Approval, soft: Color) {
    val reason = ChatLogic.approvalReason(approval.reason) ?: return
    val word = stringResource(
        when (reason) {
            ApprovalReason.UNREQUESTED -> R.string.approval_reason_unrequested
            ApprovalReason.RULE -> R.string.approval_reason_rule
            ApprovalReason.BACKGROUND -> R.string.approval_reason_background
            ApprovalReason.SCHEDULE -> R.string.approval_reason_schedule
            ApprovalReason.CHECK_FAILED -> R.string.approval_reason_check_failed
            ApprovalReason.ANSWER_REJECTED -> R.string.approval_reason_answer_rejected
        },
    )
    val detail = ChatLogic.trustCheckDetail(approval.trustCheck)
    Text(
        text = if (detail == null) word else "$word (${ClipboardText.mark(detail)})",
        style = MaterialTheme.typography.labelMedium,
        color = soft,
    )
}

/** Nod names the parts of a mail in English. */
@Composable
private fun fieldLabel(label: String): String = when (label) {
    "To" -> stringResource(R.string.field_to)
    "Subject" -> stringResource(R.string.field_subject)
    "Channel" -> stringResource(R.string.field_channel)
    else -> label
}

/** Everything the action will do. The owner decides on it, so nothing is folded away. */
@Composable
private fun ApprovalDetails(approval: Approval, soft: Color) {
    val body = ChatUiLogic.approvalBody(approval)
    if (approval.fields.isEmpty() && body.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (field in approval.fields) {
            Column {
                Text(ClipboardText.mark(fieldLabel(field.label)), style = MaterialTheme.typography.labelSmall, color = soft)
                Text(ClipboardText.mark(field.value), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (body.isNotEmpty()) Text(ClipboardText.mark(body), style = MaterialTheme.typography.bodyMedium)
        if (approval.bodyCut) {
            Text(stringResource(R.string.approval_shortened), style = MaterialTheme.typography.labelSmall, color = soft)
        }
    }
}

@Composable
private fun SettledApproval(message: ChatMessage, approval: Approval, status: ApprovalStatus, modifier: Modifier) {
    var open by rememberSaveable(message.id) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val (word, icon, tint) = when (status) {
        ApprovalStatus.PENDING, ApprovalStatus.WORKING ->
            Triple(R.string.approval_state_working, R.drawable.ic_clock, colors.onSurfaceVariant)
        ApprovalStatus.APPROVED -> Triple(R.string.approval_state_approved, R.drawable.ic_check, MaterialTheme.tones.good)
        ApprovalStatus.DECLINED -> Triple(R.string.approval_state_declined, R.drawable.ic_close, colors.onSurfaceVariant)
        ApprovalStatus.EXPIRED -> Triple(R.string.approval_state_expired, R.drawable.ic_clock, colors.onSurfaceVariant)
        ApprovalStatus.FAILED -> Triple(R.string.approval_state_failed, R.drawable.ic_info, colors.error)
        ApprovalStatus.UNCERTAIN -> Triple(R.string.approval_state_uncertain, R.drawable.ic_info, colors.error)
    }
    val explanation = when (status) {
        ApprovalStatus.FAILED -> approval.failure
        ApprovalStatus.UNCERTAIN -> stringResource(R.string.approval_uncertain_text)
        else -> null
    }
    val hasDetails = approval.fields.isNotEmpty() || approval.body.isNotBlank()
    Surface(
        onClick = { open = !open },
        enabled = hasDetails,
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = colors.surfaceContainerLow,
        contentColor = colors.onSurface,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (status == ApprovalStatus.WORKING) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(ClipboardText.mark(approval.title), style = MaterialTheme.typography.labelLarge)
                    Text(stringResource(word), style = MaterialTheme.typography.labelMedium, color = tint)
                }
                if (hasDetails) {
                    Icon(
                        painter = painterResource(R.drawable.ic_expand_more),
                        contentDescription = stringResource(if (open) R.string.details_hide else R.string.details_show),
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.rotate(if (open) 180f else 0f),
                    )
                }
            }
            if (explanation != null) Text(ClipboardText.mark(explanation), style = MaterialTheme.typography.bodySmall)
            ApprovalReasonLine(approval, colors.onSurfaceVariant)
            if (open) ApprovalDetails(approval, colors.onSurfaceVariant)
        }
    }
}

/** What the owner has ticked and typed on a question, before it is sent. */
data class BegunAnswer(val selected: List<String> = emptyList(), val written: String = "")

/** A question with choices. One choice answers at once, several need the button. */
@Composable
internal fun ChoicesCard(
    message: ChatMessage,
    choices: AnswerChoices,
    busy: Boolean,
    begun: BegunAnswer,
    onChange: (BegunAnswer) -> Unit,
    onAnswer: (String, QuestionAnswer) -> Unit,
    modifier: Modifier = Modifier,
    answersEnabled: Boolean = true,
    onDismiss: (() -> Unit)? = null,
) {
    if (!message.isQuestion) {
        SettledChoices(message, choices, modifier)
        return
    }
    val (selected, written) = begun
    val multiple = choices.multiple
    AskPanel(modifier) {
        if (multiple) {
            Text(
                text = stringResource(R.string.choose_multiple),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.tones.onAskSoft,
            )
        }
        if (!answersEnabled) {
            Text(
                stringResource(R.string.stored_answer_unavailable),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.tones.onAskSoft,
            )
        }
        if (multiple) {
            ChoiceList(choices.options, selected, enabled = answersEnabled && !busy) { choice ->
                onChange(begun.copy(selected = if (choice.id in selected) selected - choice.id else selected + choice.id))
            }
        } else {
            SensitiveControl { guard ->
                ChoiceList(choices.options, selected, enabled = answersEnabled && !busy && guard.ready) { choice ->
                    guard.tap { ChatLogic.questionAnswerValue(listOf(choice), "")?.let { onAnswer(it.first, it.second) } }
                }
            }
        }
        AnswerField(written, enabled = answersEnabled && !busy) { onChange(begun.copy(written = it.take(4_000))) }
        if (multiple || written.isNotBlank()) {
            val picked = if (multiple) choices.options.filter { it.id in selected } else emptyList()
            SensitiveControl { guard ->
                MainButton(
                    text = stringResource(R.string.send_answer),
                    onClick = { ChatLogic.questionAnswerValue(picked, written)?.let { onAnswer(it.first, it.second) } },
                    enabled = answersEnabled && (picked.isNotEmpty() || written.isNotBlank()),
                    busy = busy,
                    guard = guard,
                )
            }
        }
        if (onDismiss != null) {
            QuietButton(
                text = stringResource(R.string.dismiss_message),
                onClick = onDismiss,
                enabled = answersEnabled && !busy,
                color = MaterialTheme.tones.onAskSoft,
                flush = true,
            )
        }
    }
}

@Composable
private fun ChoiceList(options: List<AnswerChoice>, selected: List<String>, enabled: Boolean, onPick: (AnswerChoice) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (choice in options) ChoiceButton(choice, choice.id in selected, enabled) { onPick(choice) }
    }
}

@Composable
internal fun AnswerField(value: String, enabled: Boolean, onChange: (String) -> Unit) {
    val tones = MaterialTheme.tones
    val hint = stringResource(R.string.answer_custom_hint)
    BasicTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.alpha(if (enabled) 1f else 0.5f).semantics { if (value.isEmpty()) contentDescription = hint },
        enabled = enabled,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        maxLines = 4,
        decorationBox = { field ->
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, tones.askEdge),
            ) {
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (value.isEmpty()) {
                        Text(
                            text = hint,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    field()
                }
            }
        },
    )
}

@Composable
private fun ChoiceButton(choice: AnswerChoice, chosen: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).semantics {
            role = Role.Button
            selected = chosen
        },
        shape = MaterialTheme.shapes.medium,
        color = if (chosen) colors.primary else colors.surfaceContainerLow,
        contentColor = if (chosen) colors.onPrimary else colors.onSurface,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(ClipboardText.mark(choice.label, keepEmoji = true), style = MaterialTheme.typography.labelLarge)
                if (choice.description.isNotBlank() && !choice.description.equals(choice.label, ignoreCase = true)) {
                    Text(
                        text = ClipboardText.mark(choice.description, keepEmoji = true),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (chosen) colors.onPrimary.copy(alpha = 0.85f) else colors.onSurfaceVariant,
                    )
                }
            }
            if (chosen) Icon(painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(20.dp))
        }
    }
}

/** An answered question keeps the answer in sight and the other choices out of the way. */
@Composable
private fun SettledChoices(message: ChatMessage, choices: AnswerChoices, modifier: Modifier) {
    val picked = choices.options.filter { it.id in message.answeredChoiceIds }.map { it.label }
    val answer = picked + listOfNotNull(message.answeredText)
    val closed = when {
        answer.isNotEmpty() -> null
        message.interactionStatus == "expired" -> R.string.question_expired
        else -> R.string.question_closed
    }
    Panel(modifier, shape = MaterialTheme.shapes.medium) {
        if (closed != null) {
            Text(
                text = stringResource(closed),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Panel
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(
                painter = painterResource(R.drawable.ic_check),
                contentDescription = null,
                tint = MaterialTheme.tones.good,
                modifier = Modifier.size(22.dp),
            )
            Column {
                Text(
                    text = stringResource(R.string.question_answered),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                for (line in answer) Text(line, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
