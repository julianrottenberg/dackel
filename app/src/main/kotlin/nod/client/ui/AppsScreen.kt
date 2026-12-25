package nod.client.ui

import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import nod.client.R
import nod.client.logic.FaceMood
import nod.client.logic.LinkLogic
import nod.client.logic.MemoryLogic
import nod.client.logic.SignInStep
import nod.client.model.AppConnection
import nod.client.model.AppSetup
import nod.client.ui.components.EmptyPage
import nod.client.ui.components.MainButton
import nod.client.ui.components.Panel
import nod.client.ui.components.Pill
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SectionLabel
import nod.client.ui.components.sideSpace
import nod.client.ui.theme.tones

/** The apps Nod can use: the accounts it has, then everything else it knows. */
@Composable
internal fun AppsScreen(controller: NodController) {
    val setup = controller.setup
    var opened by remember { mutableStateOf<AppConnection?>(null) }
    LaunchedEffect(Unit) {
        launch { setup.apps.load() }
        launch { setup.catalog.load() }
    }
    SetupFrame(controller, stringResource(R.string.apps_title)) { padding ->
        DeskBody(
            desk = setup.apps,
            modifier = Modifier.padding(padding),
            onRefresh = {
                setup.apps.refresh()
                setup.catalog.refresh()
            },
        ) { apps ->
            SearchField(
                value = setup.appQuery,
                hint = stringResource(R.string.apps_search),
                onChange = { setup.appQuery = it },
                modifier = Modifier.padding(horizontal = sideSpace(14.dp), vertical = 4.dp),
                leading = { SearchSign() },
            )
            AppList(controller, apps) { opened = it }
        }
    }
    opened?.let { app -> AccountSheet(controller, app) { opened = null } }
}

/** One account of an app. Without an id it is only an offer. */
private val AppConnection.isAccount: Boolean get() = connectionId != null

@Composable
private fun AppList(controller: NodController, apps: List<AppConnection>, onOpen: (AppConnection) -> Unit) {
    val setup = controller.setup
    val query = setup.appQuery
    val catalog = setup.catalog.data
    val accounts = remember(apps, query) {
        apps.filter { it.isAccount && MemoryLogic.matches(it.name + " " + it.accountName + " " + it.accountEmail, query) }
            .distinctBy { it.connectionId }
    }
    val offers = remember(apps, catalog, query) {
        val have = apps.filter { it.isAccount }.mapTo(HashSet()) { it.slug }
        (apps.filterNot { it.isAccount } + catalog.orEmpty())
            .distinctBy { it.slug }
            .filter { it.slug !in have && MemoryLogic.matches(it.name + " " + it.description, query) }
    }
    val open = setup.signIn?.takeIf { it.away }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = listSpace(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (open != null) {
            item(key = "open") {
                Panel(color = MaterialTheme.tones.ask, contentColor = MaterialTheme.tones.onAsk) {
                    Text(stringResource(R.string.sign_in_open, open.name), style = MaterialTheme.typography.titleSmall)
                    QuietButton(
                        text = stringResource(R.string.sign_in_continue),
                        onClick = setup::continueSignIn,
                        color = MaterialTheme.tones.onAsk,
                        flush = true,
                    )
                }
            }
        }
        if (accounts.isNotEmpty()) {
            item(key = "connected") { SectionLabel(stringResource(R.string.apps_connected)) }
            items(accounts, key = { "account:" + it.connectionId }) { app ->
                AppCard(controller, app, listOf(app.accountName, app.accountEmail).filter { it.isNotBlank() }.distinct().joinToString(", ")) {
                    onOpen(app)
                }
            }
        }
        if (offers.isNotEmpty()) {
            item(key = "more") { SectionLabel(stringResource(R.string.apps_more)) }
            items(offers, key = { "offer:" + it.slug }) { app -> AppCard(controller, app, app.description) { setup.connect(app) } }
        }
        if (accounts.isEmpty() && offers.isEmpty() && catalog != null) {
            item(key = "nothing") {
                Text(
                    text = stringResource(R.string.nothing_found_title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(32.dp),
                )
            }
        }
        if (catalog == null) {
            item(key = "waiting") {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    val error = setup.catalog.error
                    if (error != null) {
                        Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    } else if (!controller.sampleMode) {
                        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                    }
                }
            }
        }
        if (query.isBlank()) {
            item(key = "finish") {
                NotePanel(stringResource(R.string.sign_in_from_chat), Modifier.padding(top = 8.dp)) {
                    QuietButton(stringResource(R.string.sign_in_finish), onClick = setup::finishOther)
                }
            }
        }
    }
}

