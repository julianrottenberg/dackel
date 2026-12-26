package nod.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.logic.FaceMood
import nod.client.logic.HelperLogic
import nod.client.model.ModelChoice
import nod.client.model.ModelConnection
import nod.client.model.ModelSelection
import nod.client.model.ModelsView
import nod.client.model.ScheduleModel
import nod.client.ui.components.EmptyPage
import nod.client.ui.components.MainButton
import nod.client.ui.components.Panel
import nod.client.ui.components.Pill
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SectionLabel
import nod.client.ui.theme.tones
import java.util.Locale

/** The models Nod, its helpers and scheduled work think with, and the providers behind them. */
@Composable
internal fun ModelsScreen(controller: NodController) {
    val helpers = controller.setup.helpers
    LaunchedEffect(Unit) { helpers.models.load() }
    SetupFrame(controller, stringResource(R.string.models_title)) { padding ->
        DeskBody(helpers.models, Modifier.padding(padding)) { view ->
            if (view.connections.isEmpty()) {
                EmptyPage(FaceMood.NEEDS_YOU, stringResource(R.string.models_none_title), stringResource(R.string.models_none_text)) {
                    MainButton(stringResource(R.string.models_add_key), onClick = helpers::openKey)
                    Text(
                        text = stringResource(R.string.models_computer_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            } else {
                SetupColumn(PaddingValues()) { ModelsPage(controller, view) }
            }
        }
    }
}

private enum class Picking { NOD, SCHEDULE, BACKUP }

@Composable
private fun ModelsPage(controller: NodController, view: ModelsView) {
    val helpers = controller.setup.helpers
    val busy = helpers.models.busy
    var picking by remember { mutableStateOf<Picking?>(null) }

    SectionLabel(stringResource(R.string.models_nod))
    Panel(padding = PaddingValues(vertical = 6.dp)) {
        ModelRow(view, view.selection, enabled = "selection" !in busy) { picking = Picking.NOD }
        ModelEfforts(view, view.selection, enabled = "selection" !in busy) { helpers.chooseModel(it) }
        if (view.selectionIssue.isNotBlank()) {
            Text(
                text = view.selectionIssue,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }

    SectionLabel(stringResource(R.string.models_schedule))
    val schedule = view.schedule
    Panel(Modifier.selectableGroup(), padding = PaddingValues(vertical = 6.dp)) {
        val free = "schedule" !in busy
        PickRow(stringResource(R.string.models_schedule_same), modelName(view, view.selection), schedule == ScheduleModel.SameAsNod, free) {
            helpers.chooseSchedule(ScheduleModel.SameAsNod)
        }
        if (view.light != null) {
            PickRow(stringResource(R.string.models_schedule_light), modelName(view, view.light), schedule == ScheduleModel.Light, free) {
                helpers.chooseSchedule(ScheduleModel.Light)
            }
        }
        val own = (schedule as? ScheduleModel.Chosen)?.selection
        PickRow(stringResource(R.string.models_schedule_own), modelName(view, own), own != null, free) { picking = Picking.SCHEDULE }
        if (own != null) {
            ModelEfforts(view, own, enabled = free) { helpers.chooseSchedule(ScheduleModel.Chosen(it)) }
        }
    }

    SectionLabel(stringResource(R.string.models_backups))
    Panel(padding = PaddingValues(vertical = 6.dp)) {
        Text(
            text = stringResource(R.string.models_backups_text, HelperSetup.MAX_BACKUPS),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        val free = "backups" !in busy
        view.backups.forEachIndexed { index, backup ->
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("${index + 1}.", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(end = 12.dp))
                Column(Modifier.weight(1f)) {
                    Text(modelName(view, backup), style = MaterialTheme.typography.titleSmall)
                    providerOf(view, backup)?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                QuietButton(stringResource(R.string.remove), onClick = { helpers.removeBackup(backup) }, enabled = free)
            }
        }
        if (view.backups.size < HelperSetup.MAX_BACKUPS && HelperLogic.choices(view).isNotEmpty()) {
            QuietButton(
                text = stringResource(R.string.models_backup_add),
                onClick = { picking = Picking.BACKUP },
                enabled = free,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }

    SectionLabel(stringResource(R.string.models_providers))
    for (connection in view.connections) ConnectionPanel(controller, connection)
    MainButton(stringResource(R.string.models_add_key), onClick = helpers::openKey, modifier = Modifier.fillMaxWidth())
    NotePanel(stringResource(R.string.models_computer_note))

    when (picking) {
        Picking.NOD -> ModelPicker(view, view.selection, onClose = { picking = null }, ownChat = true) { helpers.chooseModel(it) }
        Picking.SCHEDULE -> ModelPicker(view, (schedule as? ScheduleModel.Chosen)?.selection, onClose = { picking = null }) {
            helpers.chooseSchedule(ScheduleModel.Chosen(it))
        }
        Picking.BACKUP -> ModelPicker(view, null, onClose = { picking = null }, leaveOut = view.backups) { helpers.addBackup(it) }
        null -> Unit
    }
}

@Composable
private fun PickRow(title: String, line: String, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = 60.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (line.isNotBlank()) {
                Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        RadioButton(selected = selected, onClick = null, enabled = enabled)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectionPanel(controller: NodController, connection: ModelConnection) {
    val helpers = controller.setup.helpers
    val colors = MaterialTheme.colorScheme
    val tones = MaterialTheme.tones
    val busy = connection.id in helpers.models.busy
    val name = HelperLogic.providerName(connection.provider, connection.label)
    var removing by remember { mutableStateOf(false) }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                modifier = Modifier.size(44.dp).background(colors.secondaryContainer, MaterialTheme.shapes.small),
                contentAlignment = Alignment.Center,
            ) { Icon(painterResource(R.drawable.ic_model), contentDescription = null, tint = colors.onSecondaryContainer) }
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                Text(
                    text = pluralStringResource(R.plurals.models_count, connection.models.size, connection.models.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            when (connection.status) {
                "connected" -> Pill(stringResource(R.string.models_connected), tones.goodContainer, tones.onGoodContainer)
                "loading" -> Pill(stringResource(R.string.models_loading), colors.surfaceContainerHighest, colors.onSurface)
                else -> Pill(stringResource(R.string.models_reconnect), colors.errorContainer, colors.onErrorContainer)
            }
        }
        val line = when {
            connection.issue.isNotBlank() -> connection.issue
            connection.managed -> stringResource(R.string.models_managed)
            connection.keyEnding.isNotBlank() -> stringResource(R.string.models_key_ending, connection.keyEnding)
            else -> ""
        }
        if (line.isNotBlank()) {
            Text(
                text = line,
                style = MaterialTheme.typography.bodyMedium,
                color = if (connection.issue.isNotBlank()) colors.error else colors.onSurface,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            QuietButton(stringResource(R.string.models_refresh), onClick = { helpers.refresh(connection) }, enabled = !busy, flush = true)
            if (!connection.managed) {
                QuietButton(stringResource(R.string.remove), onClick = { removing = true }, enabled = !busy, color = colors.error)
            }
        }
    }
    if (removing) {
        ConfirmDialog(
            title = stringResource(R.string.models_remove_title, name),
            text = stringResource(R.string.models_remove_text),
            action = stringResource(R.string.remove),
            onConfirm = { helpers.remove(connection) },
            onClose = { removing = false },
            danger = true,
        )
    }
}

// Parts the agent form uses as well

/** The chosen model, or a call to choose one. Tapping it opens [ModelPicker]. */
@Composable
internal fun ModelRow(
    view: ModelsView?,
    selection: ModelSelection?,
    enabled: Boolean,
    failed: String? = null,
    unsetText: String? = null,
    loading: Boolean = true,
    openWithoutView: Boolean = false,
    onOpen: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val found = view?.find(selection)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled && (view != null || openWithoutView), onClick = onOpen)
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = found?.second?.name ?: selection?.modelId ?: unsetText ?: stringResource(R.string.model_choose),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val line = when {
                view == null && failed != null -> failed
                view == null && loading -> stringResource(R.string.model_loading)
                view == null -> ""
                found != null -> HelperLogic.providerName(found.first.provider, found.first.label)
                selection != null -> stringResource(R.string.model_gone)
                else -> ""
            }
            if (line.isNotBlank()) {
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (view == null && failed != null) colors.error else colors.onSurfaceVariant,
                )
            }
        }
        Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = colors.onSurfaceVariant)
    }
}

/** How hard the chosen model thinks, when it lets the owner choose. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModelEfforts(view: ModelsView?, selection: ModelSelection?, enabled: Boolean, onChange: (ModelSelection) -> Unit) {
    val model = view?.find(selection)?.second ?: return
    if (selection == null || model.efforts.size < 2) return
    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp)) {
        Text(
            text = stringResource(R.string.model_effort),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (effort in model.efforts) {
                FilterChip(
                    selected = selection.effort == effort,
                    onClick = { if (selection.effort != effort) onChange(selection.copy(effort = effort)) },
                    label = { Text(effortWord(effort)) },
                    enabled = enabled,
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
    }
}

/**
 * Every connected model, by provider, with a search and a chip for each provider, since one provider alone
 * can offer hundreds. Choosing one keeps the effort when the new model has it.
 */
@Composable
internal fun ModelPicker(
    view: ModelsView,
    chosen: ModelSelection?,
    onClose: () -> Unit,
    leaveOut: List<ModelSelection> = emptyList(),
    asUsual: String? = null,
    onAsUsual: (() -> Unit)? = null,
    ownChat: Boolean = false,
    onPick: (ModelSelection) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var provider by remember { mutableStateOf<String?>(null) }
    val offered = remember(view, ownChat, leaveOut) {
        HelperLogic.choices(view, ownChat)
            .map { (connection, models) ->
                connection to models.filter { model -> leaveOut.none { it.connectionId == connection.id && it.modelId == model.id } }
            }
            .filter { it.second.isNotEmpty() }
    }
    // A provider that went away while the sheet is open must not keep hiding the others.
    val only = provider.takeIf { id -> offered.any { it.first.id == id } }
    val found = remember(offered, query, only) { HelperLogic.findModels(offered, query, only) }
    val list = rememberLazyListState()
    LaunchedEffect(query, only) { list.scrollToItem(0) }
    SearchSheet(
        title = stringResource(R.string.model_choose),
        hint = stringResource(R.string.model_search),
        query = query,
        onQuery = { query = it },
        onClose = onClose,
        list = list,
        filters = {
            if (offered.size > 1) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TypeChip(stringResource(R.string.files_filter_all), only == null) { provider = null }
                    for ((connection, _) in offered) {
                        TypeChip(HelperLogic.providerName(connection.provider, connection.label), only == connection.id) {
                            provider = connection.id.takeIf { it != only }
                        }
                    }
                }
            }
        },
    ) {
        if (asUsual != null && onAsUsual != null && query.isBlank() && only == null) {
            item(key = "usual") {
                SheetChoice(asUsual, "", chosen == null) {
                    onAsUsual()
                    onClose()
                }
            }
        }
        if (offered.isEmpty()) {
            val none = if (HelperLogic.choices(view, ownChat).isEmpty()) R.string.model_none_connected else R.string.model_none_left
            item { SheetText { Text(stringResource(none), style = MaterialTheme.typography.bodyMedium) } }
        } else if (found.isEmpty()) {
            item {
                SheetText {
                    Text(stringResource(R.string.choice_none), style = MaterialTheme.typography.bodyMedium)
                    if (only != null) {
                        QuietButton(stringResource(R.string.model_search_everywhere), onClick = { provider = null }, flush = true)
                    }
                }
            }
        }
        for ((connection, models) in found) {
            stickyHeader {
                Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)) {
                    SectionLabel(HelperLogic.providerName(connection.provider, connection.label), Modifier.padding(start = 8.dp))
                }
            }
            items(models) { model ->
                val selected = chosen?.connectionId == connection.id && chosen.modelId == model.id
                SheetChoice(model.name, modelFacts(model), selected) {
                    onPick(ModelSelection(connection.id, model.id, HelperLogic.effortFor(model, chosen?.effort)))
                    onClose()
                }
            }
        }
    }
}

/** A long list to choose one entry from. The search stays in view, and the sheet keeps its height while the list gets shorter. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchSheet(
    title: String,
    hint: String,
    query: String,
    onQuery: (String) -> Unit,
    onClose: () -> Unit,
    list: LazyListState = rememberLazyListState(),
    filters: @Composable () -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.fillMaxHeight(0.92f).padding(horizontal = 12.dp).imePadding()) {
            SheetText {
                Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                SearchField(query, hint, onChange = { onQuery(it.take(200)) }, leading = { SearchSign() })
                filters()
            }
            LazyColumn(Modifier.weight(1f).selectableGroup(), state = list, contentPadding = PaddingValues(bottom = 20.dp), content = content)
        }
    }
}

@Composable
private fun SheetChoice(title: String, line: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = 60.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (line.isNotBlank()) {
                Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        RadioButton(selected = selected, onClick = null)
    }
}

@Composable
private fun modelFacts(model: ModelChoice): String {
    val facts = mutableListOf<String>()
    if (model.contextWindow > 0) facts += stringResource(R.string.model_context, shortNumber(model.contextWindow))
    if (model.audio) facts += stringResource(R.string.model_audio, model.textModelName)
    if (model.images) facts += stringResource(R.string.model_images)
    when {
        model.free -> facts += stringResource(R.string.model_free)
        model.variable -> facts += stringResource(R.string.model_variable)
        model.price != null -> facts += stringResource(R.string.model_price, dollars(model.price.input), dollars(model.price.output))
    }
    return facts.joinToString(", ")
}

private fun shortNumber(tokens: Int): String = when {
    tokens >= 1_000_000 && tokens % 1_000_000 == 0 -> "${tokens / 1_000_000}M"
    tokens >= 1_000_000 -> String.format(Locale.ROOT, "%.1fM", tokens / 1_000_000.0)
    tokens >= 1_000 -> "${tokens / 1_000}K"
    else -> tokens.toString()
}

private fun dollars(value: Double): String =
    if (value == Math.floor(value)) value.toLong().toString() else String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')

private fun modelName(view: ModelsView, selection: ModelSelection?): String =
    view.find(selection)?.second?.name ?: selection?.modelId.orEmpty()

private fun providerOf(view: ModelsView, selection: ModelSelection): String? =
    view.find(selection)?.first?.let { HelperLogic.providerName(it.provider, it.label) }

@Composable
internal fun effortWord(effort: String): String = when (effort) {
    "off" -> stringResource(R.string.effort_off)
    "minimal" -> stringResource(R.string.effort_minimal)
    "low" -> stringResource(R.string.effort_low)
    "medium" -> stringResource(R.string.effort_medium)
    "high" -> stringResource(R.string.effort_high)
    "xhigh" -> stringResource(R.string.effort_xhigh)
    "max" -> stringResource(R.string.effort_max)
    else -> effort
}

/** An Anthropic key can belong to several workspaces. Nod then asks which one, or for its id when it cannot list them. */
@Composable
private fun WorkspaceChoice(form: ModelKeyForm, enabled: Boolean) {
    if (form.workspaces.isNotEmpty()) {
        SectionLabel(stringResource(R.string.model_workspace))
        Panel(Modifier.selectableGroup(), padding = PaddingValues(vertical = 6.dp)) {
            Text(
                text = stringResource(R.string.model_workspace_text),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            for (each in form.workspaces) PickRow(each.name, "", form.workspace == each.id, enabled) { form.workspace = each.id }
        }
    } else if (form.asksWorkspaceId) {
        PlainField(
            value = form.workspace,
            label = stringResource(R.string.model_workspace_id),
            hint = stringResource(R.string.model_workspace_id_hint),
            enabled = enabled,
        ) { form.workspace = it.take(HelperLogic.WORKSPACE_LIMIT) }
    }
}

/** A key for a provider that needs nothing else. The page is never in a screenshot, and the key goes when it closes. */
@Composable
internal fun ModelKeyScreen(controller: NodController) {
    val helpers = controller.setup.helpers
    // The page also draws once more while it slides away, after the key is gone.
    val form = helpers.keyForm
    if (form == null) {
        SetupFrame(controller, stringResource(R.string.models_add_key)) { }
        return
    }
    var choosing by remember { mutableStateOf(false) }
    val busy = "key" in helpers.models.busy
    SetupFrame(controller, stringResource(R.string.models_add_key)) { padding ->
        SetupColumn(padding) {
            Text(stringResource(R.string.model_key_text), style = MaterialTheme.typography.bodyMedium)
            Panel(padding = PaddingValues(vertical = 6.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !busy) { choosing = true }
                        .heightIn(min = 64.dp)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.model_key_provider),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = form.provider?.let { HelperLogic.providerName(it, "") } ?: stringResource(R.string.model_key_choose),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                    Icon(painterResource(R.drawable.ic_expand_more), contentDescription = null)
                }
            }
            val keyProblem = when {
                form.key.isEmpty() || HelperLogic.keyFits(form.key) -> null
                HelperLogic.keyTooLong(form.key) -> stringResource(R.string.model_key_long)
                else -> stringResource(R.string.model_key_short)
            }
            SecretField(
                value = form.key,
                label = stringResource(R.string.model_key_field),
                hint = stringResource(R.string.model_key_hint),
                problem = form.error ?: keyProblem,
                onChange = {
                    form.key = it
                    form.error = null
                    form.forgetWorkspace()
                },
            )
            WorkspaceChoice(form, enabled = !busy)
            MainButton(
                text = stringResource(R.string.models_add_key),
                onClick = helpers::saveKey,
                enabled = form.ready,
                busy = busy,
                modifier = Modifier.fillMaxWidth(),
            )
            NotePanel(stringResource(R.string.models_computer_note))
        }
    }
    if (choosing) {
        var query by remember { mutableStateOf("") }
        val found = HelperLogic.findProviders(query)
        SearchSheet(
            title = stringResource(R.string.model_key_choose),
            hint = stringResource(R.string.model_key_search),
            query = query,
            onQuery = { query = it },
            onClose = { choosing = false },
        ) {
            if (found.isEmpty()) {
                item { SheetText { Text(stringResource(R.string.choice_none), style = MaterialTheme.typography.bodyMedium) } }
            }
            items(found, key = { it.first }) { (id, name) ->
                SheetChoice(name, "", form.provider == id) {
                    form.provider = id
                    form.error = null
                    form.forgetWorkspace()
                    choosing = false
                }
            }
        }
    }
}
