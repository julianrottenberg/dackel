package nod.client.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.os.SystemClock
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

/** A file another app may read for a while. It lies encrypted in the cache and is decrypted as it is read. */
class OutgoingFile(internal val sealed: VoiceFile, val name: String, val mimeType: String, val size: Long) {
    internal val token: String = UUID.randomUUID().toString()

    private val until = SystemClock.elapsedRealtime() + LIMIT_MS

    @Volatile
    private var ended = false

    /** Asked at every read, so the end also holds while the app's own clock is held up. */
    internal val open: Boolean get() = !ended && SystemClock.elapsedRealtime() < until

    internal fun end() {
        ended = true
    }

    internal companion object {
        const val LIMIT_MS = 10 * 60_000L
    }
}

/** The one file that is being shared right now (CON-6). The next one, ten minutes or signing out ends it. */
object OutgoingFiles {
    const val FOLDER = "outgoing"

    @Volatile
    private var current: OutgoingFile? = null

    fun place(context: Context): VoiceFile = VoiceFile(File(File(context.cacheDir, FOLDER), UUID.randomUUID().toString()))

    fun offer(context: Context, file: OutgoingFile): Uri {
        drop(context)
        current = file
        return uri(context, file)
    }

    internal fun find(token: String?): OutgoingFile? = current?.takeIf { it.open && it.token == token }

    /** With [only], a file that has taken its place meanwhile stays. */
    fun drop(context: Context, only: Uri? = null) {
        val file = current ?: return
        if (only != null && only != uri(context, file)) return
        current = null
        file.end()
        runCatching { context.revokeUriPermission(uri(context, file), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        file.sealed.delete()
    }

    private fun uri(context: Context, file: OutgoingFile): Uri =
        Uri.Builder().scheme("content").authority(context.packageName + ".outgoing").appendPath(file.token).build()
}

/** Reads the sealed file for the other app. After the end of the share every read fails, also through a file left open. */
internal class OutgoingReader(private val file: OutgoingFile) : ProxyFileDescriptorCallback() {
    override fun onGetSize(): Long {
        check()
        return file.size
    }

    override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
        check()
        if (offset >= file.size) return 0
        var done = 0
        try {
            while (done < size) {
                val count = file.sealed.read(offset + done, data, done, size - done)
                if (count <= 0) break
                done += count
            }
        } catch (_: java.io.IOException) {
            throw ErrnoException("read", OsConstants.EIO)
        }
        return done
    }

    override fun onRelease() = Unit

    private fun check() {
        if (!file.open) throw ErrnoException("read", OsConstants.EIO)
    }
}

class OutgoingFileProvider : ContentProvider() {
    private val reader by lazy { Handler(HandlerThread("outgoing-file").apply { start() }.looper) }

    override fun onCreate(): Boolean = true

    private fun find(uri: Uri): OutgoingFile? = OutgoingFiles.find(uri.pathSegments.singleOrNull())

    override fun getType(uri: Uri): String? = find(uri)?.mimeType

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor? {
        val file = find(uri) ?: return null
        val columns = (projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
            .filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
        return MatrixCursor(columns.toTypedArray(), 1).apply {
            addRow(columns.map { if (it == OpenableColumns.SIZE) file.size else file.name })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val file = find(uri)
        if (file == null || mode != "r") throw FileNotFoundException("Not shared")
        val storage = requireNotNull(context).getSystemService(StorageManager::class.java)
        return storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, OutgoingReader(file), reader)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?): Int = 0
}
