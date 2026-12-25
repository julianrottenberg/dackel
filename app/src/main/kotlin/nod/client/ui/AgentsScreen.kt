package nod.client.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.logic.FaceLogic
import nod.client.logic.FaceMood
import nod.client.logic.HelperLogic
import nod.client.logic.HelperLook
import nod.client.logic.HelperProblem
import nod.client.model.Bot
import nod.client.model.ModelsView
import nod.client.ui.components.EmptyPage
import nod.client.ui.components.Face
import nod.client.ui.components.MainButton
import nod.client.ui.components.Panel
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SectionLabel
import nod.client.ui.components.faceColor

/** The owner's helpers: who they are, what they do and which model they think with. */
@Composable
internal fun AgentsScreen(controller: NodController) {
    val helpers = controller.setup.helpers
    LaunchedEffect(Unit) { helpers.models.load() }
    val bots = controller.appState?.bots.orEmpty()
    SetupFrame(controller, stringResource(R.string.agents_title)) { padding ->
        if (bots.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding)) {
                EmptyPage(FaceMood.IDLE, stringResource(R.string.agents_empty_title), stringResource(R.string.agents_empty_text)) {
                    MainButton(stringResource(R.string.agents_new), onClick = { helpers.openHelper(null) })
                }
            }
            return@SetupFrame
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = listSpace(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                MainButton(
                    text = stringResource(R.string.agents_new),
                    onClick = { helpers.openHelper(null) },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                )
            }
            items(bots, key = { it.id }) { bot ->
                AgentRow(controller, bot, helpers.models.data) { helpers.openHelper(bot) }
            }
        }
    }
}

