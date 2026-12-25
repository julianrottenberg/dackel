package nod.client.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.first
import nod.client.R
import nod.client.logic.FaceMood
import nod.client.logic.VaultLogic
import nod.client.model.VaultEntry
import nod.client.ui.components.BarIcon
import nod.client.ui.components.EmptyPage
import nod.client.ui.components.MainButton
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SectionLabel

/** The vault opens with a finger, a face or the screen lock, and locks again when the owner leaves. */
@Composable
private fun VaultDoor(controller: NodController, content: @Composable () -> Unit) {
    val setup = controller.setup
    if (setup.vaultOpen) {
        content()
        return
    }
    val check = rememberOwnerCheck()
    val title = stringResource(R.string.vault_unlock_title)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val ask = { check.ask(title) { setup.unlockVault() } }
    // Once by itself when the page opens or the owner comes back. After a "no" there is the button.
    LaunchedEffect(check) {
        if (controller.sampleMode) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
            if (!setup.vaultOpen) ask()
        }
    }
    if (check.isPossible() || controller.sampleMode) {
        EmptyPage(FaceMood.ASLEEP, stringResource(R.string.vault_locked_title), stringResource(R.string.vault_locked_text)) {
            MainButton(stringResource(R.string.vault_unlock), onClick = ask)
        }
    } else {
        EmptyPage(FaceMood.NEEDS_YOU, stringResource(R.string.vault_no_lock_title), stringResource(R.string.vault_no_lock_text))
    }
}

/** The logins and cards Nod fills in. Which ones there are, never what is secret about them. */
@Composable
internal fun VaultScreen(controller: NodController) {
    val setup = controller.setup
    var opened by remember { mutableStateOf<VaultEntry?>(null) }
    SetupFrame(
        controller = controller,
        title = stringResource(R.string.vault_title),
        actions = { if (setup.vaultOpen) AddEntryMenu(setup) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            VaultDoor(controller) {
                LaunchedEffect(Unit) { setup.vault.load() }
                DeskBody(setup.vault) { entries -> Entries(setup, entries) { opened = it } }
                opened?.let { entry -> VaultSheet(setup, entry) { opened = null } }
            }
        }
    }
}

@Composable
private fun AddEntryMenu(setup: NodSetup) {
    var open by remember { mutableStateOf(false) }
    Box {
        BarIcon(R.drawable.ic_add, stringResource(R.string.vault_add), onClick = { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = MaterialTheme.shapes.medium) {
            MenuLine(R.drawable.ic_key, stringResource(R.string.vault_login)) {
                open = false
                setup.openVaultEntry(null, card = false)
            }
            MenuLine(R.drawable.ic_card, stringResource(R.string.vault_card)) {
                open = false
                setup.openVaultEntry(null, card = true)
            }
        }
    }
}

@Composable
private fun Entries(setup: NodSetup, entries: List<VaultEntry>, onOpen: (VaultEntry) -> Unit) {
    if (entries.isEmpty()) {
        EmptyPage(FaceMood.IDLE, stringResource(R.string.vault_empty_title), stringResource(R.string.vault_empty_text)) {
            MainButton(stringResource(R.string.vault_add_login), onClick = { setup.openVaultEntry(null, card = false) })
            QuietButton(stringResource(R.string.vault_add_card), onClick = { setup.openVaultEntry(null, card = true) })
        }
        return
    }
    val logins = entries.filterIsInstance<VaultEntry.Login>()
    val cards = entries.filterIsInstance<VaultEntry.Card>()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = listSpace(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "note") { NotePanel(stringResource(R.string.vault_note)) }
        if (logins.isNotEmpty()) item(key = "logins") { SectionLabel(stringResource(R.string.vault_logins)) }
        items(logins, key = { it.id }) { login ->
            VaultRow(R.drawable.ic_key, login.label, loginLine(login), busy = login.id in setup.vault.busy) { onOpen(login) }
        }
        if (cards.isNotEmpty()) item(key = "cards") { SectionLabel(stringResource(R.string.vault_cards)) }
        items(cards, key = { it.id }) { card ->
            VaultRow(R.drawable.ic_card, card.label, cardLine(card), busy = card.id in setup.vault.busy) { onOpen(card) }
        }
    }
}

