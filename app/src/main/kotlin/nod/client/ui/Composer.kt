package nod.client.ui

import android.Manifest
import android.app.KeyguardManager
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import nod.client.R
import nod.client.data.DraftStore
import nod.client.logic.ClipboardText
import nod.client.logic.ConnectionState
import nod.client.logic.FaceLogic
import nod.client.logic.MentionLogic
import nod.client.logic.Outbox
import nod.client.logic.SecondLook
import nod.client.logic.Wav
import nod.client.model.Bot
import nod.client.ui.components.BarIcon
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SensitiveControl
import nod.client.ui.components.sideSpace
import nod.client.ui.theme.tones

/** Everything the owner sends starts here: one rounded field that grows with what is in it. */
@Composable
internal fun Composer(controller: NodController, botId: String?, bot: Bot?, focus: FocusRequester) {
    val key = DraftStore.chatKey(botId)
    Column(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(start = sideSpace(10.dp), end = sideSpace(10.dp), top = 4.dp, bottom = 10.dp),
    ) {
        ModelIssueBar(controller, botId)
        WaitingBar(controller, botId)
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(Modifier.fillMaxWidth()) {
                controller.reading?.let { ReadingBar(controller, it) }
                controller.replies[key]?.let { ReplyStrip(it) { controller.reply(botId, null) } }
                val uploads = controller.uploads.filter { it.chatKey == key }
                if (uploads.isNotEmpty()) {
                    Column(
                        modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) { 
                        for (upload in uploads) {
                            UploadChip(upload, onRetry = { controller.retryUpload(upload) }) { controller.removeUpload(upload.localId) }
                        }
                    }
                }
                controller.lostFiles[key]?.let { names -> LostFiles(names) { controller.forgetLostFiles(botId) } }
                val recorder = controller.voice.recorder
                if (controller.talk.isIn(key)) {
                    TalkRow(controller)
                } else if (recorder != null && controller.voice.recordingKey == key) {
                    RecordingRow(
                        recorder = recorder,
                        onCancel = controller.voice::cancelRecording,
                        onPause = controller.voice::pauseRecording,
                        onResume = controller.voice::resumeRecording,
                        onSend = { controller.voice.sendRecording(botId) },
                    )
                } else {
                    WritingRow(controller, botId, bot, key, focus)
                }
            }
        }
    }
}

