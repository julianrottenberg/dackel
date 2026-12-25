package nod.client.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.withContext
import nod.client.R
import nod.client.data.AppSettings
import nod.client.data.ColorChoice
import nod.client.data.LockAfter
import nod.client.data.ThemeChoice
import nod.client.logic.ConnectionState
import nod.client.logic.Moments
import nod.client.logic.NotificationLogic
import nod.client.logic.NotificationRouting
import nod.client.logic.VisibleChat
import nod.client.notify.NotificationPoster
import nod.client.ui.components.QuietButton
import nod.client.ui.theme.NodTheme
import nod.client.ui.theme.tones

@Composable
fun NodApp(
    controller: NodController,
    onOpenLogin: (String) -> Unit,
    onNotificationsRequested: () -> Unit,
) {
    val settings = controller.settings
    val lock = appLock
    val ownerCheck = rememberOwnerCheck()
    val secure = ownerCheck.isPossible()
    LaunchedEffect(settings, secure, controller.sampleMode) {
        lock.configure(settings, secure, controller.sampleMode)
    }
    val lockable = settings?.isValid() == true && settings.lockAfter != LockAfter.NEVER && secure && !controller.sampleMode
    val locked = settings != null && lockable && lock.locked
    LaunchedEffect(locked) {
        if (locked) controller.left()
    }
    val dark = when (settings?.theme ?: ThemeChoice.SYSTEM) {
        ThemeChoice.SYSTEM -> isSystemInDarkTheme()
        ThemeChoice.LIGHT -> false
        ThemeChoice.DARK -> true
    }
    val welcome = settings != null && !settings.isValid() && !controller.sampleMode
    val activity = LocalActivity.current
    SideEffect {
        val window = activity?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, window.decorView).apply {
            // The first screen is pine at the top in both themes.
            isAppearanceLightStatusBars = !dark && !welcome
            isAppearanceLightNavigationBars = !dark
        }
    }

    val blocked = blocksScreenshots(settings, welcome, controller.route, locked)
    SideEffect {
        (activity as? SecureActivity)?.apply {
            blockScreenshots(blocked)
            drawn(covered = settings == null || locked)
        }
    }

    // Connected while the app is on the screen. Notifications have a connection of their own.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val usable = settings?.isValid() == true && !controller.sampleMode && !locked
    LaunchedEffect(usable, settings?.serverUrl, settings?.token) {
        if (usable) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { controller.stayConnected() }
    }
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                // Turning the phone is not leaving the app.
                if (activity?.isChangingConfigurations != true) controller.left()
            }
        }
    }
    // At once and in order: a chat that is on the screen again right away looks for unread answers anew.
    LifecycleStartEffect(controller) {
        onStopOrDispose { if (activity?.isChangingConfigurations != true) controller.unread.left() }
    }
    LaunchedEffect(controller.requestedChat, settings == null, locked) {
        val chat = controller.requestedChat ?: return@LaunchedEffect
        if (settings == null || locked) return@LaunchedEffect
        if (settings.isValid()) controller.openChatFromOutside(chat.takeUnless { it == NotificationLogic.MAIN_CHAT })
        controller.requestedChat = null
    }
    // A chat on the screen takes its notifications away, and gets no new ones while the app is in front.
    // An old message found by search shows no new ones, so it counts as no chat.
    val context = LocalContext.current
    LaunchedEffect(controller.requestedShortcut, settings == null, locked) {
        val shortcut = controller.requestedShortcut ?: return@LaunchedEffect
        if (settings == null || locked) return@LaunchedEffect
        if (settings.isValid() || controller.sampleMode) controller.openShortcut(shortcut)
        controller.requestedShortcut = null
    }
    LaunchedEffect(controller.requestedTask, settings == null, locked) {
        val tap = controller.requestedTask ?: return@LaunchedEffect
        if (settings == null || locked) return@LaunchedEffect
        if (settings.isValid()) controller.setup.tasks.openFromOutside(tap)
        controller.requestedTask = null
    }
    // Another app shared something. It waits on its page until the owner picks a chat or cancels.
    LaunchedEffect(controller.requestedShare, settings == null, locked) {
        val shared = controller.requestedShare ?: return@LaunchedEffect
        if (settings == null || locked) return@LaunchedEffect
        if (settings.isValid() || controller.sampleMode) controller.sharing.show(shared) else controller.sharing.drop(shared)
        controller.requestedShare = null
    }
    // The icon's shortcuts follow the setup, the Tasks tab and the language.
    val offerShortcuts = settings != null && (settings.isValid() || controller.sampleMode)
    val language = LocalConfiguration.current.locales[0]
    LaunchedEffect(offerShortcuts, settings?.tasksTab, language) {
        if (settings == null) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            if (offerShortcuts) AppShortcuts.publish(context, settings.tasksTab) else AppShortcuts.clear(context)
        }
    }
    val reading = (controller.route as? Route.Chat)
        ?.takeIf { it.messageId == null && settings != null && !welcome && !locked && controller.storedChatsAt == null }
        ?.let { NotificationRouting.chatKeyOf(it.botId) }
    LaunchedEffect(reading) {
        val key = reading ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            VisibleChat.show(key)
            try {
                // The first time, this makes and saves the install's tag key: off the main thread.
                withContext(Dispatchers.IO) { NotificationPoster.clearChat(context, key) }
                kotlinx.coroutines.awaitCancellation()
            } finally {
                VisibleChat.hide(key)
            }
        }
    }
    BackHandler(enabled = !locked && controller.stack.size > 1, onBack = controller::back)
    val saved = rememberSaveableStateHolder()

    CompositionLocalProvider(LocalHandovers provides rememberHandovers(controller)) {
        NodTheme(
            darkTheme = dark,
            colors = settings?.colors ?: ColorChoice.PINE,
            pureBlack = settings?.pureBlack == true,
        ) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                PrivateKeyboard {
                    when {
                        settings == null -> Unit
                        locked -> AppLockScreen(lock)
                        welcome -> LinkHost(controller) { WelcomeScreen(controller, onNotificationsRequested) }
                        else -> LinkHost(controller) { Pages(controller, onOpenLogin, onNotificationsRequested, saved) }
                    }
                }
            }
        }
    }
}

