package nod.client.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.annotation.DrawableRes
import androidx.annotation.RawRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nod.client.BuildConfig
import nod.client.AssistActivity
import nod.client.R
import nod.client.VoiceTileService
import nod.client.data.ChatTextSize
import nod.client.data.ColorChoice
import nod.client.data.NotificationContent
import nod.client.data.NotificationMode
import nod.client.data.StartPage
import nod.client.data.ThemeChoice
import nod.client.logic.ConnectionState
import nod.client.logic.FaceMood
import nod.client.logic.NotificationPolicy
import nod.client.logic.NotificationStatus
import nod.client.model.ServerInfo
import nod.client.notify.LoopStatus
import nod.client.notify.LoopStatusText
import nod.client.notify.NotificationPoster
import nod.client.notify.NotificationState
import nod.client.notify.OtherListeners
import nod.client.notify.Reader
import nod.client.notify.QuietPrefsStore
import nod.client.ui.components.MainButton
import nod.client.ui.components.AppFace
import nod.client.ui.components.NodFace
import nod.client.ui.components.PageBar
import nod.client.ui.components.Panel
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SectionLabel
import nod.client.ui.components.sideSpace
import nod.client.ui.theme.nodColors
import nod.client.ui.theme.tones
import nod.client.widget.NodWidget

fun hasNotificationPermission(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

@Composable
internal fun SettingsScreen(controller: NodController) {
    val settings = controller.settings
    TabPage(controller, stringResource(R.string.settings)) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(start = sideSpace(14.dp), end = sideSpace(14.dp), bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ConnectionTile(controller)
            UpdateHint(controller)
            Panel(padding = PaddingValues(vertical = 6.dp)) {
                for (row in SetupRow.entries) {
                    SettingRow(row.icon, stringResource(row.title), stringResource(row.line)) {
                        controller.open(Route.Setup(row.page))
                    }
                }
            }
            Panel(padding = PaddingValues(vertical = 6.dp)) {
                SettingRow(
                    icon = R.drawable.ic_bell,
                    title = stringResource(R.string.notification_mode),
                    line = settings?.let { stringResource(modeLabel(it.notificationMode)) }.orEmpty(),
                    onClick = { controller.open(Route.Page(SettingsPage.NOTIFICATIONS)) },
                )
                SettingRow(
                    icon = R.drawable.ic_palette,
                    title = stringResource(R.string.appearance),
                    line = settings?.let { stringResource(themeLabel(it.theme)) }.orEmpty(),
                    onClick = { controller.open(Route.Page(SettingsPage.APPEARANCE)) },
                )
                SettingRow(
                    icon = R.drawable.ic_home,
                    title = stringResource(R.string.home_title),
                    line = stringResource(R.string.home_row),
                    onClick = { controller.open(Route.Page(SettingsPage.HOME)) },
                )
                SettingRow(
                    icon = R.drawable.ic_volume_up,
                    title = stringResource(R.string.aloud_read),
                    line = stringResource(R.string.aloud_row),
                    onClick = { controller.open(Route.Page(SettingsPage.ALOUD)) },
                )
                SettingRow(
                    icon = R.drawable.ic_shield,
                    title = stringResource(R.string.privacy_title),
                    line = stringResource(R.string.privacy_row),
                    onClick = { controller.open(Route.Page(SettingsPage.PRIVACY)) },
                )
            }
            Panel(padding = PaddingValues(vertical = 6.dp)) {
                // A tab the owner hid is still one tap away.
                if (settings?.tasksTab == false) {
                    SettingRow(R.drawable.ic_tasks, stringResource(R.string.tab_tasks), stringResource(R.string.tab_hidden_row)) {
                        controller.open(Route.Tasks)
                    }
                }
                if (settings?.filesTab == false) {
                    SettingRow(R.drawable.ic_folder, stringResource(R.string.files_title), stringResource(R.string.tab_hidden_row)) {
                        controller.open(Route.Files)
                    }
                }
                SettingRow(
                    icon = R.drawable.ic_globe,
                    title = stringResource(R.string.browser_title),
                    line = stringResource(R.string.browser_row_text),
                    onClick = { controller.open(Route.Browser()) },
                )
                SettingRow(
                    icon = R.drawable.ic_server,
                    title = stringResource(R.string.server_info_section),
                    line = stringResource(R.string.server_row_text),
                    onClick = { controller.open(Route.Page(SettingsPage.SERVER)) },
                )
                SettingRow(
                    icon = R.drawable.ic_info,
                    title = stringResource(R.string.about_section),
                    line = stringResource(R.string.version, BuildConfig.VERSION_NAME),
                    onClick = { controller.open(Route.Page(SettingsPage.ABOUT)) },
                )
            }
        }
    }
}

