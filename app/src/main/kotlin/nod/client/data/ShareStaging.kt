package nod.client.data

import android.content.Context
import android.os.Process
import android.os.SystemClock
import java.io.File

/** Where shared files wait for the owner's decision: the app's cache, under random names (APP-3). */
object ShareStaging {
    fun dir(context: Context): File = File(context.cacheDir, "share").apply { mkdirs() }

    /** When this process started, on the wall clock. Older files belong to a share an earlier run left behind. */
    private val processStart: Long by lazy {
        System.currentTimeMillis() - (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime())
    }

    /** Deletes what an earlier run left behind, and anything this run no longer holds. */
    fun purge(context: Context, keep: Set<String>) {
        val files = File(context.cacheDir, "share").listFiles() ?: return
        for (file in files) {
            if (file.absolutePath in keep) continue
            // A share being copied in right now is not held yet.
            if (staging && file.lastModified() >= processStart) continue
            runCatching { file.delete() }
        }
    }

    /** True while a share is being copied in, so a purge leaves its files alone. */
    @Volatile
    var staging: Boolean = false

    fun delete(paths: List<String>) {
        for (path in paths) runCatching { File(path).delete() }
    }
}
