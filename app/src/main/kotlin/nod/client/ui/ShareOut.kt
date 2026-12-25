package nod.client.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.lifecycle.viewModelScope
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nod.client.ShareActivity
import nod.client.data.OutgoingFile
import nod.client.data.OutgoingFiles
import nod.client.logic.ArtifactBrowserLogic
import nod.client.logic.AttachmentLogic
import nod.client.logic.CalendarTime
import nod.client.logic.ClipboardText
import nod.client.logic.ContactLogic
import nod.client.logic.GeoPlace
import nod.client.model.Artifact

/** Hands a file from Nod to another app through Android's share sheet, without a readable copy on the disk (CON-6). */
class ShareOut internal constructor(private val nod: NodController, private val context: Context) {
    /** The id of the file that is being fetched. */
    var fetching by mutableStateOf<String?>(null)
        private set
    private var limit: Job? = null

    /** Counts the ends, so a file that is still being fetched at one is not offered after it. */
    private var ends = 0

    /** The request for the share sheet, or null when the file could not be fetched. */
    internal suspend fun request(artifact: Artifact): Intent? {
        if (fetching != null) return null
        val type = AttachmentLogic.shareType(artifact.mimeType) ?: return null
        fetching = artifact.id
        val before = ends
        val target = OutgoingFiles.place(context)
        var kept = false
        try {
            nod.library.downloadSound(artifact, target).onFailure {
                nod.notice = it.message
                return null
            }
            if (before != ends) return null
            val name = AttachmentLogic.sanitizeFileName(artifact.name.ifBlank { ArtifactBrowserLogic.displayTitle(artifact) })
            val uri = OutgoingFiles.offer(context, OutgoingFile(target, name, type, target.length))
            kept = true
            limit?.cancel()
            limit = nod.viewModelScope.launch {
                delay(OutgoingFile.LIMIT_MS)
                OutgoingFiles.drop(context, uri)
            }
            val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // The share sheet passes the right to read on only for what stands here.
            send.clipData = ClipData.newRawUri("", uri)
            return chooser(context, send)
        } finally {
            fetching = null
            if (!kept) target.delete()
        }
    }

    fun drop() {
        ends++
        limit?.cancel()
        OutgoingFiles.drop(context)
    }
}

private fun chooser(context: Context, send: Intent): Intent = Intent.createChooser(send, null)
    .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, ShareActivity::class.java)))

/** Words from a chat for another app, without the characters nobody sees. */
internal fun shareText(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, ClipboardText.stripInvisible(text))
    start(context, chooser(context, send))
}

/** False when the phone has no app for it. */
internal fun start(context: Context, intent: Intent): Boolean = try {
    context.startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

internal fun mailIntent(uri: String): Intent = Intent(Intent.ACTION_SENDTO, uri.toUri())

/** Shows the number in the phone app. The call itself is the owner's tap there. */
internal fun dialIntent(number: String): Intent = Intent(Intent.ACTION_DIAL, ContactLogic.phoneUri(number).toUri())

internal fun mapIntent(place: GeoPlace): Intent = Intent(Intent.ACTION_VIEW, ContactLogic.geoUri(place).toUri())

/** Opens the calendar's own form. Nothing is entered before the owner saves it there. */
internal fun calendarIntent(time: CalendarTime, title: String, detail: String, zone: ZoneId = ZoneId.systemDefault()): Intent {
    // Calendars read a whole day in UTC.
    val used = if (time.allDay) ZoneOffset.UTC else zone
    val start = time.start.atZone(used)
    val end = (time.end ?: if (time.allDay) time.start.plusDays(1) else time.start.plusHours(1)).atZone(used)
    return Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.Events.TITLE, ClipboardText.stripInvisible(title))
        .putExtra(CalendarContract.Events.DESCRIPTION, ClipboardText.stripInvisible(detail))
        .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, time.allDay)
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start.toInstant().toEpochMilli())
        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end.toInstant().toEpochMilli())
}