/** Android ended the app while files were in the message. Sending it without a word would leave them out unnoticed. */
@Composable
private fun LostFiles(names: List<String>, onDismiss: () -> Unit) {
    Row(Modifier.padding(start = 18.dp, top = 8.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(R.string.files_lost, names.joinToString(", ") { ClipboardText.mark(it) }),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        BarIcon(R.drawable.ic_close, stringResource(R.string.dismiss_hint), onDismiss)
    }
}

@Composable
private fun ReplyStrip(target: ReplyTarget, onCancel: () -> Unit) {
    Row(Modifier.padding(start = 18.dp, top = 8.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Quote(
            text = target.quote.ifBlank { stringResource(R.string.reply) },
            bar = MaterialTheme.tones.nod,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
            maxLines = 2,
        )
        BarIcon(R.drawable.ic_close, stringResource(R.string.cancel_reply), onCancel)
    }
}

@Composable
private fun WritingRow(controller: NodController, botId: String?, bot: Bot?, key: String, focus: FocusRequester) {
    val text = controller.inputs[key].orEmpty()
    var typed by remember(key) { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    // Text that did not come from the keyboard, such as a draft or an idea, gets the cursor behind it.
    val field = if (typed.text == text) typed else TextFieldValue(text, TextRange(text.length))
    val hint = stringResource(R.string.message_hint_to, if (botId == null) stringResource(R.string.chat_title_nod) else bot?.name.orEmpty())
    val stopLabel = stringResource(R.string.stop_turn)
    // Only Nod's own chat can bring a helper in.
    val mention = if (botId == null && field.selection.collapsed) MentionLogic.openAt(text, field.selection.end) else null
    val offered = MentionLogic.offered(controller.appState?.bots.orEmpty(), mention)
    if (mention != null && offered.isNotEmpty()) {
        MentionList(controller, offered) { chosen ->
            val (next, cursor) = MentionLogic.put(text, mention, chosen.name)
            typed = TextFieldValue(next, TextRange(cursor))
            controller.type(null, next)
        }
    }
    Row(Modifier.padding(4.dp), verticalAlignment = Alignment.Bottom) {
        AddMenu(controller, botId)
        BasicTextField(
            value = field,
            onValueChange = {
                typed = it
                if (it.text != controller.inputs[key].orEmpty()) controller.type(botId, it.text)
            },
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            maxLines = 7,
            modifier = Modifier
                .weight(1f)
                .focusRequester(focus)
                .semantics { if (text.isEmpty()) contentDescription = hint },
            decorationBox = { inner ->
                Box(
                    modifier = Modifier.heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 11.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (text.isEmpty()) {
                        Text(
                            text = hint,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                        )
                    }
                    inner()
                }
            },
        )
        val sendable = controller.canSend(botId)
        val uploading = controller.uploads.any { it.chatKey == key && it.state == UploadState.UPLOADING }
        if (controller.isWorking(botId) && !sendable) {
            val stopping = key in controller.stopping
            FilledIconButton(
                onClick = { controller.stopTurn(botId) },
                enabled = !stopping,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
                modifier = Modifier.size(48.dp).semantics { contentDescription = stopLabel },
            ) {
                if (stopping) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(painterResource(R.drawable.ic_stop), contentDescription = null)
                }
            }
        } else if (controller.canRecord && text.isBlank() && !sendable && !uploading) {
            MicButton(
                onRecord = { controller.voice.startRecording(botId) },
                onRefused = controller::explainMicrophone,
                // The "Voice message" shortcut presses it once, in Nod's own chat.
                pressNow = botId == null && controller.voiceWanted > 0L,
                takePress = controller::takeVoiceWish,
            )
        }
        if (sendable || text.isNotBlank() || uploading || !controller.canRecord) {
            SendButton(enabled = sendable, onClick = { controller.send(botId) })
        }
    }
}

/** The helpers that fit what stands behind the "@". */
@Composable
private fun MentionList(controller: NodController, bots: List<Bot>, onPick: (Bot) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        for (bot in bots) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { onPick(bot) }
                    .heightIn(min = 52.dp)
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ChatFace(controller, bot, FaceLogic.moodOf(bot.status), 32.dp)
                Column(Modifier.weight(1f)) {
                    Text(ClipboardText.mark(bot.name), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (bot.job.isNotBlank()) {
                        Text(
                            text = ClipboardText.mark(bot.job, keepEmoji = true),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun SendButton(enabled: Boolean, onClick: () -> Unit) {
    val label = stringResource(R.string.send)
    FilledIconButton(
        onClick = onClick,
        enabled = enabled,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
        modifier = Modifier.padding(start = 4.dp).size(48.dp).semantics { contentDescription = label },
    ) { Icon(painterResource(R.drawable.ic_arrow_up), contentDescription = null) }
}

/** Asks for the microphone the first time, then does what the button is for. */
@Composable
private fun rememberMicPress(onRecord: () -> Unit, onRefused: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onRecord() else onRefused()
    }
    return {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            onRecord()
        } else {
            ask.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}

@Composable
private fun MicButton(
    onRecord: () -> Unit,
    onRefused: () -> Unit,
    pressNow: Boolean = false,
    takePress: () -> Boolean = { false },
) {
    val context = LocalContext.current
    val press = rememberMicPress(onRecord, onRefused)
    LaunchedEffect(pressNow) {
        if (!pressNow) return@LaunchedEffect
        // Never below the lock screen, whatever started the app. A wish that gets too old is dropped.
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        withTimeoutOrNull(NodController.VOICE_WISH_MS) { while (keyguard.isDeviceLocked) delay(200) }
        if (takePress() && !keyguard.isDeviceLocked) press()
    }
    BarIcon(R.drawable.ic_mic, stringResource(R.string.record_voice), onClick = press)
}

@Composable
private fun AddMenu(controller: NodController, botId: String?) {
    var open by remember { mutableStateOf(false) }
    var asked by remember { mutableStateOf<CameraApp?>(null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    val handovers = LocalHandovers.current
    val talk = rememberMicPress({ controller.talk.start(botId) }, controller::explainMicrophone)
    val take = { app: CameraApp ->
        val request = controller.camera.begin(botId, app)
        if (request == null || !handovers.camera(request)) controller.explainCamera()
    }
    val onPicked = { uris: List<android.net.Uri> -> uris.forEach { controller.upload(botId, it) } }
    Box {
        BarIcon(R.drawable.ic_add, stringResource(R.string.add_attachment), onClick = { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = MaterialTheme.shapes.medium) {
            MenuLine(R.drawable.ic_image, stringResource(R.string.attach_picture)) {
                open = false
                handovers.pickPhotos(onPicked)
            }
            MenuLine(R.drawable.ic_camera, stringResource(R.string.take_photo)) {
                open = false
                val app = controller.camera.find()
                when {
                    app == null -> controller.explainCamera()
                    controller.camera.isNew(app) -> asked = app
                    else -> take(app)
                }
            }
            MenuLine(R.drawable.ic_attach_file, stringResource(R.string.attach_file)) {
                open = false
                handovers.pickDocuments(onPicked)
            }
            MenuLine(R.drawable.ic_folder, stringResource(R.string.attach_from_nod)) {
                open = false
                picking = true
            }
            if (controller.canRecord) {
                MenuLine(R.drawable.ic_volume_up, stringResource(R.string.talk_start)) {
                    open = false
                    talk()
                }
            }
        }
    }
    if (picking) NodFilePicker(controller, onPick = { controller.attach(botId, it) }, onClose = { picking = false })
    asked?.let { app ->
        ConfirmDialog(
            title = stringResource(R.string.camera_title, app.label),
            text = stringResource(R.string.camera_text, app.label, app.packageName),
            action = stringResource(R.string.take_photo),
            onConfirm = {
                controller.setCameraApp(app.packageName)
                take(app)
            },
            onClose = { asked = null },
        )
    }
}

@Composable
private fun RecordingRow(recorder: VoiceRecorder, onCancel: () -> Unit, onPause: () -> Unit, onResume: () -> Unit, onSend: () -> Unit) {
    var deleting by remember(recorder) { mutableStateOf(false) }
    if (deleting) {
        ConfirmDialog(
            title = stringResource(R.string.recording_delete_title),
            text = stringResource(R.string.recording_delete_text),
            action = stringResource(R.string.files_delete),
            danger = true,
            onConfirm = onCancel,
            onClose = { deleting = false },
        )
    }
    val levels = remember(recorder) { mutableStateListOf<Float>() }
    LaunchedEffect(recorder, recorder.running) {
        while (recorder.running) {
            levels += recorder.loudness
            if (levels.size > LEVELS) levels.removeAt(0)
            delay(90)
        }
    }
    val label = stringResource(if (recorder.running) R.string.recording else R.string.recording_paused)
    val full = recorder.millis >= Wav.millisOf(Wav.MAX_DATA_BYTES)
    // A screen that goes dark would end the recording in the middle of a sentence.
    val awake = if (recorder.running) Modifier.keepScreenOn() else Modifier
    Row(awake.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
        BarIcon(R.drawable.ic_delete, stringResource(R.string.recording_discard), onClick = {
            // A few seconds are said again quickly. More than that goes only after a yes.
            if (recorder.millis < SHORT_RECORDING_MS) onCancel() else {
                onPause()
                deleting = true
            }
        })
        val bars = MaterialTheme.colorScheme.primary
        Canvas(Modifier.weight(1f).height(32.dp).semantics { contentDescription = label }) {
            val step = size.width / LEVELS
            levels.forEachIndexed { index, level ->
                val x = size.width - step * (levels.size - index - 0.5f)
                val half = (size.height / 2) * (0.1f + 0.9f * level.coerceIn(0f, 1f))
                drawLine(
                    color = bars,
                    start = Offset(x, size.height / 2 - half),
                    end = Offset(x, size.height / 2 + half),
                    strokeWidth = step * 0.55f,
                    cap = StrokeCap.Round,
                )
            }
        }
        Column(Modifier.padding(horizontal = 12.dp), horizontalAlignment = Alignment.End) {
            Text(Wav.clock(recorder.millis), style = MaterialTheme.typography.labelLarge)
            if (!recorder.running) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (recorder.running) {
            BarIcon(R.drawable.ic_pause, stringResource(R.string.recording_pause), onPause)
        } else if (!full) {
            BarIcon(R.drawable.ic_mic, stringResource(R.string.recording_resume), onResume)
        }
        SendButton(enabled = true, onClick = onSend)
    }
}

/** What Nod has not got yet, once it can be reached again. Nothing goes out without this tap (ACT-10). */
@Composable
private fun WaitingBar(controller: NodController, botId: String?) {
    val waiting = Outbox.forChat(controller.outbox, botId).count { it.failed }
    // A single message has its own button right above.
    if (waiting < 2 || controller.connectionState !is ConnectionState.Connected || controller.storedChatsAt != null) return
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = pluralStringResource(R.plurals.waiting_to_send, waiting, waiting),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.weight(1f),
        )
        SensitiveControl { guard ->
            QuietButton(stringResource(R.string.send_waiting), guard = guard, onClick = { controller.sendWaiting(botId) })
        }
    }
}

/** Something happened since the message was written, so the owner says once more that it should go out. */
@Composable
internal fun StillSendDialog(controller: NodController) {
    val asked = controller.stillSend ?: return
    val reason = stringResource(
        when (asked.look) {
            SecondLook.NEW_CHAT -> R.string.still_send_new_chat
            SecondLook.OPEN_QUESTION -> R.string.still_send_question
            SecondLook.NEWER_ANSWER -> R.string.still_send_answer
            SecondLook.OLD -> R.string.still_send_old
        },
    )
    ConfirmDialog(
        title = stringResource(R.string.still_send_title),
        text = reason,
        action = stringResource(R.string.still_send_yes),
        onConfirm = { controller.sendAnyway(asked) },
        onClose = { controller.stillSend = null },
    )
}

/** "/clear" starts the chat afresh for good, so the owner says yes to it first (ACT-8). */
@Composable
internal fun ClearDialog(controller: NodController) {
    if (!controller.clearAsked) return
    ConfirmDialog(
        title = stringResource(R.string.clear_chat_title),
        text = stringResource(R.string.clear_chat_text),
        action = stringResource(R.string.clear_chat_action),
        onConfirm = controller::clearChat,
        onClose = { controller.clearAsked = false },
    )
}

private const val SHORT_RECORDING_MS = 5_000
private const val LEVELS = 44