/** The pages of Nod itself. The rows below them are about this app. */
private enum class SetupRow(val page: SetupPage, @DrawableRes val icon: Int, @StringRes val title: Int, @StringRes val line: Int) {
    NOD(SetupPage.NOD, R.drawable.ic_settings, R.string.nod_behaviour_title, R.string.nod_behaviour_row),
    AGENTS(SetupPage.AGENTS, R.drawable.ic_agents, R.string.agents_title, R.string.agents_row),
    MODELS(SetupPage.MODELS, R.drawable.ic_model, R.string.models_title, R.string.models_row),
    MEMORY(SetupPage.MEMORY, R.drawable.ic_memory, R.string.memory_title, R.string.memory_row),
    VAULT(SetupPage.VAULT, R.drawable.ic_key, R.string.vault_title, R.string.vault_row),
    APPS(SetupPage.APPS, R.drawable.ic_apps, R.string.apps_title, R.string.apps_row),
    CHANNELS(SetupPage.CHANNELS, R.drawable.ic_channels, R.string.channels_title, R.string.channels_row),
    ACTIONS(SetupPage.ACTIONS, R.drawable.ic_clock, R.string.actions_title, R.string.actions_row),
    USAGE(SetupPage.USAGE, R.drawable.ic_usage, R.string.usage_title, R.string.usage_row),
}

private fun moodOf(state: ConnectionState): FaceMood = when (state) {
    ConnectionState.Connecting -> FaceMood.WORKING
    ConnectionState.Connected -> FaceMood.IDLE
    ConnectionState.NeedsSignIn -> FaceMood.NEEDS_YOU
    ConnectionState.NotSetUp, is ConnectionState.Failed -> FaceMood.ASLEEP
}

@Composable
private fun ConnectionTile(controller: NodController) {
    val tones = MaterialTheme.tones
    val state = controller.connectionState
    Surface(
        onClick = { controller.open(Route.Page(SettingsPage.CONNECTION)) },
        shape = MaterialTheme.shapes.extraLarge,
        color = tones.hero,
        contentColor = tones.onHero,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 104.dp).padding(18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            NodFace(moodOf(state), 60.dp)
            Column(Modifier.weight(1f)) {
                Text(connectionWord(state), style = MaterialTheme.typography.titleLarge)
                val reason = (state as? ConnectionState.Failed)?.reason
                Text(
                    text = reason ?: controller.settings?.serverHost.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = tones.onHeroSoft,
                    maxLines = if (reason == null) 1 else 4,
                    overflow = if (reason == null) TextOverflow.MiddleEllipsis else TextOverflow.Ellipsis,
                )
            }
            Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = tones.onHeroSoft)
        }
    }
}