/** Pages with a key, a password or another app's content never end up in a picture. For the rest the owner decides (DAT-4). */
internal fun blocksScreenshots(settings: AppSettings?, welcome: Boolean, route: Route, locked: Boolean = false): Boolean =
    settings == null || welcome || locked || settings.blockScreenshots ||
        route is Route.Browser || route == Route.Share || route == Route.Page(SettingsPage.CONNECTION) || (route is Route.Setup && route.page.secret) ||
        // The key of the speech service is typed there.
        (settings.aloudOnline && route == Route.Page(SettingsPage.ALOUD))

private data class Place(val depth: Int, val route: Route) {
    val key: String get() = "$depth:$route"
}

@Composable
private fun Pages(
    controller: NodController,
    onOpenLogin: (String) -> Unit,
    onNotificationsRequested: () -> Unit,
    saved: SaveableStateHolder,
) {
    val stack = controller.stack
    val keys = stack.mapIndexed { depth, route -> Place(depth, route).key }
    val known = remember { mutableSetOf<String>() }
    // A page that was closed starts fresh the next time. The tabs keep their place.
    LaunchedEffect(keys) {
        for (gone in known - keys.toSet()) if (!gone.startsWith("1:") || "(" in gone) saved.removeState(gone)
        known.retainAll(keys.toSet())
        known += keys
    }
    AnimatedContent(
        targetState = Place(stack.lastIndex, stack.last()),
        transitionSpec = { pageChange(initialState, targetState) },
        contentKey = { it.key },
        label = "page",
    ) { place ->
        saved.SaveableStateProvider(place.key) {
            Page(controller, place.route, onOpenLogin, onNotificationsRequested)
        }
    }
}

