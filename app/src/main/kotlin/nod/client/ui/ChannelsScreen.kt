package nod.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.logic.FaceMood
import nod.client.logic.Moments
import nod.client.model.ChannelSetup
import nod.client.model.ChannelState
import nod.client.model.Channels
import nod.client.ui.components.EmptyPage
import nod.client.ui.components.MainButton
import nod.client.ui.components.Panel
import nod.client.ui.components.Pill
import nod.client.ui.components.QuietButton
import nod.client.ui.theme.tones

internal fun channelName(provider: String): String = when (provider) {
    "telegram" -> "Telegram"
    "whatsapp" -> "WhatsApp"
    else -> provider.replaceFirstChar { it.titlecase() }
}

/** Other ways to write to Nod. */
@Composable
internal fun ChannelsScreen(controller: NodController) {
    val setup = controller.setup
    LaunchedEffect(Unit) { setup.channels.load() }
    SetupFrame(controller, stringResource(R.string.channels_title)) { padding ->
        DeskBody(setup.channels, Modifier.padding(padding)) { channels ->
            SetupColumn(PaddingValues()) { ChannelList(controller, channels) }
        }
    }
}

@Composable
private fun ChannelList(controller: NodController, channels: Channels) {
    NotePanel(stringResource(R.string.channels_warning))
    if (!channels.ready) NotePanel(stringResource(R.string.channels_not_ready))
    for (channel in channels.items) ChannelPanel(controller, channel, channels.ready)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChannelPanel(controller: NodController, channel: ChannelSetup, ready: Boolean) {
    val setup = controller.setup
    val colors = MaterialTheme.colorScheme
    var leaving by remember { mutableStateOf(false) }
    val busy = channel.provider in setup.channels.busy
    val telegram = channel.provider == "telegram"
    val name = channelName(channel.provider)
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                modifier = Modifier.size(44.dp).background(colors.secondaryContainer, MaterialTheme.shapes.small),
                contentAlignment = Alignment.Center,
            ) { Icon(painterResource(R.drawable.ic_channels), contentDescription = null, tint = colors.onSecondaryContainer) }
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                val account = channel.accountHandle.ifBlank { channel.accountName }.ifBlank { channel.pairedUser }
                if (account.isNotBlank()) Text(account, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            StatePill(channel.state)
        }
        val line = channelLine(channel)
        if (line.isNotBlank()) {
            Text(line, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (channel.managed) {
                if (channel.enabled) QuietButton(stringResource(R.string.reconnect), onClick = { setup.reconnect(channel.provider) }, enabled = !busy, flush = true)
            } else if (!channel.enabled) {
                if (telegram) MainButton(stringResource(R.string.connect), onClick = setup::openTelegram, enabled = ready, busy = busy)
            } else {
                if (telegram && channel.state == ChannelState.UNFINISHED) {
                    MainButton(stringResource(R.string.channel_finish), onClick = setup::openTelegram, busy = busy)
                } else {
                    QuietButton(stringResource(R.string.reconnect), onClick = { setup.reconnect(channel.provider) }, enabled = !busy, flush = true)
                }
                QuietButton(stringResource(R.string.disconnect), onClick = { leaving = true }, enabled = !busy, color = colors.error)
            }
        }
    }
    if (leaving) {
        ConfirmDialog(
            title = stringResource(R.string.apps_disconnect_title, name),
            text = stringResource(R.string.channel_disconnect_text, name),
            action = stringResource(R.string.disconnect),
            onConfirm = { setup.disconnectChannel(channel.provider) },
            onClose = { leaving = false },
            danger = true,
        )
    }
}