@Composable
internal fun SettingRow(@DrawableRes icon: Int, title: String, line: String, onClick: () -> Unit) {
    RowFrame(icon, title, line, Modifier.clickable(onClick = onClick)) {
        Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun SwitchRow(@DrawableRes icon: Int, title: String, line: String, on: Boolean, onChange: (Boolean) -> Unit) {
    RowFrame(icon, title, line, Modifier.toggleable(value = on, role = Role.Switch, onValueChange = onChange)) {
        Switch(checked = on, onCheckedChange = null)
    }
}

@Composable
internal fun RowFrame(@DrawableRes icon: Int, title: String, line: String, modifier: Modifier, end: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // With very large letters the words need the width more than the picture does.
        if (LocalDensity.current.fontScale < 1.8f) {
            Box(
                modifier = Modifier.size(40.dp).background(colors.secondaryContainer, MaterialTheme.shapes.small),
                contentAlignment = Alignment.Center,
            ) { Icon(painterResource(icon), contentDescription = null, tint = colors.onSecondaryContainer, modifier = Modifier.size(22.dp)) }
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        end()
    }
}

// Pages

@Composable
internal fun SettingsPageScreen(
    controller: NodController,
    page: SettingsPage,
    onOpenLogin: (String) -> Unit,
    onNotificationsRequested: () -> Unit,
) {
    val title = when (page) {
        SettingsPage.CONNECTION -> R.string.connection_section
        SettingsPage.NOTIFICATIONS -> R.string.notification_mode
        SettingsPage.APPEARANCE -> R.string.appearance
        SettingsPage.HOME -> R.string.home_title
        SettingsPage.ALOUD -> R.string.aloud_read
        SettingsPage.PRIVACY -> R.string.privacy_title
        SettingsPage.SERVER -> R.string.server_info_section
        SettingsPage.ABOUT -> R.string.about_section
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        topBar = { PageBar(stringResource(title), stringResource(R.string.back), controller::back) },
        snackbarHost = { NoticeHost(controller) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = sideSpace(14.dp), end = sideSpace(14.dp), bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (page) {
                SettingsPage.CONNECTION -> ConnectionPage(controller, onOpenLogin)
                SettingsPage.NOTIFICATIONS -> NotificationsPage(controller, onNotificationsRequested)
                SettingsPage.APPEARANCE -> AppearancePage(controller)
                SettingsPage.HOME -> HomePage(controller)
                SettingsPage.ALOUD -> ReadAloudPage(controller)
                SettingsPage.PRIVACY -> PrivacyPage(controller)
                SettingsPage.SERVER -> ServerPage(controller)
                SettingsPage.ABOUT -> AboutPage(controller)
            }
        }
    }
}

/** One choice out of several, with a line that says what it means. */
@Composable
internal fun ChoiceRow(title: String, line: String, selected: Boolean, lineScale: Float = 1f, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = 60.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            val style = if (lineScale == 1f) {
                MaterialTheme.typography.bodySmall
            } else {
                MaterialTheme.typography.bodyLarge.let { it.copy(fontSize = it.fontSize * lineScale, lineHeight = it.lineHeight * lineScale) }
            }
            if (line.isNotEmpty()) Text(line, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        RadioButton(selected = selected, onClick = null)
    }
}

private fun modeLabel(mode: NotificationMode): Int = when (mode) {
    NotificationMode.INSTANT -> R.string.notify_instant
    NotificationMode.EVERY_15_MINUTES -> R.string.notify_every_15
    NotificationMode.OFF -> R.string.notify_off
}

private fun modeText(mode: NotificationMode): Int = when (mode) {
    NotificationMode.INSTANT -> R.string.notify_instant_desc
    NotificationMode.EVERY_15_MINUTES -> R.string.interval_15_note
    NotificationMode.OFF -> R.string.notify_off_desc
}

private fun contentLabel(content: NotificationContent): Int = when (content) {
    NotificationContent.HIDDEN -> R.string.notify_content_hidden
    NotificationContent.TYPE_ONLY -> R.string.notify_content_type
    NotificationContent.FULL_TEXT -> R.string.notify_content_full
}

private fun contentText(content: NotificationContent): Int = when (content) {
    NotificationContent.HIDDEN -> R.string.notify_content_hidden_desc
    NotificationContent.TYPE_ONLY -> R.string.notify_content_type_desc
    NotificationContent.FULL_TEXT -> R.string.notify_content_full_desc
}

@Composable
private fun NotificationsPage(controller: NodController, onNotificationsRequested: () -> Unit) {
    val context = LocalContext.current
    val settings = controller.settings ?: return
    var granted by remember { mutableStateOf(hasNotificationPermission(context)) }
    var paused by remember { mutableStateOf(NotificationState.isInstantPaused(context)) }
    var saving by remember { mutableStateOf(savesBattery(context)) }
    var loopStatus by remember { mutableStateOf(NotificationState.loopStatus(context)) }
    var quietRefused by remember { mutableStateOf(QuietPrefsStore(context).refused()) }
    var lastChecked by remember { mutableLongStateOf(NotificationState.lastCheckedAt(context)) }
    var readers by remember { mutableStateOf(OtherListeners.readers(context)) }
    var lockHides by remember { mutableStateOf(OtherListeners.lockScreenHides(context)) }
    LifecycleResumeEffect(controller.notificationsApplied) {
        granted = hasNotificationPermission(context)
        paused = NotificationState.isInstantPaused(context)
        saving = savesBattery(context)
        loopStatus = NotificationState.loopStatus(context)
        lastChecked = NotificationState.lastCheckedAt(context)
        quietRefused = QuietPrefsStore(context).refused()
        readers = OtherListeners.readers(context)
        lockHides = OtherListeners.lockScreenHides(context)
        onPauseOrDispose { }
    }
    val status = NotificationPolicy.notificationStatus(settings.notificationMode, granted, paused)
    val showLoopTruth = settings.notificationMode == NotificationMode.INSTANT && granted && !paused
    StatusPanel(status, loopStatus = if (showLoopTruth) loopStatus else null) { openSystemNotificationSettings(context) }
    SectionLabel(stringResource(R.string.notify_when))
    Panel(Modifier.selectableGroup(), padding = PaddingValues(vertical = 6.dp)) {
        for (mode in NotificationMode.entries) {
            ChoiceRow(stringResource(modeLabel(mode)), stringResource(modeText(mode)), settings.notificationMode == mode) {
                controller.saveNotificationPreferences(mode, settings.notificationContent)
                if (mode != NotificationMode.OFF && !granted) onNotificationsRequested()
            }
        }
    }
    if (settings.notificationMode == NotificationMode.INSTANT && saving) {
        Panel(Modifier.padding(top = 8.dp), padding = PaddingValues(vertical = 6.dp)) {
            SettingRow(R.drawable.ic_bell, stringResource(R.string.notify_battery_title), stringResource(R.string.notify_battery_text)) {
                openBatterySettings(context)
            }
        }
    }
    SectionLabel(stringResource(R.string.notification_content_label))
    Panel(Modifier.selectableGroup(), padding = PaddingValues(vertical = 6.dp)) {
        for (content in NotificationContent.entries) {
            ChoiceRow(stringResource(contentLabel(content)), stringResource(contentText(content)), settings.notificationContent == content) {
                controller.saveNotificationPreferences(settings.notificationMode, content)
            }
        }
    }
    if (settings.notificationContent == NotificationContent.FULL_TEXT) {
        ReadersPanel(readers, settings.trustedReaders, controller::trustReaders)
        if (lockHides == true) {
            Panel(padding = PaddingValues(vertical = 6.dp)) {
                SettingRow(R.drawable.ic_visibility_off, stringResource(R.string.notify_lock_hides), stringResource(R.string.notify_lock_hides_text)) {
                    openLockScreenSettings(context)
                }
            }
        }
    }
    SectionLabel(stringResource(R.string.notify_actions_label))
    Panel(padding = PaddingValues(vertical = 6.dp)) {
        SwitchRow(
            R.drawable.ic_reply,
            stringResource(R.string.notify_actions_title),
            stringResource(R.string.notify_actions_desc),
            settings.notificationActions,
        ) { on -> controller.setHome { it.copy(notificationActions = on) } }
    }
    Panel(padding = PaddingValues(vertical = 6.dp)) {
        SwitchRow(
            R.drawable.ic_bell,
            stringResource(R.string.notify_quiet_hours_title),
            stringResource(if (settings.notificationQuietHours && quietRefused) R.string.notify_quiet_hours_refused else R.string.notify_quiet_hours_desc),
            settings.notificationQuietHours,
        ) { on -> controller.setHome { it.copy(notificationQuietHours = on) } }
        SettingRow(R.drawable.ic_clock, stringResource(R.string.notify_quiet_hours_set), stringResource(R.string.notify_quiet_hours_set_desc)) {
            controller.open(Route.Setup(SetupPage.NOD))
        }
    }
    Panel(padding = PaddingValues(16.dp)) {
        Text(
            stringResource(R.string.notify_test_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        MainButton(
            text = stringResource(R.string.notify_test_button),
            onClick = {
                if (hasNotificationPermission(context)) {
                    NotificationPoster.postTest(context)
                } else {
                    onNotificationsRequested()
                }
                granted = hasNotificationPermission(context)
                lastChecked = NotificationState.lastCheckedAt(context)
            },
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        )
        Text(
            text = if (lastChecked > 0L) {
                stringResource(R.string.notify_last_checked, LoopStatusText.clock(context, lastChecked))
            } else {
                stringResource(R.string.notify_last_checked_never)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 10.dp),
        )
    }
}

@Composable
private fun StatusPanel(status: NotificationStatus, loopStatus: LoopStatus? = null, onOpenSystem: () -> Unit) {
    val context = LocalContext.current
    val tones = MaterialTheme.tones
    val colors = MaterialTheme.colorScheme
    val loopTrouble = loopStatus is LoopStatus.NotReachable || loopStatus == LoopStatus.NeedsTailscaleLogin
    val trouble = status == NotificationStatus.PAUSED || status == NotificationStatus.PERMISSION_MISSING || loopTrouble
    val good = status == NotificationStatus.RUNNING && (loopStatus == null || loopStatus == LoopStatus.Connected)
    Panel(
        color = when {
            trouble -> tones.ask
            good -> tones.goodContainer
            else -> colors.surfaceContainerHigh
        },
        contentColor = when {
            trouble -> tones.onAsk
            good -> tones.onGoodContainer
            else -> colors.onSurface
        },
    ) {
        Text(
            text = stringResource(
                when (status) {
                    NotificationStatus.RUNNING -> R.string.notifications_running
                    NotificationStatus.PAUSED -> R.string.notifications_paused
                    NotificationStatus.OFF -> R.string.notifications_off
                    NotificationStatus.PERMISSION_MISSING -> R.string.notifications_permission_missing
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (loopStatus != null) {
            Text(
                text = LoopStatusText.text(context, loopStatus),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (status == NotificationStatus.PERMISSION_MISSING) {
            MainButton(stringResource(R.string.open_notification_settings), onClick = onOpenSystem, modifier = Modifier.padding(top = 12.dp))
        }
    }
}

/** Says why the text is missing, names who reads along, and lets the owner decide. */
@Composable
private fun ReadersPanel(readers: List<Reader>?, trusted: Set<String>, onTrust: (Set<String>) -> Unit) {
    val context = LocalContext.current
    if (readers == null) {
        Panel { Text(stringResource(R.string.notify_readers_unknown), style = MaterialTheme.typography.bodyMedium) }
        return
    }
    if (readers.isEmpty()) return
    val strangers = readers.filter { it.key !in trusted }
    val shown = strangers.ifEmpty { readers }
    val names = shown.joinToString(", ") { it.name }
    if (strangers.isEmpty()) {
        Panel {
            Text(stringResource(R.string.notify_readers_trusted, names), style = MaterialTheme.typography.bodyMedium)
            QuietButton(stringResource(R.string.notify_readers_forget), onClick = { onTrust(emptySet()) }, flush = true)
        }
    } else {
        Panel(color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
            Text(
                stringResource(R.string.notify_readers_title),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                stringResource(R.string.notify_readers_text, names),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 6.dp),
            )
            QuietButton(stringResource(R.string.notify_readers_allow), onClick = { onTrust(readers.map { it.key }.toSet()) }, flush = true)
            QuietButton(stringResource(R.string.notify_readers_manage), onClick = { openListenerSettings(context) }, flush = true)
        }
    }
}

private fun openListenerSettings(context: Context) {
    val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

/** Android's page with the choice for the lock screen has no public name, so where it is missing the app's own page opens. */
private fun openLockScreenSettings(context: Context) {
    val intent = Intent("android.settings.NOTIFICATION_SETTINGS")
    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (runCatching { context.startActivity(intent) }.isFailure) openSystemNotificationSettings(context)
}

private fun openSystemNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

/** Android may still hold the connection back to save battery. */
private fun savesBattery(context: Context): Boolean =
    context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == false

/** The app's own page in the phone's settings. The battery choice is there, and it needs no permission. */
private fun openBatterySettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

private fun themeLabel(theme: ThemeChoice): Int = when (theme) {
    ThemeChoice.SYSTEM -> R.string.theme_system
    ThemeChoice.LIGHT -> R.string.theme_light
    ThemeChoice.DARK -> R.string.theme_dark
}

@Composable
private fun AppearancePage(controller: NodController) {
    val settings = controller.settings ?: return
    SectionLabel(stringResource(R.string.theme_label))
    Row(
        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        for (theme in ThemeChoice.entries) {
            ThemeTile(theme, settings.theme == theme, settings.colors, settings.pureBlack) { controller.setTheme(theme) }
        }
    }
    SectionLabel(stringResource(R.string.colors_label))
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (row in ColorChoice.entries.chunked(3)) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (choice in row) ColorTile(choice, settings.colors == choice) { controller.setColors(choice) }
            }
        }
    }
    Panel(padding = PaddingValues(vertical = 6.dp)) {
        SwitchRow(
            icon = R.drawable.ic_palette,
            title = stringResource(R.string.pure_black),
            line = stringResource(R.string.pure_black_text),
            on = settings.pureBlack,
            onChange = controller::setPureBlack,
        )
    }
    SectionLabel(stringResource(R.string.chat_text))
    Panel(Modifier.selectableGroup(), padding = PaddingValues(vertical = 6.dp)) {
        for (size in ChatTextSize.entries) {
            ChoiceRow(stringResource(sizeLabel(size)), stringResource(R.string.chat_text_sample), settings.chatText == size, size.scale) {
                controller.setChatText(size)
            }
        }
    }
}

private fun sizeLabel(size: ChatTextSize): Int = when (size) {
    ChatTextSize.SMALLER -> R.string.chat_text_smaller
    ChatTextSize.NORMAL -> R.string.chat_text_normal
    ChatTextSize.LARGER -> R.string.chat_text_larger
    ChatTextSize.LARGEST -> R.string.chat_text_largest
}

private fun colorLabel(choice: ColorChoice): Int = when (choice) {
    ColorChoice.PINE -> R.string.color_pine
    ColorChoice.OCEAN -> R.string.color_ocean
    ColorChoice.PLUM -> R.string.color_plum
    ColorChoice.BERRY -> R.string.color_berry
    ColorChoice.GRAPHITE -> R.string.color_graphite
    ColorChoice.PHONE -> R.string.color_phone
}

/** A choice of colours, drawn in them: the page, a bubble of the owner's and the buttons. */
@Composable
private fun RowScope.ColorTile(choice: ColorChoice, selected: Boolean, onSelect: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val dark = MaterialTheme.tones.dark
    val (scheme, tones) = remember(choice, dark, context) { nodColors(context, dark, choice) }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = if (selected) colors.surfaceContainerHighest else colors.surfaceContainerLow,
        contentColor = colors.onSurface,
        border = if (selected) BorderStroke(2.dp, colors.primary) else null,
        modifier = Modifier.weight(1f).fillMaxHeight().selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
    ) {
        Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .background(scheme.background)
                    .padding(10.dp),
            ) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .width(34.dp)
                        .height(16.dp)
                        .background(tones.mine, RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp, bottomStart = 8.dp, bottomEnd = 2.dp)),
                )
                Box(Modifier.align(Alignment.BottomStart).size(18.dp).background(scheme.primary, CircleShape))
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .width(30.dp)
                        .height(12.dp)
                        .background(scheme.secondaryContainer, CircleShape),
                )
            }
            Text(
                text = stringResource(colorLabel(choice)),
                style = MaterialTheme.typography.labelMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
            )
        }
    }
}

