package nod.client.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.logic.Zones

/** A row with the zone, and a list to search behind it. */
@Composable
internal fun ZoneRow(value: String, enabled: Boolean, problem: String? = null, onClear: (() -> Unit)? = null, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    PickRow(stringResource(R.string.schedule_zone), value, enabled, problem) { open = true }
    if (!open) return
    var query by remember { mutableStateOf("") }
    val found = remember(query) { Zones.matching(query) }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.zone_pick)) },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.zone_search)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(Modifier.fillMaxWidth().height(320.dp)) {
                    if (onClear != null && query.isBlank()) {
                        item(key = "none") {
                            Choice(stringResource(R.string.nod_zone_unset)) {
                                open = false
                                onClear()
                            }
                        }
                    }
                    items(found, key = { it }) { zone ->
                        Choice(zone) {
                            open = false
                            onPick(zone)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Choice(text: String, onClick: () -> Unit) = Text(
    text = text,
    style = MaterialTheme.typography.bodyLarge,
    modifier = Modifier
        .fillMaxWidth()
        .clickable(onClick = onClick)
        .heightIn(min = 48.dp)
        .wrapContentHeight()
        .padding(horizontal = 4.dp),
)
