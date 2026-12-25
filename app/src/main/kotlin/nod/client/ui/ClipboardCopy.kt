package nod.client.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import nod.client.logic.ClipboardText

/** Copies Nod content as sensitive with invisible characters removed (APP-5). */
fun copySensitiveText(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    val clip = ClipData.newPlainText(label, ClipboardText.stripInvisible(text))
    clip.description.extras = PersistableBundle().apply {
        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        putBoolean(FROM_THIS_APP, true)
    }
    clearLater = false
    clipboard.setPrimaryClip(clip)
}

/**
 * Takes away what this app copied, once it locks or signs out (APP-5). It looks at the note on the clip, not at
 * its text: reading what another app copied would make Android say that this one pasted it. Android shows an app
 * the clipboard only while it is on the screen. What was copied and carried into another app stays.
 */
fun clearCopied(context: Context) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    val description = clipboard.primaryClipDescription
    // Empty, or the app's window has no focus just now. Then its return to the screen tries once more.
    clearLater = description == null
    if (description?.extras?.getBoolean(FROM_THIS_APP) == true) clipboard.clearPrimaryClip()
}

/** The app's window has the focus again. */
internal fun clearCopiedIfOwed(context: Context) {
    if (clearLater) clearCopied(context)
    clearLater = false
}

private var clearLater = false

/** Notices what was pasted into a secret field and takes it off the clipboard when the field goes (KEY-6). */
internal class PastedSecret(private val system: Clipboard, private val clipboard: ClipboardManager) : Clipboard by system {
    private var read: Pair<String, Long>? = null
    private var pasted: Long? = null

    override suspend fun getClipEntry(): ClipEntry? = system.getClipEntry().also { entry ->
        val data = entry?.clipData ?: return@also
        val text = if (data.itemCount > 0) data.getItemAt(0).text?.toString().orEmpty() else ""
        read = if (text.isBlank()) null else text.trim() to data.description.timestamp
    }

    fun typed(value: String) {
        // Only the change that follows the look at the clipboard can be the paste. The menu looks too.
        val (text, time) = read ?: return
        read = null
        if (text in value) pasted = time
    }

    /** Only the very clip that was pasted. What was copied since has another time. */
    fun forget() {
        if (pasted != null && clipboard.primaryClipDescription?.timestamp == pasted) clipboard.clearPrimaryClip()
        pasted = null
    }
}

private const val FROM_THIS_APP = "nod.client.copied"
