package nod.client.data

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import nod.client.logic.AttachmentLogic
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

data class CachedAttachment(
    val file: File,
    val name: String,
    val mimeType: String,
    val size: Long,
)

/** Copies a picker result into the app's private cache without holding the whole file in memory. */
object AttachmentFiles {
    private const val BUFFER_SIZE = 64 * 1024

    fun cacheDir(context: Context): File =
        File(context.cacheDir, "attachments").apply { mkdirs() }

    fun displayName(context: Context, uri: Uri): String {
        var queried: String? = null
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) queried = cursor.getString(index)
                }
            }
        }
        val mime = mimeType(context, uri)
        return AttachmentLogic.nameWithExtension(queried?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment, mime)
    }

    fun mimeType(context: Context, uri: Uri): String =
        AttachmentLogic.safeMimeType(runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: "")

    private fun declaredSize(context: Context, uri: Uri): Long? {
        var queried: Long? = null
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (index >= 0 && !cursor.isNull(index)) queried = cursor.getLong(index)
                }
            }
        }
        return queried
    }

    /**
     * Copies into [dir] under a random name, and stops at [limit] bytes or when [signal] says so.
     * [output] opens the new file, for a copy that is encrypted from the first byte.
     */
    fun copyToCache(
        context: Context,
        uri: Uri,
        dir: File = cacheDir(context),
        limit: Long = AttachmentLogic.MAX_UPLOAD_BYTES,
        signal: CancellationSignal? = null,
        output: (File) -> OutputStream = { it.outputStream() },
    ): CachedAttachment {
        val name = displayName(context, uri)
        val mime = mimeType(context, uri)
        val knownSize = declaredSize(context, uri)
        if (knownSize != null && knownSize > limit) {
            throw IllegalArgumentException("File is too large")
        }
        val target = File(dir, UUID.randomUUID().toString())
        var total = 0L
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Can't read file")
            input.use { source ->
                signal?.setOnCancelListener { runCatching { source.close() } }
                output(target).use { sink ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        signal?.throwIfCanceled()
                        val read = source.read(buffer)
                        if (read == -1) break
                        total += read
                        if (total > limit) {
                            throw IllegalArgumentException("File is too large")
                        }
                        sink.write(buffer, 0, read)
                    }
                }
            }
            AttachmentLogic.validateUploadSize(total)
            return CachedAttachment(target, name, mime, total)
        } catch (error: Exception) {
            target.delete()
            throw error
        }
    }

    fun delete(file: File) {
        runCatching { file.delete() }
    }
}