@Composable
private fun StatePill(state: ChannelState) {
    val tones = MaterialTheme.tones
    val colors = MaterialTheme.colorScheme
    val word = when (state) {
        ChannelState.OFF -> R.string.channel_off
        ChannelState.UNFINISHED -> R.string.channel_unfinished
        ChannelState.CONNECTING -> R.string.channel_connecting
        ChannelState.FAILED -> R.string.channel_failed
        ChannelState.ON -> R.string.channel_on
    }
    val (back, front) = when (state) {
        ChannelState.ON -> tones.goodContainer to tones.onGoodContainer
        ChannelState.UNFINISHED -> tones.nod to tones.nodInk
        ChannelState.FAILED -> colors.errorContainer to colors.onErrorContainer
        ChannelState.OFF, ChannelState.CONNECTING -> colors.surfaceContainerHighest to colors.onSurface
    }
    Pill(stringResource(word), back, front)
}

@Composable
private fun channelLine(channel: ChannelSetup): String {
    val last = Moments.full(channel.lastMessageAt, dayWords())
    return when {
        channel.problem.isNotBlank() -> channel.problem
        channel.managed -> stringResource(R.string.channel_managed)
        channel.state == ChannelState.ON && last.isNotBlank() -> stringResource(R.string.channel_last, last)
        channel.state == ChannelState.ON -> stringResource(R.string.channel_no_message)
        channel.provider == "telegram" && channel.state == ChannelState.UNFINISHED -> stringResource(R.string.telegram_unfinished)
        channel.provider == "telegram" && channel.state == ChannelState.OFF -> stringResource(R.string.telegram_about)
        channel.provider == "whatsapp" && channel.state != ChannelState.CONNECTING -> stringResource(R.string.whatsapp_about)
        else -> ""
    }
}

/** Connecting a Telegram bot: make one, hand Nod its token, then say hello from the owner's account. */
@Composable
internal fun TelegramScreen(controller: NodController) {
    val setup = controller.setup
    val ask = LocalLinkAsker.current
    val check = rememberOwnerCheck()
    val title = stringResource(R.string.telegram_check)
    val known = setup.channels.data?.items?.firstOrNull { it.provider == "telegram" }?.enabled == true
    val busy = "telegram" in setup.channels.busy
    val safe = check.isPossible()
    // Whoever is linked here can answer for the owner. Without a screen lock nothing is linked.
    val sure = { action: () -> Unit -> if (controller.sampleMode) action() else check.ask(title, action) }
    SetupFrame(controller, "Telegram") { padding ->
        if (!safe && !controller.sampleMode) {
            Box(Modifier.fillMaxSize().padding(padding)) {
                EmptyPage(FaceMood.NEEDS_YOU, stringResource(R.string.vault_no_lock_title), stringResource(R.string.telegram_no_lock_text))
            }
            return@SetupFrame
        }
        SetupColumn(padding) {
            val link = setup.telegramLink
            if (link.isNotBlank()) {
                Panel(color = MaterialTheme.tones.ask, contentColor = MaterialTheme.tones.onAsk) {
                    Text(stringResource(R.string.telegram_hello), style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = stringResource(R.string.telegram_hello_text),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                    )
                    MainButton(stringResource(R.string.telegram_open), onClick = { ask(link) })
                }
                MainButton(stringResource(R.string.done), onClick = controller::back, modifier = Modifier.fillMaxWidth())
                return@SetupColumn
            }
            if (known) {
                Text(stringResource(R.string.telegram_unfinished), style = MaterialTheme.typography.bodyMedium)
                setup.telegramError?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
                MainButton(
                    text = stringResource(R.string.telegram_new_link),
                    onClick = { sure(setup::pairTelegram) },
                    busy = busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                return@SetupColumn
            }
            Text(stringResource(R.string.telegram_steps), style = MaterialTheme.typography.bodyMedium)
            QuietButton(stringResource(R.string.telegram_botfather), onClick = { ask("https://t.me/BotFather") }, flush = true)
            SecretField(
                value = setup.telegramToken,
                label = stringResource(R.string.telegram_token),
                hint = stringResource(R.string.telegram_token_hint),
                problem = setup.telegramError,
                exact = true,
                onChange = {
                    setup.telegramToken = it
                    setup.telegramError = null
                },
            )
            MainButton(
                text = stringResource(R.string.connect),
                onClick = { sure(setup::connectTelegram) },
                enabled = setup.telegramToken.isNotBlank(),
                busy = busy,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