@Composable
private fun AgentRow(controller: NodController, bot: Bot, view: ModelsView?, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Panel(Modifier.clickable(onClick = onOpen), padding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            ChatFace(controller, bot, FaceLogic.moodOf(bot.status), 48.dp)
            Column(Modifier.weight(1f)) {
                Text(bot.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = bot.job.ifBlank { stringResource(R.string.agent_no_job) },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val model = view?.find(bot.model)?.second?.name ?: bot.model?.modelId
                if (model != null) {
                    Text(
                        text = model,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = colors.onSurfaceVariant)
        }
    }
}

/** Making a helper, or changing one. Nothing is sent before Save. */
@Composable
internal fun AgentScreen(controller: NodController) {
    val helpers = controller.setup.helpers
    // The page also draws once more while it slides away, after its form is gone.
    val form = helpers.form
    if (form == null) {
        SetupFrame(controller, "") { }
        return
    }
    val view = helpers.models.data
    // A new helper starts on Nod's own model once the models are known.
    LaunchedEffect(view) {
        if (form.model == null && form.bot == null && view != null) form.model = HelperLogic.startModel(view)
    }
    var picking by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val bot = form.bot
    val title = bot?.name ?: stringResource(R.string.agents_new)
    SetupFrame(controller, title) { padding ->
        SetupColumn(padding) {
            FacePicker(controller, form)
            PlainField(
                value = form.name,
                label = stringResource(R.string.agent_name),
                problem = when (form.problem) {
                    HelperProblem.NAME_EMPTY -> stringResource(R.string.agent_problem_name_empty)
                    HelperProblem.NAME_LONG -> pluralStringResource(R.plurals.agent_problem_name_long, HelperLogic.NAME_LIMIT, HelperLogic.NAME_LIMIT)
                    HelperProblem.NAME_TAKEN -> stringResource(R.string.agent_problem_name_taken, HelperLogic.cleanName(form.name))
                    else -> null
                },
                keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                enabled = !form.saving,
                onChange = {
                    form.name = it
                    form.problem = null
                },
            )
            PlainField(
                value = form.job,
                label = stringResource(R.string.agent_job),
                hint = stringResource(R.string.agent_job_hint),
                problem = if (form.problem == HelperProblem.JOB_LONG) {
                    pluralStringResource(R.plurals.agent_problem_job_long, HelperLogic.JOB_LIMIT, HelperLogic.JOB_LIMIT)
                } else {
                    null
                },
                keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                enabled = !form.saving,
                onChange = {
                    form.job = it
                    form.problem = null
                },
            )
            val long = form.problem == HelperProblem.INSTRUCTIONS_LONG
            OutlinedTextField(
                value = form.instructions,
                onValueChange = {
                    form.instructions = it
                    form.problem = null
                },
                label = { Text(stringResource(R.string.agent_instructions)) },
                supportingText = {
                    Text(
                        if (long) {
                            pluralStringResource(R.plurals.agent_problem_instructions_long, HelperLogic.INSTRUCTIONS_LIMIT, HelperLogic.INSTRUCTIONS_LIMIT)
                        } else {
                            stringResource(R.string.agent_instructions_hint)
                        },
                    )
                },
                isError = long,
                enabled = !form.saving,
                minLines = 4,
                maxLines = 12,
                shape = MaterialTheme.shapes.medium,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth().semantics { contentDataType = ContentDataType.None },
            )
            SectionLabel(stringResource(R.string.agent_model))
            Panel(padding = PaddingValues(vertical = 6.dp)) {
                ModelRow(view, form.model, enabled = !form.saving, failed = helpers.models.error) { picking = true }
                ModelEfforts(view, form.model, enabled = !form.saving) { form.model = it }
                if (view == null && helpers.models.error != null) {
                    QuietButton(
                        text = stringResource(R.string.retry),
                        onClick = helpers.models::refresh,
                        enabled = !helpers.models.loading,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
            if (form.problem == HelperProblem.NO_MODEL) {
                Text(
                    text = stringResource(R.string.agent_problem_no_model),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            form.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            MainButton(
                text = stringResource(if (bot == null) R.string.agent_create else R.string.save),
                onClick = helpers::saveHelper,
                busy = form.saving,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            )
            if (bot != null) {
                QuietButton(
                    text = stringResource(R.string.agent_delete),
                    onClick = { deleting = true },
                    enabled = !form.saving && bot.id !in helpers.leaving,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
            }
        }
    }
    if (picking && view != null) {
        ModelPicker(view, form.model, onClose = { picking = false }) { form.model = it }
    }
    if (deleting && bot != null) {
        ConfirmDialog(
            title = stringResource(R.string.agent_delete_title, bot.name),
            text = stringResource(R.string.agent_delete_text),
            action = stringResource(R.string.delete),
            onConfirm = { helpers.deleteHelper(bot) },
            onClose = { deleting = false },
            danger = true,
        )
    }
}

/** The faces Nod knows, in its colours. An emoji or a picture the helper already has stays on offer. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FacePicker(controller: NodController, form: HelperForm) {
    val drawn = HelperLogic.drawn(form.avatar)
    val kept = form.bot
    val own = kept?.avatar?.takeIf { HelperLogic.drawn(it) == null && it.isNotBlank() }
    val shown = kept?.copy(avatar = form.avatar) ?: previewBot(form.avatar)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        ChatFace(controller, shown, FaceMood.IDLE, 72.dp)
        Text(stringResource(R.string.agent_face), style = MaterialTheme.typography.titleMedium)
    }
    val colors = MaterialTheme.colorScheme
    val character = drawn?.first ?: HelperLogic.characters.first()
    val colour = drawn?.second ?: HelperLogic.colours.first()
    FlowRow(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (kept != null && own != null) {
            FaceChoice(selected = drawn == null, label = stringResource(R.string.agent_face_kept), onSelect = { form.avatar = own }) {
                ChatFace(controller, kept.copy(avatar = own), FaceMood.IDLE, 40.dp)
            }
        }
        for (each in HelperLogic.characters) {
            val avatar = HelperLogic.avatar(each, colour)
            val look = FaceLogic.lookOf(avatar, "") as HelperLook.Drawn
            FaceChoice(selected = drawn != null && each == character, label = characterWord(each), onSelect = { form.avatar = avatar }) {
                Face(look.shape, look.tone, FaceMood.IDLE, 40.dp)
            }
        }
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (each in HelperLogic.colours) {
            val avatar = HelperLogic.avatar(character, each)
            val look = FaceLogic.lookOf(avatar, "") as HelperLook.Drawn
            val selected = drawn != null && each == colour
            val word = colourWord(each)
            Surface(
                shape = CircleShape,
                color = faceColor(look.tone),
                border = if (selected) BorderStroke(3.dp, colors.primary) else BorderStroke(1.dp, colors.outlineVariant),
                modifier = Modifier
                    .size(40.dp)
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { form.avatar = avatar })
                    .semantics { contentDescription = word },
            ) {}
        }
    }
}

@Composable
private fun FaceChoice(selected: Boolean, label: String, onSelect: () -> Unit, face: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (selected) colors.secondaryContainer else colors.surfaceContainerLow,
        border = if (selected) BorderStroke(2.dp, colors.primary) else null,
        modifier = Modifier
            .heightIn(min = 56.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .semantics { contentDescription = label },
    ) {
        Box(Modifier.padding(8.dp), contentAlignment = Alignment.Center) { face() }
    }
}

private fun previewBot(avatar: String) = Bot(
    id = "",
    name = "",
    job = "",
    status = "idle",
    question = "",
    lastMessageText = "",
    lastMessageAt = "",
    avatar = avatar,
)

@Composable
private fun characterWord(character: String): String = when (character) {
    "ball" -> stringResource(R.string.face_ball)
    "drop" -> stringResource(R.string.face_drop)
    "ghost" -> stringResource(R.string.face_ghost)
    "heart" -> stringResource(R.string.face_heart)
    "flower" -> stringResource(R.string.face_flower)
    "crystal" -> stringResource(R.string.face_crystal)
    "cat" -> stringResource(R.string.face_cat)
    "frog" -> stringResource(R.string.face_frog)
    "penguin" -> stringResource(R.string.face_penguin)
    else -> character
}

@Composable
private fun colourWord(colour: String): String = when (colour) {
    "pink" -> stringResource(R.string.colour_pink)
    "tangerine" -> stringResource(R.string.colour_tangerine)
    "butter" -> stringResource(R.string.colour_butter)
    "leaf" -> stringResource(R.string.colour_leaf)
    "mint" -> stringResource(R.string.colour_mint)
    "sky" -> stringResource(R.string.colour_sky)
    "iris" -> stringResource(R.string.colour_iris)
    "ink" -> stringResource(R.string.colour_ink)
    else -> colour
}
