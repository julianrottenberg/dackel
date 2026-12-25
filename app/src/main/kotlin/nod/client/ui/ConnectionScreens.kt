package nod.client.ui

import android.content.ClipboardManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import nod.client.ui.components.BarIcon
import androidx.compose.runtime.remember
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import nod.client.BuildConfig
import nod.client.R
import nod.client.logic.ConnectionState
import nod.client.logic.FaceMood
import nod.client.net.PhoneKey
import nod.client.ui.components.MainButton
import nod.client.ui.components.AppFace
import nod.client.ui.components.Panel
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SectionLabel
import nod.client.ui.components.sideSpace
import nod.client.ui.theme.tones
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** The first screen: who this is, and the two things it needs to find Nod. */
@Composable
internal fun WelcomeScreen(controller: NodController, onNotificationsRequested: () -> Unit) {
    val tones = MaterialTheme.tones
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().background(colors.background).imePadding()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(tones.hero)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(start = 24.dp, end = 24.dp, top = 36.dp, bottom = 30.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AppFace(working = controller.connecting, size = 136.dp)
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.displaySmall,
                    color = tones.onHero,
                    modifier = Modifier.padding(top = 18.dp).semantics { heading() },
                )
                Text(stringResource(R.string.unofficial_client), style = MaterialTheme.typography.bodyLarge, color = tones.onHero)
                Text(
                    text = stringResource(R.string.version, BuildConfig.VERSION_NAME),
                    style = MaterialTheme.typography.bodySmall,
                    color = tones.onHeroSoft,
                )
            }
            Surface(
                modifier = Modifier.fillMaxWidth().background(tones.hero),
                shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
                color = colors.background,
                contentColor = colors.onBackground,
            ) {
                Column(
                    modifier = Modifier.navigationBarsPadding().padding(horizontal = sideSpace(20.dp), vertical = 26.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(stringResource(R.string.welcome_text), style = MaterialTheme.typography.bodyMedium)
                    ConnectionForm(controller, onConnect = {
                        controller.connection.save()
                        // With a wrong address there is nothing to be notified about yet.
                        if (controller.connecting) onNotificationsRequested()
                    })
                    TagChoice(controller)
                    DebugSampleControls(controller)
                }
            }
        }
        // The clock stays readable when the form scrolls under it.
        Spacer(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).background(tones.hero))
    }
}

@Composable
internal fun ConnectionPage(controller: NodController, onOpenLogin: (String) -> Unit) {
    val state = controller.connectionState
    val needsSignIn = state is ConnectionState.NeedsSignIn
    val tones = MaterialTheme.tones
    Panel(
        color = if (needsSignIn) tones.ask else MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = if (needsSignIn) tones.onAsk else MaterialTheme.colorScheme.onSurface,
    ) {
        Text(connectionWord(state), style = MaterialTheme.typography.titleMedium)
        val line = when (state) {
            is ConnectionState.Failed -> state.reason
            ConnectionState.NeedsSignIn -> stringResource(R.string.sign_in_text)
            else -> controller.settings?.serverHost.orEmpty()
        }
        if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 2.dp))
        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (needsSignIn && controller.loginUrl.isNotBlank()) {
                MainButton(stringResource(R.string.open_sign_in), onClick = { onOpenLogin(controller.loginUrl) })
            }
            QuietButton(
                text = stringResource(R.string.check_again),
                onClick = controller.connection::checkAgain,
                enabled = !controller.connecting && controller.settings?.isValid() == true,
                flush = !needsSignIn || controller.loginUrl.isBlank(),
                color = if (needsSignIn) tones.onAsk else MaterialTheme.colorScheme.primary,
            )
        }
    }
    if (state is ConnectionState.Connected && controller.settings?.let { it.isValid() && !PhoneKey.isKey(it.token) } == true) {
        Panel(Modifier.padding(top = 8.dp)) {
            Text(stringResource(R.string.token_still_here), style = MaterialTheme.typography.bodyMedium)
        }
    }
    SectionLabel(stringResource(R.string.settings_title))
    ConnectionForm(controller, onConnect = controller.connection::save)
    SectionLabel(stringResource(R.string.tailscale_section))
    signInEnds(controller.signInExpiry, Instant.now())?.let { day ->
        Text(
            text = stringResource(R.string.sign_in_expires, day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG))),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(bottom = 8.dp),
        )
    }
    TagChoice(controller)
    if (controller.settings?.isValid() == true) SignOutPanel(controller)
}

/** The day this phone's sign-in runs out, once that is near enough to matter. */
internal fun signInEnds(expiry: String, now: Instant, zone: ZoneId = ZoneId.systemDefault()): LocalDate? {
    val end = runCatching { Instant.parse(expiry) }.getOrNull() ?: return null
    return end.atZone(zone).toLocalDate().takeIf { Duration.between(now, end).toDays() < EXPIRY_NOTICE_DAYS }
}

private const val EXPIRY_NOTICE_DAYS = 14

@Composable
private fun SignOutPanel(controller: NodController) {
    var asked by rememberSaveable { mutableStateOf(false) }
    Panel(Modifier.padding(top = 16.dp)) {
        Text(stringResource(R.string.sign_out_when), style = MaterialTheme.typography.bodyMedium)
        QuietButton(
            text = stringResource(R.string.sign_out),
            onClick = { asked = true },
            enabled = !controller.connecting,
            flush = true,
            color = MaterialTheme.colorScheme.error,
        )
    }
    if (asked) {
        ConfirmDialog(
            title = stringResource(R.string.sign_out),
            text = stringResource(R.string.sign_out_text),
            action = stringResource(R.string.sign_out_confirm),
            danger = true,
            onConfirm = controller.connection::signOut,
            onClose = { asked = false },
        )
    }
}