/** What the chat list shows, which tabs the bar has, and where the app opens. */
@Composable
private fun HomePage(controller: NodController) {
    val settings = controller.settings ?: return
    SectionLabel(stringResource(R.string.home_shows))
    Panel(padding = PaddingValues(vertical = 6.dp)) {
        SwitchRow(R.drawable.ic_bell, stringResource(R.string.home_asks), stringResource(R.string.home_asks_text), settings.homeAsks) { on ->
            controller.setHome { it.copy(homeAsks = on) }
        }
        SwitchRow(R.drawable.ic_tasks, stringResource(R.string.home_tasks), stringResource(R.string.home_tasks_text), settings.homeTasks) { on ->
            controller.setHome { it.copy(homeTasks = on) }
        }
        SwitchRow(
            R.drawable.ic_clock,
            stringResource(R.string.home_schedules),
            stringResource(R.string.home_schedules_text),
            settings.homeSchedules,
        ) { on -> controller.setHome { it.copy(homeSchedules = on) } }
    }
    SectionLabel(stringResource(R.string.home_tabs))
    Panel(padding = PaddingValues(vertical = 6.dp)) {
        SwitchRow(R.drawable.ic_tasks, stringResource(R.string.tab_tasks), stringResource(R.string.tab_hidden_text), settings.tasksTab) { on ->
            controller.setHome { it.copy(tasksTab = on) }
        }
        SwitchRow(R.drawable.ic_folder, stringResource(R.string.files_title), stringResource(R.string.tab_hidden_text), settings.filesTab) { on ->
            controller.setHome { it.copy(filesTab = on) }
        }
    }
    SectionLabel(stringResource(R.string.home_start))
    Panel(Modifier.selectableGroup(), padding = PaddingValues(vertical = 6.dp)) {
        ChoiceRow(
            stringResource(R.string.start_chats),
            stringResource(R.string.start_chats_text),
            settings.startPage == StartPage.CHATS,
        ) { controller.setHome { it.copy(startPage = StartPage.CHATS) } }
        ChoiceRow(
            stringResource(R.string.start_nod),
            stringResource(R.string.start_nod_text),
            settings.startPage == StartPage.NOD,
        ) { controller.setHome { it.copy(startPage = StartPage.NOD) } }
    }
    val context = LocalContext.current
    SectionLabel(stringResource(R.string.open_chat_section))
    Panel(padding = PaddingValues(vertical = 6.dp)) {
        SwitchRow(R.drawable.ic_chats, stringResource(R.string.unread_first), stringResource(R.string.unread_first_text), settings.unreadFirst) { on ->
            controller.setHome { it.copy(unreadFirst = on) }
        }
    }
    SectionLabel(stringResource(R.string.widget_settings))
    Panel(padding = PaddingValues(vertical = 6.dp)) {
        SettingRow(R.drawable.ic_home, stringResource(R.string.widget_add), stringResource(R.string.widget_add_text)) {
            if (!NodWidget.askToPlace(context)) controller.notice = controller.text(R.string.widget_add_failed)
        }
    }
    SectionLabel(stringResource(R.string.tile_settings))
    Panel(padding = PaddingValues(vertical = 6.dp)) {
        SettingRow(R.drawable.ic_mic, stringResource(R.string.tile_add), stringResource(R.string.tile_add_text)) {
            VoiceTileService.askToAdd(context) { controller.notice = controller.text(R.string.tile_add_failed) }
        }
        SettingRow(R.drawable.ic_volume_up, stringResource(R.string.assist_button), stringResource(R.string.assist_button_text)) {
            if (!AssistActivity.openChoice(context)) controller.notice = controller.text(R.string.assist_failed)
        }
    }
}