@Composable
private fun AppCard(controller: NodController, app: AppConnection, line: String, onOpen: () -> Unit) {
    val tones = MaterialTheme.tones
    val colors = MaterialTheme.colorScheme
    val busy = app.connectionId != null && app.connectionId in controller.setup.apps.busy
    EntryCard(onOpen = { if (!busy) onOpen() }) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            AppSign(controller, app.name, app.logo, 44.dp)
            Column(Modifier.weight(1f)) {
                Text(app.name, style = MaterialTheme.typography.titleSmall)
                if (line.isNotBlank()) {
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (app.isAccount && (app.disconnectPending || busy || app.needsSignIn)) {
                    val leaving = app.disconnectPending || busy
                    Pill(
                        text = stringResource(if (leaving) R.string.apps_disconnecting else R.string.apps_sign_in_again),
                        color = if (leaving) colors.surfaceContainerHighest else tones.nod,
                        contentColor = if (leaving) colors.onSurface else tones.nodInk,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
            Icon(
                painter = painterResource(if (app.isAccount) R.drawable.ic_chevron_right else R.drawable.ic_add),
                contentDescription = null,
                tint = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AccountSheet(controller: NodController, app: AppConnection, onClose: () -> Unit) {
    val setup = controller.setup
    var leaving by remember { mutableStateOf(false) }
    EntrySheet(onClose) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            AppSign(controller, app.name, app.logo, 52.dp, MaterialTheme.shapes.medium)
            Column(Modifier.weight(1f)) {
                Text(app.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                val account = listOf(app.accountName, app.accountEmail).filter { it.isNotBlank() }.distinct().joinToString(", ")
                if (account.isNotBlank()) {
                    Text(account, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (app.canReconnect && app.needsSignIn) {
            MenuLine(R.drawable.ic_refresh, stringResource(R.string.apps_sign_in_again)) {
                onClose()
                setup.connect(app)
            }
        }
        MenuLine(R.drawable.ic_add, stringResource(R.string.apps_another)) {
            onClose()
            setup.connect(app, another = true)
        }
        MenuLine(R.drawable.ic_close, stringResource(R.string.disconnect)) { leaving = true }
    }
    if (leaving) {
        ConfirmDialog(
            title = stringResource(R.string.apps_disconnect_title, app.name),
            text = stringResource(R.string.apps_disconnect_text),
            action = stringResource(R.string.disconnect),
            onConfirm = {
                onClose()
                setup.disconnect(app)
            },
            onClose = { leaving = false },
            danger = true,
        )
    }
}

// Signing in

/** One sign-in from start to end. The password is typed at the service itself, in the phone's browser. */
@Composable
internal fun AppSignInScreen(controller: NodController) {
    val form = controller.setup.signIn
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(form) {
        if (form != null) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { controller.setup.watchSignIn(form) }
    }
    SetupFrame(controller, form?.name.orEmpty().ifBlank { stringResource(R.string.sign_in_finish) }) { padding ->
        if (form == null) return@SetupFrame
        val outcome = form.outcome
        if (outcome != null) {
            Ended(controller, form, outcome, Modifier.padding(padding))
        } else {
            SetupColumn(padding) { Steps(controller, form) }
        }
    }
}

@Composable
private fun Ended(controller: NodController, form: AppSignInForm, outcome: SignInOutcome, modifier: Modifier) {
    val name = form.name.ifBlank { stringResource(R.string.sign_in_the_app) }
    if (outcome == SignInOutcome.CONNECTED) {
        EmptyPage(FaceMood.IDLE, stringResource(R.string.sign_in_done, name), stringResource(R.string.sign_in_done_text), modifier) {
            MainButton(stringResource(R.string.done), onClick = controller::back)
        }
        return
    }
    val title = when (outcome) {
        SignInOutcome.CANCELLED -> R.string.sign_in_cancelled
        SignInOutcome.EXPIRED -> R.string.sign_in_expired
        else -> R.string.sign_in_failed
    }
    EmptyPage(FaceMood.FAILED, stringResource(title), form.error.orEmpty(), modifier) {
        MainButton(stringResource(R.string.retry), onClick = controller.setup::retrySignIn)
        QuietButton(stringResource(R.string.back), onClick = controller::back)
    }
}

@Composable
private fun ColumnScope.Steps(controller: NodController, form: AppSignInForm) {
    val setup = controller.setup
    val step = form.step
    if (form.name.isNotBlank()) {
        Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp, bottom = 4.dp)) {
            AppSign(controller, form.name, form.logo, 72.dp, MaterialTheme.shapes.large)
        }
    }
    when {
        step == null && form.working && form.pasted.isBlank() ->
            Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        step == null && form.slug.isNotBlank() -> {
            Problem(form.error)
            if (form.error != null) MainButton(stringResource(R.string.retry), onClick = setup::retrySignIn, modifier = Modifier.fillMaxWidth())
        }
        step == null && form.setup == null -> {
            Text(stringResource(R.string.sign_in_paste_only), style = MaterialTheme.typography.bodyMedium)
            PasteBack(controller, form)
        }
        step is SignInStep.Form -> form.setup?.let { SetupForm(controller, form, it) } ?: Problem(form.error)
        step is SignInStep.Browser -> InBrowser(controller, form, step)
        step is SignInStep.Computer -> OnComputer(step)
        else -> Text(stringResource(R.string.sign_in_unusable), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Problem(text: String?) {
    if (!text.isNullOrBlank()) Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
}

/** A step that has to come after the one above it. */
@Composable
private fun Numbered(number: Int, title: String, content: @Composable ColumnScope.() -> Unit) {
    Panel {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                modifier = Modifier.size(30.dp).background(MaterialTheme.tones.nod, CircleShape),
                contentAlignment = Alignment.Center,
            ) { Text(number.toString(), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.tones.nodInk) }
            Column(Modifier.weight(1f).padding(top = 3.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
                content()
            }
        }
    }
}

@Composable
private fun InBrowser(controller: NodController, form: AppSignInForm, step: SignInStep.Browser) {
    val ask = LocalLinkAsker.current
    Numbered(1, stringResource(R.string.sign_in_step_browser)) {
        Text(
            text = stringResource(R.string.sign_in_step_browser_text, LinkLogic.factsOf(step.url).host),
            style = MaterialTheme.typography.bodyMedium,
        )
        MainButton(stringResource(R.string.sign_in_open_page), onClick = { ask(step.url) })
    }
    Numbered(2, stringResource(R.string.sign_in_step_back)) {
        Text(stringResource(R.string.sign_in_step_back_text), style = MaterialTheme.typography.bodyMedium)
        PasteBack(controller, form)
    }
    Waiting()
}

@Composable
private fun PasteBack(controller: NodController, form: AppSignInForm) {
    OutlinedTextField(
        value = form.pasted,
        onValueChange = {
            form.pasted = it
            form.error = null
        },
        label = { Text(stringResource(R.string.sign_in_address)) },
        supportingText = form.error?.let { problem -> { Text(problem) } },
        isError = form.error != null,
        maxLines = 3,
        shape = MaterialTheme.shapes.medium,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Uri,
            imeAction = ImeAction.Done,
        ),
        modifier = Modifier.fillMaxWidth().semantics { contentDataType = ContentDataType.None },
    )
    // The clipboard is read on this tap and at no other time.
    val context = LocalContext.current
    QuietButton(stringResource(R.string.paste_address), onClick = {
        val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()?.trim()
        if (!text.isNullOrBlank()) {
            form.pasted = text
            form.error = null
        }
    })
    MainButton(
        text = stringResource(R.string.sign_in_finish),
        onClick = controller.setup::handOver,
        enabled = form.pasted.isNotBlank(),
        busy = form.working,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun Waiting() {
    Row(
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Text(
            text = stringResource(R.string.sign_in_waiting),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun OnComputer(step: SignInStep.Computer) {
    val context = LocalContext.current
    Panel {
        Text(stringResource(R.string.sign_in_computer), style = MaterialTheme.typography.titleSmall)
        Text(
            text = stringResource(R.string.sign_in_computer_text),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )
        MainButton(stringResource(R.string.link_copy), onClick = { copySensitiveText(context, "link", step.url) })
    }
    Waiting()
}

/** What Nod needs to know before it can use an app: its address, a key, or an id for the sign-in. */
@Composable
private fun SetupForm(controller: NodController, form: AppSignInForm, setup: AppSetup) {
    val context = LocalContext.current
    val ask = LocalLinkAsker.current
    if (setup.text.isNotBlank()) Text(setup.text, style = MaterialTheme.typography.bodyMedium)
    if (!setup.known && setup.targets.isNotEmpty()) {
        // Nod found this one by itself. What the owner types goes there.
        Panel(color = MaterialTheme.tones.ask, contentColor = MaterialTheme.tones.onAsk) {
            Text(stringResource(R.string.app_unknown), style = MaterialTheme.typography.titleSmall)
            for (target in setup.targets) {
                Text(target.address, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                if (target.scope.isNotBlank()) {
                    Text(stringResource(R.string.app_scope, target.scope), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
    if (setup.helpUrl.isNotBlank()) {
        QuietButton(stringResource(R.string.app_guide), onClick = { ask(setup.helpUrl) }, flush = true)
    }
    if (setup.needsAddress) {
        PlainField(
            value = form.address,
            label = stringResource(R.string.app_address, form.name),
            hint = setup.addressHint,
            keyboard = addressKeyboard,
            enabled = !form.working,
        ) { form.address = it }
        KeyField(form, NodSetup.ONE_KEY, stringResource(R.string.app_key_optional), setup.keyHint)
    } else if (!setup.oauth) {
        PlainField(
            value = form.account,
            label = stringResource(R.string.app_account),
            hint = stringResource(R.string.app_account_hint),
            enabled = !form.working,
        ) { form.account = it.take(MAX_ACCOUNT) }
        for (field in keyFields(setup)) {
            val label = setup.labels[field.ifEmpty { setup.fields.firstOrNull().orEmpty() }]
            KeyField(form, field, label ?: field.ifEmpty { stringResource(R.string.app_key) }, if (field.isEmpty()) setup.keyHint else "")
        }
    }
    // Most apps let Nod register itself. Where that fails, an id made there by hand does it.
    val idNeeded = setup.oauth && setup.needsClientId
    val byHand = !idNeeded && (setup.needsAddress || setup.oauth) && setup.callbackUrl.isNotBlank()
    if (idNeeded || byHand) {
        PlainField(
            value = form.clientId,
            label = stringResource(if (byHand) R.string.app_client_id_optional else R.string.app_client_id),
            hint = stringResource(if (byHand) R.string.app_client_id_optional_hint else R.string.app_client_id_hint),
            keyboard = addressKeyboard,
            enabled = !form.working,
        ) { form.clientId = it }
        if (setup.callbackUrl.isNotBlank()) {
            Panel(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Fact(stringResource(R.string.app_callback), setup.callbackUrl)
                QuietButton(stringResource(R.string.link_copy), onClick = { copySensitiveText(context, "link", setup.callbackUrl) }, flush = true)
            }
        }
    }
    Problem(form.error)
    MainButton(
        text = stringResource(if (setup.oauth) R.string.sign_in_continue else R.string.connect),
        onClick = controller.setup::submitSetup,
        enabled = isComplete(form, setup),
        busy = form.working,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** The names of the keys to ask for. An app that wants just one has no name for it. */
private fun keyFields(setup: AppSetup): List<String> = if (setup.fields.size > 1) setup.fields else listOf(NodSetup.ONE_KEY)

private fun isComplete(form: AppSignInForm, setup: AppSetup): Boolean = when {
    setup.needsAddress -> form.address.isNotBlank()
    setup.oauth -> !setup.needsClientId || form.clientId.isNotBlank()
    else -> form.account.isNotBlank() && keyFields(setup).all { !form.keys[it].isNullOrBlank() }
}

@Composable
private fun KeyField(form: AppSignInForm, field: String, label: String, hint: String) = SecretField(
    value = form.keys[field].orEmpty(),
    label = label,
    hint = hint,
    problem = null,
    exact = true,
    onChange = { form.keys[field] = it },
)

private val addressKeyboard = KeyboardOptions(
    capitalization = KeyboardCapitalization.None,
    autoCorrectEnabled = false,
    keyboardType = KeyboardType.Uri,
    imeAction = ImeAction.Next,
)

private const val MAX_ACCOUNT = 200
