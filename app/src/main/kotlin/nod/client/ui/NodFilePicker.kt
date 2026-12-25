package nod.client.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import nod.client.R
import nod.client.logic.ArtifactBrowserLogic
import nod.client.logic.ArtifactSort
import nod.client.model.Artifact

/** Picks a file Nod already has, so it need not travel to the phone and back. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NodFilePicker(controller: NodController, onPick: (Artifact) -> Unit, onClose: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var files by remember { mutableStateOf(controller.files) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(query) {
        if (query.isNotBlank()) delay(300)
        controller.library.listArtifacts(query.trim().ifEmpty { null }, null, ArtifactBrowserLogic.serverSort(ArtifactSort.NEWEST)).fold(
            onSuccess = {
                files = it
                error = null
            },
            onFailure = { error = it.message },
        )
    }
    ModalBottomSheet(onDismissRequest = onClose, containerColor = MaterialTheme.colorScheme.background) {
        Column(Modifier.padding(horizontal = 14.dp)) {
            Text(
                text = stringResource(R.string.attach_from_nod),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 8.dp, bottom = 10.dp).semantics { heading() },
            )
            SearchField(query, stringResource(R.string.files_search_hint), onChange = { query = it.take(200) }, leading = { SearchSign() })
            val found = files
            when {
                error != null -> Text(error.orEmpty(), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
                found == null -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                found.isEmpty() -> Text(stringResource(R.string.files_empty), modifier = Modifier.padding(16.dp))
                else -> LazyColumn(Modifier.heightIn(max = 520.dp).padding(top = 6.dp, bottom = 12.dp)) {
                    items(found, key = { it.id }) { file ->
                        FileRow(file) {
                            onClose()
                            onPick(file)
                        }
                    }
                }
            }
        }
    }
}