@Composable
private fun RowScope.ThemeTile(theme: ThemeChoice, selected: Boolean, choice: ColorChoice, black: Boolean, onSelect: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val light = remember(choice, context) { nodColors(context, false, choice) }
    val dark = remember(choice, black, context) { nodColors(context, true, choice, black) }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = if (selected) colors.surfaceContainerHighest else colors.surfaceContainerLow,
        contentColor = colors.onSurface,
        border = if (selected) BorderStroke(2.dp, colors.primary) else null,
        modifier = Modifier.weight(1f).fillMaxHeight().selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
    ) {
        Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().height(116.dp).clip(MaterialTheme.shapes.medium)) {
                if (theme != ThemeChoice.DARK) ThemePreview(light.first.background, light.second.mine)
                if (theme != ThemeChoice.LIGHT) ThemePreview(dark.first.background, dark.second.mine)
            }
            Text(
                text = stringResource(themeLabel(theme)),
                style = MaterialTheme.typography.labelMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun RowScope.ThemePreview(page: Color, bubble: Color) {
    // A chat in small: what the owner said, then Nod's answer.
    val words = (if (page.luminance() > 0.5f) Color.Black else Color.White).copy(alpha = 0.22f)
    Column(
        modifier = Modifier.weight(1f).fillMaxSize().background(page).padding(horizontal = 10.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterVertically),
    ) {
        Box(
            Modifier
                .align(Alignment.End)
                .width(32.dp)
                .height(15.dp)
                .background(bubble, RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp, bottomStart = 8.dp, bottomEnd = 2.dp)),
        )
        NodFace(FaceMood.IDLE, 24.dp)
        Box(Modifier.fillMaxWidth().height(5.dp).background(words, CircleShape))
        Box(Modifier.fillMaxWidth(0.6f).height(5.dp).background(words, CircleShape))
    }
}