private fun hostOf(origin: String): String = origin.substringAfter("://").removePrefix("www.")

@Composable
private fun loginLine(login: VaultEntry.Login): String =
    if (login.unreadable) {
        stringResource(R.string.vault_unreadable)
    } else {
        listOf(login.username, hostOf(login.origin)).filter { it.isNotBlank() && it != login.label }.joinToString(", ")
    }

@Composable
private fun cardLine(card: VaultEntry.Card): String = listOf(
    listOf(card.brand, card.last4).filter { it.isNotBlank() }.joinToString(" … "),
    stringResource(R.string.vault_valid_until, VaultLogic.expiryText(card.month, card.year)),
).filter { it.isNotBlank() }.joinToString(", ").replaceFirstChar { it.titlecase() }

@Composable
private fun VaultRow(@DrawableRes icon: Int, title: String, line: String, busy: Boolean, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    EntryCard(onOpen = { if (!busy) onOpen() }) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier.size(40.dp).background(colors.secondaryContainer, MaterialTheme.shapes.small),
                contentAlignment = Alignment.Center,
            ) { Icon(painterResource(icon), contentDescription = null, tint = colors.onSecondaryContainer) }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (line.isNotBlank()) {
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun VaultSheet(setup: NodSetup, entry: VaultEntry, onClose: () -> Unit) {
    val context = LocalContext.current
    var deleting by remember { mutableStateOf(false) }
    val unreadable = (entry as? VaultEntry.Login)?.unreadable == true
    LaunchedEffect(entry.id) { if (!unreadable && entry.id !in setup.vaultDetails) setup.readDetails(entry) }
    val details = setup.vaultDetails[entry.id]
    EntrySheet(onClose) {
        SheetText {
            Text(entry.label, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            when (entry) {
                is VaultEntry.Login -> {
                    Fact(stringResource(R.string.vault_website), hostOf(entry.origin))
                    Fact(stringResource(R.string.vault_username), details?.username ?: entry.username)
                    if (details != null) {
                        Fact(stringResource(R.string.vault_password), stringResource(if (details.hasPassword) R.string.vault_saved else R.string.vault_not_saved))
                        Fact(stringResource(R.string.vault_codes), stringResource(if (details.hasAuthenticator) R.string.vault_saved else R.string.vault_not_saved))
                    }
                    if (unreadable) Text(stringResource(R.string.vault_unreadable), color = MaterialTheme.colorScheme.error)
                }
                is VaultEntry.Card -> {
                    Fact(stringResource(R.string.vault_card), cardLine(entry))
                    Fact(stringResource(R.string.vault_holder), details?.cardholder.orEmpty())
                }
            }
        }
        val username = details?.username.orEmpty()
        if (username.isNotBlank()) {
            MenuLine(R.drawable.ic_copy, stringResource(R.string.vault_copy_username)) {
                onClose()
                copySensitiveText(context, "username", username)
            }
        }
        if (!unreadable) {
            MenuLine(R.drawable.ic_edit, stringResource(R.string.edit)) {
                onClose()
                setup.openVaultEntry(entry, card = entry is VaultEntry.Card)
            }
        }
        MenuLine(R.drawable.ic_delete, stringResource(R.string.delete)) { deleting = true }
    }
    if (deleting) {
        ConfirmDialog(
            title = stringResource(R.string.vault_delete_title, entry.label),
            text = stringResource(R.string.vault_delete_text),
            action = stringResource(R.string.delete),
            onConfirm = {
                onClose()
                setup.deleteVaultEntry(entry)
            },
            onClose = { deleting = false },
            danger = true,
        )
    }
}

/** A new login or card, or new details for one Nod already has. */
@Composable
internal fun VaultEntryScreen(controller: NodController) {
    val setup = controller.setup
    val form = setup.vaultForm
    val title = when {
        form?.entry != null -> R.string.edit
        form?.card == true -> R.string.vault_add_card
        else -> R.string.vault_add_login
    }
    SetupFrame(controller, stringResource(title)) { padding ->
        if (form == null) return@SetupFrame
        Box(Modifier.fillMaxSize().padding(padding)) {
            VaultDoor(controller) {
                SetupColumn(PaddingValues()) {
                    if (form.wiped) NotePanel(stringResource(R.string.vault_wiped))
                    if (form.card) CardFields(form) else LoginFields(form)
                    form.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
                    MainButton(
                        text = stringResource(R.string.save),
                        onClick = setup::saveVaultEntry,
                        enabled = form.entry == null || form.details != null || controller.sampleMode,
                        busy = "entry" in setup.vault.busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

private val plainWords = KeyboardOptions(
    capitalization = KeyboardCapitalization.None,
    autoCorrectEnabled = false,
    imeAction = ImeAction.Next,
)

@Composable
private fun LoginFields(form: VaultForm) {
    val entry = form.entry as? VaultEntry.Login
    if (entry == null) {
        PlainField(
            value = form.website,
            label = stringResource(R.string.vault_website),
            hint = stringResource(R.string.vault_website_hint),
            problem = if (form.problem == VaultField.WEBSITE) stringResource(R.string.vault_website_wrong) else null,
            keyboard = plainWords.copy(keyboardType = KeyboardType.Uri),
        ) { form.website = it }
    } else {
        Fact(stringResource(R.string.vault_website), hostOf(entry.origin))
    }
    PlainField(
        value = form.username,
        label = stringResource(R.string.vault_username),
        problem = if (form.problem == VaultField.LOGIN) stringResource(R.string.vault_login_empty) else null,
        keyboard = plainWords.copy(keyboardType = KeyboardType.Email),
    ) { form.username = it }
    SecretField(
        value = form.password,
        label = stringResource(R.string.vault_password),
        hint = if (form.details?.hasPassword == true) stringResource(R.string.vault_keep) else "",
        problem = null,
        exact = true,
        onChange = {
            form.password = it
            form.typedAgain()
        },
    )
    SecretField(
        value = form.authenticator,
        label = stringResource(R.string.vault_codes_key),
        hint = stringResource(if (form.details?.hasAuthenticator == true) R.string.vault_keep else R.string.vault_codes_hint),
        problem = null,
        exact = true,
        onChange = {
            form.authenticator = it
            form.typedAgain()
        },
    )
    if (form.details?.hasAuthenticator == true && form.authenticator.isBlank()) {
        Row(
            modifier = Modifier.fillMaxWidth().toggleable(form.dropAuthenticator, role = Role.Checkbox) { form.dropAuthenticator = it }.heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Checkbox(checked = form.dropAuthenticator, onCheckedChange = null)
            Text(stringResource(R.string.vault_codes_drop), style = MaterialTheme.typography.bodyMedium)
        }
    }
    LabelField(form)
}

@Composable
private fun CardFields(form: VaultForm) {
    SecretField(
        value = form.number,
        label = stringResource(R.string.vault_number),
        hint = (form.entry as? VaultEntry.Card)?.let { stringResource(R.string.vault_keep_number, it.last4) }.orEmpty(),
        problem = if (form.problem == VaultField.NUMBER) stringResource(R.string.vault_number_wrong) else null,
        onChange = {
            form.number = it
            form.typedAgain()
        },
    )
    PlainField(
        value = form.expiry,
        label = stringResource(R.string.vault_expiry),
        hint = stringResource(R.string.vault_expiry_hint),
        problem = if (form.problem == VaultField.EXPIRY) stringResource(R.string.vault_expiry_wrong) else null,
        keyboard = plainWords,
    ) { form.expiry = it }
    PlainField(
        value = form.holder,
        label = stringResource(R.string.vault_holder),
        problem = if (form.problem == VaultField.HOLDER) stringResource(R.string.vault_holder_empty) else null,
        keyboard = plainWords.copy(capitalization = KeyboardCapitalization.Words),
    ) { form.holder = it }
    LabelField(form)
}

@Composable
private fun LabelField(form: VaultForm) = PlainField(
    value = form.label,
    label = stringResource(R.string.vault_label),
    hint = stringResource(R.string.vault_label_hint),
    keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
) { form.label = it }
