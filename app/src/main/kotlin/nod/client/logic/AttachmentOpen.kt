package nod.client.logic

import android.content.Intent
import android.net.Uri

object AttachmentOpen {
    fun viewIntent(uri: Uri, mimeType: String): Intent =
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, AttachmentLogic.safeMimeType(mimeType))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
}
