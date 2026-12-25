package nod.client.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import nod.client.R
import nod.client.logic.DayWords
import nod.client.logic.FaceMood
import nod.client.logic.MemoryLogic
import nod.client.logic.Moments
import nod.client.model.ArchivedNote
import nod.client.model.ArchivedSkill
import nod.client.model.Memory
import nod.client.model.MemoryArea
import nod.client.model.MemoryNote
import nod.client.model.MemorySkill
import nod.client.model.SkillVersion
import nod.client.ui.components.BarIcon
import nod.client.ui.components.EmptyPage
import nod.client.ui.components.MainButton
import nod.client.ui.components.Panel
import nod.client.ui.components.Pill
import nod.client.ui.components.PillTabs
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SectionLabel
import nod.client.ui.components.sideSpace
import nod.client.ui.theme.tones

private enum class MemoryTab(@StringRes val label: Int) {
    NOTES(R.string.memory_notes),
    SKILLS(R.string.memory_skills),
    ARCHIVE(R.string.memory_archive),
}

/** What is open in the sheet at the bottom. */
private sealed interface Opened {
    data class Note(val note: MemoryNote) : Opened
    data class Skill(val skill: MemorySkill) : Opened
    data class OldNote(val note: ArchivedNote) : Opened
    data class OldSkill(val skill: ArchivedSkill) : Opened
    data object Options : Opened
}

@StringRes
internal fun areaName(area: MemoryArea): Int = when (area) {
    MemoryArea.ABOUT -> R.string.area_about
    MemoryArea.PREFERENCES -> R.string.area_preferences
    MemoryArea.PEOPLE -> R.string.area_people
    MemoryArea.ROUTINES -> R.string.area_routines
    MemoryArea.LESSONS -> R.string.area_lessons
}

/** Everything Nod remembers, for reading, correcting and forgetting. */
@Composable
internal fun MemoryScreen(controller: NodController) {
    val setup = controller.setup
    var tab by rememberSaveable { mutableStateOf(MemoryTab.NOTES) }
    var opened by remember { mutableStateOf<Opened?>(null) }
    LaunchedEffect(Unit) { setup.memory.load() }
    SetupFrame(
        controller = controller,
        title = stringResource(R.string.memory_title),
        actions = {
            BarIcon(R.drawable.ic_tune, stringResource(R.string.memory_options), onClick = { opened = Opened.Options })
            BarIcon(R.drawable.ic_add, stringResource(R.string.memory_add), onClick = { setup.openNote(null) })
        },
    ) { padding ->
        DeskBody(setup.memory, Modifier.padding(padding)) { memory ->
            Column(Modifier.padding(horizontal = sideSpace(14.dp)), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SearchField(
                    value = setup.memoryQuery,
                    hint = stringResource(R.string.memory_search),
                    onChange = { setup.memoryQuery = it },
                    leading = { SearchSign() },
                )
                PillTabs(MemoryTab.entries.map { stringResource(it.label) }, tab.ordinal, Modifier.padding(bottom = 6.dp)) {
                    tab = MemoryTab.entries[it]
                }
            }
            when (tab) {
                MemoryTab.NOTES -> Notes(controller, memory) { opened = Opened.Note(it) }
                MemoryTab.SKILLS -> Skills(setup.memoryQuery, memory) { opened = Opened.Skill(it) }
                MemoryTab.ARCHIVE -> Archive(setup.memoryQuery, memory) { opened = it }
            }
        }
    }
    when (val shown = opened) {
        null -> Unit
        Opened.Options -> OptionsSheet(setup) { opened = null }
        is Opened.Note -> NoteSheet(setup, shown.note) { opened = null }
        is Opened.Skill -> SkillSheet(setup, shown.skill) { opened = null }
        is Opened.OldNote -> OldSheet(
            text = shown.note.text,
            line = oldLine(shown.note.reason, shown.note.archived),
            onRestore = { setup.restore(shown.note) },
            onForget = { setup.forget(shown.note) },
            onClose = { opened = null },
        )
        is Opened.OldSkill -> OldSheet(
            text = listOf(MemoryLogic.skillTitle(shown.skill.name), shown.skill.description).filter { it.isNotBlank() }.joinToString("\n"),
            line = oldLine("", shown.skill.archived),
            onRestore = { setup.restore(shown.skill) },
            onForget = { setup.forget(shown.skill) },
            onClose = { opened = null },
        )
    }
}