private val secretKeyboard = KeyboardOptions(
    capitalization = KeyboardCapitalization.None,
    autoCorrectEnabled = false,
    keyboardType = KeyboardType.Password,
    imeAction = ImeAction.Done,
)

/** A key or a password. With [exact] spaces stay: they can be part of a password. */
@Composable
internal fun SecretField(
    value: String,
    label: String,
    hint: String,
    problem: String?,
    exact: Boolean = false,
    onChange: (String) -> Unit,
) {
    val focus = LocalFocusManager.current
    // Not saved: a page that was left shows nothing when it comes back.
    var shown by remember { mutableStateOf(false) }
    val system = LocalClipboard.current
    val context = LocalContext.current
    val clipboard = remember(system) { PastedSecret(system, context.getSystemService(ClipboardManager::class.java)) }
    DisposableEffect(clipboard) { onDispose { clipboard.forget() } }
    CompositionLocalProvider(LocalClipboard provides clipboard) {
        OutlinedTextField(
            value = value,
            onValueChange = { typed ->
                clipboard.typed(typed)
                onChange(if (exact) typed.filterNot { it == '\n' } else typed.filterNot(Char::isWhitespace))
            },
            label = { Text(label) },
            supportingText = (problem ?: hint).takeIf { it.isNotBlank() }?.let { line -> { Text(line) } },
            isError = problem != null,
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            keyboardOptions = secretKeyboard,
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                BarIcon(
                    icon = if (shown) R.drawable.ic_visibility_off else R.drawable.ic_visibility,
                    label = stringResource(if (shown) R.string.secret_hide else R.string.secret_show),
                    onClick = { shown = !shown },
                )
            },
            modifier = Modifier.fillMaxWidth().semantics { contentDataType = ContentDataType.None },
        )
    }
}

@Composable
private fun ConnectionForm(controller: NodController, onConnect: () -> Unit) {
    val form = controller.connection.form
    var withKey by rememberSaveable { mutableStateOf(false) }
    val token = controller.settings?.token.orEmpty()
    val badAddress = form.problem == ConnectProblem.ADDRESS
    OutlinedTextField(
        value = form.address,
        onValueChange = { form.address = it },
        label = { Text(stringResource(R.string.server_address)) },
        placeholder = { Text(stringResource(R.string.server_address_hint)) },
        supportingText = if (badAddress) ({ Text(stringResource(R.string.invalid_address)) }) else null,
        isError = badAddress,
        singleLine = true,
        shape = MaterialTheme.shapes.medium,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Uri,
            imeAction = ImeAction.Next,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
    SecretField(
        value = form.token,
        label = stringResource(R.string.token_label),
        hint = stringResource(
            when {
                PhoneKey.isKey(token) -> R.string.token_own_key
                token.isNotBlank() -> R.string.token_saved
                else -> R.string.token_hint
            },
        ),
        problem = if (form.problem == ConnectProblem.TOKEN) stringResource(R.string.invalid_token) else null,
        onChange = { form.token = it },
    )
    if (withKey) {
        SecretField(
            value = form.authKey,
            label = stringResource(R.string.tailscale_auth_key),
            hint = stringResource(R.string.tailscale_auth_key_hint),
            problem = null,
            onChange = { form.authKey = it },
        )
    }
    val warning = when {
        form.failure != null -> listOfNotNull(
            form.failure,
            controller.settings?.takeIf { it.isValid() }?.let { stringResource(R.string.connect_kept, it.serverHost.orEmpty()) },
        ).joinToString(" ")
        form.unsent > 0 -> pluralStringResource(R.plurals.connect_unsent, form.unsent, form.unsent)
        else -> null
    }
    if (warning != null) {
        Text(
            text = warning,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    MainButton(
        text = stringResource(if (controller.connecting) R.string.connecting_title else R.string.save_connect),
        onClick = onConnect,
        busy = controller.connecting,
        modifier = Modifier.fillMaxWidth(),
    )
    if (!withKey) {
        QuietButton(stringResource(R.string.use_auth_key), onClick = { withKey = true }, modifier = Modifier.fillMaxWidth())
    }
}

/** Off unless the owner turns it on: a tag needs a rule in the tailnet first. */
@Composable
private fun TagChoice(controller: NodController) {
    val tagged = controller.settings?.tailscaleTag == true
    val colors = MaterialTheme.colorScheme
    Panel {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = tagged, enabled = !controller.connecting, role = Role.Switch, onValueChange = controller::setTagForNod)
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.tag_for_nod), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Switch(checked = tagged, onCheckedChange = null, enabled = !controller.connecting)
        }
        Text(
            text = stringResource(R.string.tag_for_nod_note),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
        if (controller.nodeRunning && controller.nodeTagged != tagged) {
            Text(
                text = stringResource(R.string.tag_applies_after_sign_in),
                style = MaterialTheme.typography.labelMedium,
                color = colors.primary,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        controller.tagError?.let { problem ->
            Text(problem, style = MaterialTheme.typography.bodyMedium, color = colors.error, modifier = Modifier.padding(top = 8.dp))
            MainButton(
                text = stringResource(R.string.tag_turn_off),
                onClick = { controller.setTagForNod(false) },
                enabled = !controller.connecting,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
        }
    }
}