@Composable
private fun ServerPage(controller: NodController) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { controller.loadServerInfo() }
    val info = controller.serverInfo
    val error = controller.serverInfoError
    when {
        info != null -> ServerFacts(info)
        error != null -> Panel { Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        controller.sampleMode -> Unit
        else -> Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    }
    if (info != null && error != null) {
        Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    if (info != null || error != null) {
        QuietButton(
            text = stringResource(R.string.refresh),
            onClick = { scope.launch { controller.loadServerInfo() } },
            enabled = !controller.serverInfoLoading,
            modifier = Modifier.padding(start = 8.dp),
            flush = true,
        )
    }
}

@Composable
private fun ServerFacts(info: ServerInfo) {
    fun ready(yes: Boolean) = if (yes) R.string.server_info_ready else R.string.server_info_not_ready
    Panel {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Fact(
                stringResource(R.string.server_info_model),
                listOf(info.provider, info.model).filter { it.isNotBlank() }.joinToString(", ")
                    .ifBlank { stringResource(R.string.server_info_unknown) },
            )
            Fact(stringResource(R.string.server_info_llm), stringResource(ready(info.llmReady)))
            Fact(stringResource(R.string.server_info_integrations), stringResource(ready(info.integrationsReady)))
            Fact(
                stringResource(R.string.server_info_reset),
                stringResource(if (info.conversationResetEnabled) R.string.server_info_enabled else R.string.server_info_disabled),
            )
        }
    }
    val desktop = info.desktop ?: return
    Panel {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (desktop.running > 0) {
                Fact(
                    stringResource(R.string.server_info_running_label),
                    pluralStringResource(R.plurals.server_info_running, desktop.running, desktop.running),
                )
            }
            Fact(stringResource(R.string.server_info_next_label), desktop.nextTitle)
            Fact(
                stringResource(R.string.server_info_channels_label),
                desktop.channels.joinToString(", ").ifBlank { stringResource(R.string.server_info_none) },
            )
        }
    }
}

