package nod.client

import android.graphics.Bitmap
import nod.client.ui.AttachmentImageCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AttachmentImageCacheTest {
    @Before
    fun clearCache() {
        AttachmentImageCache.clear()
    }

    private fun bitmap(width: Int = 100, height: Int = 100): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)

    @Test
    fun getReturnsNullForMissingKey() {
        assertNull(AttachmentImageCache.get("missing-artifact"))
    }

    @Test
    fun putThenGetReturnsSameBitmap() {
        val bmp = bitmap()
        AttachmentImageCache.put("artifact-1", bmp)
        assertSame(bmp, AttachmentImageCache.get("artifact-1"))
    }

    @Test
    fun removeEvictsTheEntry() {
        val bmp = bitmap()
        AttachmentImageCache.put("artifact-2", bmp)
        AttachmentImageCache.remove("artifact-2")
        assertNull(AttachmentImageCache.get("artifact-2"))
    }

    @Test
    fun clearEvictsAllEntries() {
        AttachmentImageCache.put("artifact-3", bitmap())
        AttachmentImageCache.put("artifact-4", bitmap())
        AttachmentImageCache.clear()
        assertNull(AttachmentImageCache.get("artifact-3"))
        assertNull(AttachmentImageCache.get("artifact-4"))
        assertEquals(0, AttachmentImageCache.sizeBytes())
    }

    @Test
    fun sizeBytesReflectsCachedBitmaps() {
        val bmp = bitmap(200, 200)
        AttachmentImageCache.put("artifact-5", bmp)
        assertEquals(bmp.allocationByteCount, AttachmentImageCache.sizeBytes())
    }

    @Test
    fun differentKeysAreIndependent() {
        val bmpA = bitmap(50, 50)
        val bmpB = bitmap(80, 80)
        AttachmentImageCache.put("key-a", bmpA)
        AttachmentImageCache.put("key-b", bmpB)
        assertSame(bmpA, AttachmentImageCache.get("key-a"))
        assertSame(bmpB, AttachmentImageCache.get("key-b"))
    }
}