@Composable
private fun EntryList(content: LazyListScope.() -> Unit) = LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = listSpace(),
    verticalArrangement = Arrangement.spacedBy(8.dp),
    content = content,
)

@Composable
private fun Notes(controller: NodController, memory: Memory, onOpen: (MemoryNote) -> Unit) {
    val setup = controller.setup
    val found = remember(memory.notes, setup.memoryQuery) {
        memory.notes.filter { MemoryLogic.matches(it, setup.memoryQuery) }.groupBy { it.area }
    }
    if (memory.notes.isEmpty()) {
        EmptyPage(FaceMood.IDLE, stringResource(R.string.memory_empty_title), stringResource(R.string.memory_empty_text)) {
            MainButton(stringResource(R.string.memory_add), onClick = { setup.openNote(null) })
        }
        return
    }
    if (found.isEmpty()) {
        NothingFound()
        return
    }
    val words = dayWords()
    EntryList {
        if (!memory.saving) {
            item(key = "saving") {
                NotePanel(stringResource(R.string.memory_saving_off)) {
                    QuietButton(stringResource(R.string.turn_on), onClick = { setup.setSaving(true) })
                }
            }
        }
        for (area in MemoryArea.entries) {
            val notes = found[area] ?: continue
            item(key = area.wire) { SectionLabel(stringResource(areaName(area))) }
            items(notes, key = { it.path }) { note ->
                NoteCard(
                    note = note,
                    words = words,
                    busy = note.path in setup.memory.busy,
                    onOpen = { onOpen(note) },
                    onConfirm = { setup.confirm(note) },
                )
            }
        }
    }
}

@Composable
internal fun NothingFound() =
    EmptyPage(FaceMood.ASLEEP, stringResource(R.string.nothing_found_title), stringResource(R.string.nothing_found_text))

@Composable
private fun NoteCard(note: MemoryNote, words: DayWords, busy: Boolean, onOpen: () -> Unit, onConfirm: () -> Unit) {
    val tones = MaterialTheme.tones
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onOpen,
        shape = MaterialTheme.shapes.large,
        color = if (note.unsure) tones.ask else colors.surfaceContainerLow,
        contentColor = if (note.unsure) tones.onAsk else colors.onSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = if (note.unsure) 4.dp else 14.dp)) {
            Text(note.text, style = MaterialTheme.typography.bodyMedium, maxLines = 6, overflow = TextOverflow.Ellipsis)
            val soft = if (note.unsure) tones.onAskSoft else colors.onSurfaceVariant
            if (note.unsure) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.memory_unsure),
                        style = MaterialTheme.typography.labelMedium,
                        color = soft,
                        modifier = Modifier.weight(1f),
                    )
                    QuietButton(stringResource(R.string.memory_confirm), onClick = onConfirm, enabled = !busy, color = tones.onAsk)
                }
            } else {
                Text(
                    text = noteLine(note, words),
                    style = MaterialTheme.typography.labelSmall,
                    color = soft,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun noteLine(note: MemoryNote, words: DayWords): String {
    val updated = Moments.short(note.updated, words)
    val until = dayText(note.expires)
    return listOf(
        if (note.fromMail) stringResource(R.string.memory_from_mail) else "",
        updated,
        if (until.isNotBlank()) stringResource(R.string.memory_until, until) else "",
    ).filter { it.isNotBlank() }.joinToString(", ").replaceFirstChar { it.titlecase() }
}

private fun dayText(day: String): String =
    runCatching { LocalDate.parse(day.take(10)).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)) }.getOrDefault("")

@Composable
private fun Skills(query: String, memory: Memory, onOpen: (MemorySkill) -> Unit) {
    if (memory.skills.isEmpty() && memory.addedSkills.isEmpty()) {
        EmptyPage(FaceMood.IDLE, stringResource(R.string.skills_empty_title), stringResource(R.string.skills_empty_text))
        return
    }
    val learned = memory.skills.filter { MemoryLogic.matches(it, query) }
    val added = memory.addedSkills.filter { MemoryLogic.matches(it, query) }
    if (learned.isEmpty() && added.isEmpty()) {
        NothingFound()
        return
    }
    EntryList {
        if (learned.isNotEmpty()) item(key = "learned") { SectionLabel(stringResource(R.string.skills_learned)) }
        items(learned, key = { "learned:" + it.name }) { SkillCard(it) { onOpen(it) } }
        if (added.isNotEmpty()) item(key = "added") { SectionLabel(stringResource(R.string.skills_added)) }
        items(added, key = { "added:" + it.name }) { SkillCard(it) { onOpen(it) } }
    }
}