@Composable
private fun AboutPage(controller: NodController) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        AppFace(working = false, size = 104.dp)
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(top = 14.dp))
        Text(stringResource(R.string.unofficial_client), style = MaterialTheme.typography.bodyMedium)
        Text(
            text = stringResource(R.string.version, BuildConfig.VERSION_NAME),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    UpdateHint(controller)
    SectionLabel(stringResource(R.string.whats_new))
    Panel { Text(stringResource(R.string.whats_new_text), style = MaterialTheme.typography.bodyMedium) }
    SectionLabel(stringResource(R.string.about_app))
    Panel { Text(stringResource(R.string.about_text), style = MaterialTheme.typography.bodyMedium) }
    val ask = LocalLinkAsker.current
    QuietButton(stringResource(R.string.source_code), onClick = { ask(SOURCE) })
    SectionLabel(stringResource(R.string.licences))
    Licence("Gabarito", R.raw.license_gabarito)
    Licence("Atkinson Hyperlegible Next", R.raw.license_atkinson)
    Licence(stringResource(R.string.third_party_notices_title), R.raw.third_party_notices)
}

@Composable
private fun UpdateHint(controller: NodController) {
    val newer = controller.setup.update.newer ?: return
    Panel(color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
        Text(stringResource(R.string.app_version_available, newer), style = MaterialTheme.typography.bodyMedium)
        val ask = LocalLinkAsker.current
        QuietButton(stringResource(R.string.app_version_get), onClick = { ask("$SOURCE/releases") }, flush = true)
    }
}

/** The public copy of the source. Its releases are the same files as the owner's own. */
private const val SOURCE = "https://github.com/julianrottenberg/watchtide"

@Composable
private fun Licence(name: String, @RawRes file: Int) {
    val resources = LocalResources.current
    var open by rememberSaveable { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    LaunchedEffect(open) {
        if (open && text.isEmpty()) {
            text = withContext(Dispatchers.IO) {
                resources.openRawResource(file).bufferedReader().use { it.readText() }
            }
        }
    }
    Panel(padding = PaddingValues(0.dp)) {
        Text(
            text = name,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.fillMaxWidth().clickable { open = !open }.padding(18.dp),
        )
        if (open) Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 18.dp, end = 18.dp, bottom = 18.dp))
    }
}
