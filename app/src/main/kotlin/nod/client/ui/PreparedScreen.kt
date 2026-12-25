package nod.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.logic.ClipboardText
import nod.client.logic.Moments
import nod.client.model.PreparedWork
import nod.client.ui.components.Panel
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SectionLabel

/** What Nod got ready by itself: the result, what the owner should check, and where it comes from. */
@Composable
internal fun PreparedScreen(controller: NodController, id: String) {
    val page = controller.setup.prepared
    LaunchedEffect(id) { page.load(id) }
    SetupFrame(controller, stringResource(R.string.prepared_title)) { padding ->
        DeskBody(page.desk, Modifier.padding(padding), onRefresh = page.desk::refresh) { work ->
            SetupColumn(PaddingValues()) { Prepared(work) }
        }
    }
}

@Composable
private fun Prepared(work: PreparedWork) {
    val ask = LocalLinkAsker.current
    Text(work.title, style = MaterialTheme.typography.titleLarge)
    if (work.updatedAt.isNotBlank()) Quiet(stringResource(R.string.prepared_updated, Moments.full(work.updatedAt, dayWords())))
    when (work.state) {
        "resolved" -> Quiet(stringResource(R.string.prepared_resolved))
        "dismissed" -> Quiet(stringResource(R.string.prepared_dismissed))
    }
    // Shown as written, as Nod's own page does.
    Panel { SensitiveSelection { Text(ClipboardText.mark(work.draft, keepEmoji = true), style = MaterialTheme.typography.bodyMedium) } }
    if (work.unknowns.isNotEmpty()) {
        SectionLabel(stringResource(R.string.prepared_check))
        Panel {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (unknown in work.unknowns) Text("• $unknown", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    if (work.sources.isNotEmpty()) {
        SectionLabel(stringResource(R.string.prepared_sources))
        for (source in work.sources) {
            if (source.url.startsWith("https://")) {
                QuietButton(source.label, flush = true, onClick = { ask(source.url) })
            } else {
                Text(source.label, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun Quiet(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
