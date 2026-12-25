package nod.client.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.logic.AttachmentLogic
import nod.client.logic.ClipboardText
import nod.client.logic.ShareLogic
import nod.client.logic.FaceMood
import nod.client.ui.components.Panel
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SectionLabel
import nod.client.ui.components.EmptyPage

/** What another app shared, and the chats it can go to (APP-3). Nothing is sent from here. */
@Composable
internal fun ShareScreen(controller: NodController) {
    val sharing = controller.sharing
    SetupFrame(controller, stringResource(R.string.share_title)) { padding ->
        val items = sharing.items
        if (items == null) {
            EmptyPage(FaceMood.ASLEEP, stringResource(R.string.share_gone_title), stringResource(R.string.share_gone_text))
            return@SetupFrame
        }
        SetupColumn(padding) {
            Text(
                text = items.from?.let { stringResource(R.string.share_from, ClipboardText.mark(it)) }
                    ?: stringResource(R.string.share_from_unknown),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 4.dp),
            )
            items.fromPackage?.takeIf { it != items.from }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (items.leftOut > 0) NotePanel(stringResource(R.string.share_left_out))
            if (items.textCut) NotePanel(stringResource(R.string.share_text_cut))
            if (items.codeDropped) NotePanel(stringResource(R.string.share_code))
            if (items.text.isNotEmpty()) {
                SectionLabel(stringResource(R.string.share_text_label))
                OutlinedTextField(
                    value = sharing.text,
                    onValueChange = { sharing.text = it.take(ShareLogic.MAX_TEXT) },
                    modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp),
                    textStyle = MaterialTheme.typography.bodyMedium,
                )
            }
            if (items.files.isNotEmpty()) {
                SectionLabel(stringResource(R.string.share_files_label))
                Panel(padding = PaddingValues(vertical = 6.dp)) {
                    for (file in items.files) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                painterResource(fileIcon(AttachmentLogic.fileType(file.mimeType))),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    ClipboardText.mark(file.name),
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.MiddleEllipsis,
                                )
                                Text(
                                    AttachmentLogic.formatSize(file.size),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            NotePanel(stringResource(R.string.share_warning))
            SectionLabel(stringResource(R.string.share_pick_chat))
            Panel(padding = PaddingValues(vertical = 6.dp)) {
                ChatChoice(stringResource(R.string.chat_title_nod), R.drawable.ic_chats) { sharing.into(null) }
                for (bot in controller.appState?.bots.orEmpty()) {
                    ChatChoice(ClipboardText.mark(bot.name.ifBlank { stringResource(R.string.quick_helper) }), R.drawable.ic_agents) {
                        sharing.into(bot.id)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                QuietButton(stringResource(R.string.share_cancel), onClick = sharing::cancel)
            }
        }
    }
}

@Composable
private fun ChatChoice(name: String, icon: Int, onPick: () -> Unit) {
    RowFrame(
        icon = icon,
        title = name,
        line = "",
        modifier = Modifier.clickable(role = Role.Button, onClick = onPick),
    ) {
        Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
