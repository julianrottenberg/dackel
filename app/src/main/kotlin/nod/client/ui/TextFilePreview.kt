package nod.client.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nod.client.R
import nod.client.logic.ClipboardText
import nod.client.logic.TextPreview
import nod.client.markdown.MAX_RENDERED_CHARS
import nod.client.model.Artifact
import nod.client.ui.components.Panel
import nod.client.ui.components.QuietButton

/** The words of a small text file. They are only read into memory. */
@Composable
internal fun TextFilePreview(controller: NodController, artifact: Artifact) {
    var pieces by remember(artifact.id) { mutableStateOf<List<String>?>(null) }
    var unread by remember(artifact.id) { mutableStateOf(false) }
    var failure by remember(artifact.id) { mutableStateOf<String?>(null) }
    var attempt by remember(artifact.id) { mutableIntStateOf(0) }
    var markdown by remember(artifact.id) { mutableStateOf(false) }
    val noPreview = stringResource(R.string.files_no_preview)
    LaunchedEffect(artifact.id, attempt) {
        if (controller.sampleMode) return@LaunchedEffect
        failure = null
        val fetched = controller.library.downloadToMemory(artifact, TextPreview.MAX_BYTES)
        fetched.onFailure { failure = it.message ?: noPreview }
        val bytes = fetched.getOrNull() ?: return@LaunchedEffect
        val read = withContext(Dispatchers.IO) { TextPreview.decode(bytes) }
        // The parser of Markdown marks hidden characters itself.
        // A long one is shown as written, in pieces, so that nothing of it is missing.
        markdown = TextPreview.isMarkdown(artifact.mimeType, artifact.name) && (read?.length ?: 0) <= MAX_RENDERED_CHARS
        pieces = read?.let { if (markdown) listOf(it) else TextPreview.pieces(ClipboardText.mark(it, keepEmoji = true)) }
        unread = read == null
    }
    val shown = pieces
    when {
        failure != null -> Panel {
            Text(failure.orEmpty(), style = MaterialTheme.typography.bodyMedium)
            QuietButton(stringResource(R.string.retry), onClick = { attempt++ }, flush = true)
        }
        unread -> Panel { Text(stringResource(R.string.files_no_preview), style = MaterialTheme.typography.bodyMedium) }
        shown == null -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        else -> Panel {
            SensitiveSelection {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                    items(shown) { piece ->
                        if (markdown) {
                            MarkdownText(piece, style = MaterialTheme.typography.bodyMedium, controller = controller)
                        } else {
                            Text(piece, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                        }
                    }
                }
            }
        }
    }
}