@Composable
private fun SkillCard(skill: MemorySkill, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    EntryCard(onOpen) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(MemoryLogic.skillTitle(skill.name), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (!skill.inUse) Pill(stringResource(R.string.skill_needs_look), MaterialTheme.tones.ask, MaterialTheme.tones.onAsk)
        }
        if (skill.description.isNotBlank()) {
            Text(
                text = skill.description,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** A white card that opens something. */
@Composable
internal fun EntryCard(onOpen: () -> Unit, content: @Composable () -> Unit) {
    Surface(
        onClick = onOpen,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth(),
    ) { Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) { content() } }
}

@Composable
private fun Archive(query: String, memory: Memory, onOpen: (Opened) -> Unit) {
    if (memory.archive.isEmpty() && memory.skillArchive.isEmpty()) {
        EmptyPage(FaceMood.ASLEEP, stringResource(R.string.archive_empty_title), stringResource(R.string.archive_empty_text))
        return
    }
    val notes = memory.archive.filter { MemoryLogic.matches(it.text, query) }
    val skills = memory.skillArchive.filter { MemoryLogic.matches(MemoryLogic.skillTitle(it.name) + " " + it.description, query) }
    if (notes.isEmpty() && skills.isEmpty()) {
        NothingFound()
        return
    }
    EntryList {
        items(notes, key = { "note:" + it.path + it.archived }) { note ->
            OldCard(note.text, oldLine(note.reason, note.archived)) { onOpen(Opened.OldNote(note)) }
        }
        items(skills, key = { "skill:" + it.name + it.archived }) { skill ->
            OldCard(MemoryLogic.skillTitle(skill.name), oldLine("", skill.archived)) { onOpen(Opened.OldSkill(skill)) }
        }
    }
}

@Composable
private fun OldCard(text: String, line: String, onOpen: () -> Unit) = EntryCard(onOpen) {
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    Text(text, style = MaterialTheme.typography.bodyMedium, color = soft, maxLines = 4, overflow = TextOverflow.Ellipsis)
    Text(line, style = MaterialTheme.typography.labelSmall, color = soft, modifier = Modifier.padding(top = 6.dp))
}

/** Why it is in the archive, and since when. */
@Composable
private fun oldLine(reason: String, archived: String): String {
    val why = when (reason) {
        "superseded", "contradicted" -> R.string.archived_replaced
        "merged" -> R.string.archived_merged
        "duplicate" -> R.string.archived_duplicate
        "expired" -> R.string.archived_expired
        "stale", "obsolete" -> R.string.archived_stale
        else -> R.string.archived_by_you
    }
    val since = Moments.short(archived, dayWords())
    return listOf(if (reason.isBlank()) "" else stringResource(why), since).filter { it.isNotBlank() }.joinToString(", ")
}

// Sheets

@Composable
private fun OptionsSheet(setup: NodSetup, onClose: () -> Unit) {
    val memory = setup.memory.data
    EntrySheet(onClose) {
        Text(
            text = stringResource(R.string.memory_options),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(start = 16.dp, bottom = 6.dp).semantics { heading() },
        )
        SwitchRow(
            icon = R.drawable.ic_memory,
            title = stringResource(R.string.memory_saving),
            line = stringResource(R.string.memory_saving_text),
            on = memory?.saving == true,
            onChange = setup::setSaving,
        )
        SwitchRow(
            icon = R.drawable.ic_shield,
            title = stringResource(R.string.memory_sensitive),
            line = stringResource(R.string.memory_sensitive_text),
            on = memory?.sensitive == true,
            onChange = setup::setSensitive,
        )
    }
}

@Composable
private fun NoteSheet(setup: NodSetup, note: MemoryNote, onClose: () -> Unit) {
    var forgetting by remember { mutableStateOf(false) }
    val words = dayWords()
    EntrySheet(onClose) {
        SheetText {
            Text(note.text, style = MaterialTheme.typography.bodyLarge)
            val line = noteLine(note, words)
            if (line.isNotBlank()) Soft(line)
            if (note.sources.isNotEmpty()) {
                Text(stringResource(R.string.memory_sources), style = MaterialTheme.typography.titleSmall)
                for (source in note.sources.take(MAX_SOURCES)) {
                    Panel(color = MaterialTheme.colorScheme.surfaceContainerHigh, padding = PaddingValues(14.dp)) {
                        Text(source.quote.ifBlank { source.text }, style = MaterialTheme.typography.bodyMedium)
                        Soft(Moments.full(source.at, words))
                    }
                }
            }
        }
        if (note.unsure) {
            MenuLine(R.drawable.ic_check, stringResource(R.string.memory_confirm)) {
                onClose()
                setup.confirm(note)
            }
        }
        MenuLine(R.drawable.ic_edit, stringResource(R.string.edit)) {
            onClose()
            setup.openNote(note)
        }
        MenuLine(R.drawable.ic_archive, stringResource(R.string.memory_archive_note)) {
            onClose()
            setup.archive(note)
        }
        MenuLine(R.drawable.ic_delete, stringResource(R.string.forget)) { forgetting = true }
    }
    if (forgetting) {
        ForgetDialog(onClose = { forgetting = false }) {
            onClose()
            setup.forget(note)
        }
    }
}

@Composable
private fun Soft(text: String) {
    if (text.isNotBlank()) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ForgetDialog(onClose: () -> Unit, onForget: () -> Unit) = ConfirmDialog(
    title = stringResource(R.string.forget_title),
    text = stringResource(R.string.forget_text),
    action = stringResource(R.string.forget),
    onConfirm = onForget,
    onClose = onClose,
    danger = true,
)

@Composable
private fun SkillSheet(setup: NodSetup, skill: MemorySkill, onClose: () -> Unit) {
    var removing by remember { mutableStateOf(false) }
    var older by remember { mutableStateOf<SkillVersion?>(null) }
    val words = dayWords()
    val past = older
    if (past != null) {
        OldVersion(skill, past, words, onBack = { older = null }) {
            onClose()
            setup.restore(skill, past.version)
        }
        return
    }
    val waiting = skill.source != null && !skill.inUse && skill.hash.isNotBlank()
    EntrySheet(onClose) {
        SheetText {
            Text(
                text = MemoryLogic.skillTitle(skill.name),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            if (skill.description.isNotBlank()) Text(skill.description, style = MaterialTheme.typography.bodyMedium)
            if (!skill.source.isNullOrBlank()) Soft(stringResource(R.string.skill_from, skill.source))
            if (waiting) Text(stringResource(R.string.skill_changed_outside), style = MaterialTheme.typography.bodyMedium)
            if (skill.body.isNotBlank()) {
                Panel(color = MaterialTheme.colorScheme.surfaceContainerHigh, padding = PaddingValues(14.dp)) {
                    MarkdownText(skill.body, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        if (waiting) {
            MenuLine(R.drawable.ic_check, stringResource(R.string.skill_use)) {
                onClose()
                setup.confirm(skill)
            }
        }
        if (skill.source == null) {
            MenuLine(R.drawable.ic_edit, stringResource(R.string.edit)) {
                onClose()
                setup.edit(skill)
            }
            for (version in skill.history.asReversed()) {
                val line = stringResource(R.string.skill_version, version.version, Moments.short(version.updated, words))
                MenuLine(R.drawable.ic_undo, line) { older = version }
            }
        }
        MenuLine(R.drawable.ic_delete, stringResource(if (skill.source == null) R.string.forget else R.string.remove)) { removing = true }
    }
    if (removing) {
        ForgetDialog(onClose = { removing = false }) {
            onClose()
            setup.forget(skill)
        }
    }
}

/** An older version, to read before it comes back. */
@Composable
private fun OldVersion(skill: MemorySkill, version: SkillVersion, words: DayWords, onBack: () -> Unit, onRestore: () -> Unit) {
    EntrySheet(onBack) {
        SheetText {
            Text(
                text = MemoryLogic.skillTitle(skill.name),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            Soft(stringResource(R.string.skill_version, version.version, Moments.short(version.updated, words)))
            if (version.description.isNotBlank()) Text(version.description, style = MaterialTheme.typography.bodyMedium)
            Panel(color = MaterialTheme.colorScheme.surfaceContainerHigh, padding = PaddingValues(14.dp)) {
                MarkdownText(version.body, style = MaterialTheme.typography.bodyMedium)
            }
        }
        MenuLine(R.drawable.ic_undo, stringResource(R.string.skill_restore_version), onRestore)
        MenuLine(R.drawable.ic_arrow_back, stringResource(R.string.back), onBack)
    }
}

/** Changing the steps Nod wrote down for itself. */
@Composable
internal fun SkillScreen(controller: NodController) {
    val setup = controller.setup
    val form = setup.skillForm
    SetupFrame(controller, stringResource(R.string.skill_edit)) { padding ->
        if (form == null) return@SetupFrame
        val longLine = form.description.trim().length > MemoryLogic.MAX_SKILL_LINE
        val longBody = form.body.trim().length > MemoryLogic.MAX_SKILL
        SetupColumn(padding) {
            Text(MemoryLogic.skillTitle(form.skill.name), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 4.dp))
            PlainField(
                value = form.description,
                label = stringResource(R.string.skill_when),
                problem = if (longLine) stringResource(R.string.memory_too_long, MemoryLogic.MAX_SKILL_LINE) else null,
                onChange = { form.description = it.replace('\n', ' ') },
            )
            OutlinedTextField(
                value = form.body,
                onValueChange = { form.body = it },
                label = { Text(stringResource(R.string.skill_steps)) },
                supportingText = if (!longBody) null else ({ Text(stringResource(R.string.memory_too_long, MemoryLogic.MAX_SKILL)) }),
                isError = longBody,
                minLines = 8,
                shape = MaterialTheme.shapes.medium,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth(),
            )
            Soft(stringResource(R.string.skill_edit_hint))
            form.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            MainButton(
                text = stringResource(R.string.save),
                onClick = setup::saveSkill,
                enabled = form.changed && form.description.isNotBlank() && form.body.isNotBlank() && !longLine && !longBody,
                busy = ("skill:" + form.skill.name) in setup.memory.busy,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun OldSheet(text: String, line: String, onRestore: () -> Unit, onForget: () -> Unit, onClose: () -> Unit) {
    var forgetting by remember { mutableStateOf(false) }
    EntrySheet(onClose) {
        SheetText {
            Text(text, style = MaterialTheme.typography.bodyLarge)
            Soft(line)
        }
        MenuLine(R.drawable.ic_undo, stringResource(R.string.memory_restore)) {
            onClose()
            onRestore()
        }
        MenuLine(R.drawable.ic_delete, stringResource(R.string.forget)) { forgetting = true }
    }
    if (forgetting) {
        ForgetDialog(onClose = { forgetting = false }) {
            onClose()
            onForget()
        }
    }
}

/** Writing a note, or changing one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NoteScreen(controller: NodController) {
    val setup = controller.setup
    val form = setup.noteForm
    val title = if (form?.note == null) R.string.memory_add else R.string.memory_edit
    SetupFrame(controller, stringResource(title)) { padding ->
        if (form == null) return@SetupFrame
        SetupColumn(padding) {
            if (form.note == null) {
                SectionLabel(stringResource(R.string.memory_area))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (area in MemoryArea.entries) {
                        FilterChip(
                            selected = form.area == area,
                            onClick = { form.area = area },
                            label = { Text(stringResource(areaName(area))) },
                            shape = MaterialTheme.shapes.small,
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
            }
            val long = form.text.trim().length > MemoryLogic.MAX_NOTE
            OutlinedTextField(
                value = form.text,
                onValueChange = { form.text = it },
                label = { Text(stringResource(R.string.memory_text)) },
                placeholder = { Text(stringResource(R.string.memory_text_hint)) },
                supportingText = if (!long) null else ({ Text(stringResource(R.string.memory_too_long, MemoryLogic.MAX_NOTE)) }),
                isError = long,
                minLines = 5,
                shape = MaterialTheme.shapes.medium,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth(),
            )
            form.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            MainButton(
                text = stringResource(R.string.save),
                onClick = setup::saveNote,
                enabled = form.text.isNotBlank() && !long,
                busy = "note" in setup.memory.busy,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private const val MAX_SOURCES = 5
