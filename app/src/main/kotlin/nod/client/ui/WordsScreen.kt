package nod.client.ui

import android.content.Context
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.logic.ClipboardText

/** One message by itself, to mark and copy a part of it. In the chat a long press opens the menu. */
@Composable
internal fun WordsScreen(controller: NodController, route: Route.Words) {
    val message = controller.messageWith(route.messageId)
    SetupFrame(controller, stringResource(R.string.select_text)) { padding ->
        if (message == null) {
            NothingFound()
            return@SetupFrame
        }
        SetupColumn(padding) {
            NotePanel(stringResource(R.string.select_text_hint))
            SensitiveSelection(Modifier.padding(horizontal = 4.dp, vertical = 8.dp)) {
                if (message.isAssistant) {
                    MarkdownText(message.shownText, controller = controller)
                } else {
                    Text(message.shownText, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

/** Text of Nod's that can be marked and copied in parts. */
@Composable
internal fun SensitiveSelection(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val system = LocalClipboard.current
    val clipboard = remember(system, context) { SensitiveClipboard(system, context) }
    CompositionLocalProvider(LocalClipboard provides clipboard) { SelectionContainer(modifier, content) }
}

/** What is copied from a message is marked as sensitive here too (APP-5). */
internal class SensitiveClipboard(private val system: Clipboard, private val context: Context) : Clipboard by system {
    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        val clip = clipEntry?.clipData
        val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(context).toString() else ""
        if (text.isEmpty()) system.setClipEntry(clipEntry) else copySensitiveText(context, "message", ClipboardText.unmark(text))
    }
}