/** Opening slides in from the right and back slides out again. The tabs change at once. */
private fun pageChange(from: Place, to: Place): ContentTransform = when {
    from.route is Route.Tab && to.route is Route.Tab -> EnterTransition.None togetherWith ExitTransition.None
    to.depth >= from.depth ->
        (slideInHorizontally(tween(220)) { it / 6 } + fadeIn(tween(180))) togetherWith fadeOut(tween(90))
    else -> fadeIn(tween(160)) togetherWith (slideOutHorizontally(tween(200)) { it / 6 } + fadeOut(tween(140)))
}

@Composable
private fun Page(
    controller: NodController,
    route: Route,
    onOpenLogin: (String) -> Unit,
    onNotificationsRequested: () -> Unit,
) {
    when (route) {
        Route.Chats -> ChatListScreen(controller, onOpenLogin)
        Route.Tasks -> TasksScreen(controller, onOpenLogin)
        Route.Files -> FilesScreen(controller)
        Route.Settings -> SettingsScreen(controller)
        is Route.Browser -> BrowserScreen(controller, route.askId)
        is Route.Chat -> ChatScreen(controller, route, onOpenLogin)
        is Route.Search -> SearchScreen(controller, route.botId)
        Route.SearchAll -> SearchScreen(controller, botId = null, everywhere = true)
        is Route.File -> FileScreen(controller, route.artifact)
        is Route.Page -> SettingsPageScreen(controller, route.page, onOpenLogin, onNotificationsRequested)
        is Route.Words -> WordsScreen(controller, route)
        is Route.Steps -> StepsScreen(controller, route)
        is Route.Task -> TaskScreen(controller, route.id)
        is Route.Prepared -> PreparedScreen(controller, route.id)
        Route.Share -> ShareScreen(controller)
        is Route.Schedule -> ScheduleScreen(controller)
        is Route.Setup -> when (route.page) {
            SetupPage.MEMORY -> MemoryScreen(controller)
            SetupPage.NOTE -> NoteScreen(controller)
            SetupPage.SKILL -> SkillScreen(controller)
            SetupPage.VAULT -> VaultScreen(controller)
            SetupPage.VAULT_ENTRY -> VaultEntryScreen(controller)
            SetupPage.APPS -> AppsScreen(controller)
            SetupPage.APP_SIGN_IN -> AppSignInScreen(controller)
            SetupPage.CHANNELS -> ChannelsScreen(controller)
            SetupPage.TELEGRAM -> TelegramScreen(controller)
            SetupPage.USAGE -> UsageScreen(controller)
            SetupPage.ACTIONS -> ActionsScreen(controller)
            SetupPage.AGENTS -> AgentsScreen(controller)
            SetupPage.AGENT -> AgentScreen(controller)
            SetupPage.MODELS -> ModelsScreen(controller)
            SetupPage.MODEL_KEY -> ModelKeyScreen(controller)
            SetupPage.NOD -> NodPreferencesScreen(controller)
        }
    }
}

