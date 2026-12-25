package nod.client.ui

import android.graphics.Bitmap
import android.util.LruCache

/**
 * In-memory cache of decoded attachment bitmaps, keyed by artifact id.
 * Memory only, no disk cache (DAT-1). Sized to stay within CON-4's 64 MiB
 * memory-cache budget. Cleared when the app locks (ACT-1).
 */
object AttachmentImageCache {
    private const val MAX_SIZE_BYTES = 64L * 1024L * 1024L

    private val cache = object : LruCache<String, Bitmap>(maxSize(MAX_SIZE_BYTES)) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            value.allocationByteCount.coerceAtLeast(1)
    }

    private fun maxSize(bytes: Long): Int =
        bytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    @Synchronized
    fun get(artifactId: String): Bitmap? = cache.get(artifactId)

    @Synchronized
    fun put(artifactId: String, bitmap: Bitmap) {
        cache.put(artifactId, bitmap)
    }

    @Synchronized
    fun remove(artifactId: String) {
        cache.remove(artifactId)
    }

    @Synchronized
    fun clear() {
        cache.evictAll()
    }

    @Synchronized
    fun sizeBytes(): Int = cache.size()
}