@Composable
internal fun NodBottomBar(controller: NodController) {
    val waiting = controller.appState?.tasks.orEmpty().count { it.needsYou }
    val density = LocalDensity.current
    // A quarter of the width is all a label has. Past this size even the shortest word fills it.
    val fitting = Density(density.density, density.fontScale.coerceAtMost(1.6f))
    CompositionLocalProvider(LocalDensity provides fitting) {
        NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            BarTab(controller, Route.Chats, R.drawable.ic_chats, stringResource(R.string.tab_chats))
            // A hidden tab still shows while the owner is on it, so the bar never loses its place.
            val settings = controller.settings
            if (settings?.tasksTab != false || controller.route == Route.Tasks) {
                BarTab(controller, Route.Tasks, R.drawable.ic_tasks, stringResource(R.string.tab_tasks), waiting)
            }
            if (settings?.filesTab != false || controller.route == Route.Files) {
                BarTab(controller, Route.Files, R.drawable.ic_folder, stringResource(R.string.files_title))
            }
            BarTab(controller, Route.Settings, R.drawable.ic_settings, stringResource(R.string.settings))
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.BarTab(
    controller: NodController,
    tab: Route.Tab,
    icon: Int,
    label: String,
    count: Int = 0,
) {
    NavigationBarItem(
        selected = controller.route == tab,
        onClick = { controller.open(tab) },
        icon = {
            BadgedBox(
                badge = {
                    if (count > 0) {
                        Badge(
                            containerColor = MaterialTheme.tones.nod,
                            contentColor = MaterialTheme.tones.nodInk,
                        ) { Text(count.toString()) }
                    }
                },
            ) { Icon(painterResource(icon), contentDescription = null) }
        },
        label = {
            val size = LocalTextStyle.current.fontSize
            Text(label, maxLines = 1, autoSize = TextAutoSize.StepBased(minFontSize = (11f / LocalDensity.current.fontScale).sp, maxFontSize = size, stepSize = 0.5.sp))
        },
        colors = NavigationBarItemDefaults.colors(
            selectedIconColor = MaterialTheme.colorScheme.onPrimary,
            selectedTextColor = MaterialTheme.colorScheme.onSurface,
            indicatorColor = MaterialTheme.colorScheme.primary,
            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
    )
}

/** Shows what went wrong or what was done, once, above the bottom bar or the composer. */
@Composable
internal fun NoticeHost(controller: NodController) {
    val host = remember { SnackbarHostState() }
    LaunchedEffect(controller) {
        snapshotFlow { controller.notice }.filterNotNull().collect { notice ->
            controller.notice = null
            host.showSnackbar(notice)
        }
    }
    SnackbarHost(host) { data ->
        Snackbar(
            snackbarData = data,
            shape = MaterialTheme.shapes.medium,
            containerColor = MaterialTheme.colorScheme.inverseSurface,
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        )
    }
}

@Composable
internal fun connectionWord(state: ConnectionState): String = when (state) {
    ConnectionState.NotSetUp -> stringResource(R.string.connection_not_set_up)
    ConnectionState.Connecting -> stringResource(R.string.connecting_tailscale)
    ConnectionState.Connected -> stringResource(R.string.status_connected)
    ConnectionState.NeedsSignIn -> stringResource(R.string.tailscale_sign_in)
    is ConnectionState.Failed -> stringResource(R.string.status_offline)
}

/** While older content is on the screen: why it may be out of date. */
@Composable
internal fun ConnectionBanner(controller: NodController, modifier: Modifier = Modifier) {
    val state = controller.connectionState
    val stored = controller.storedChatsAt
    if (stored == null && (controller.appState == null || state is ConnectionState.Connected || state is ConnectionState.NotSetUp)) return
    // Connected to the tailnet is not enough: these chats are from the phone until Nod itself has answered.
    val shown = if (stored != null && state is ConnectionState.Connected) ConnectionState.Connecting else state
    val words = listOfNotNull(
        stored?.let { stringResource(R.string.stored_chats_at, Moments.full(it, dayWords())) },
        (shown as? ConnectionState.Failed)?.reason ?: connectionWord(shown),
    ).joinToString("\n")
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = words,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f).padding(vertical = 14.dp),
            )
            when {
                controller.refreshing || shown is ConnectionState.Connecting ->
                    CircularProgressIndicator(Modifier.padding(14.dp).size(20.dp), strokeWidth = 2.dp)
                state is ConnectionState.NeedsSignIn -> QuietButton(
                    stringResource(R.string.settings),
                    onClick = { controller.open(Route.Page(SettingsPage.CONNECTION)) },
                )
                else -> QuietButton(stringResource(R.string.retry), onClick = controller::refreshByHand)
            }
        }
    }
}
