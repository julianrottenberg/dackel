package nod.client

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import kotlinx.coroutines.runBlocking
import nod.client.ui.SensitiveClipboard
import nod.client.ui.copySensitiveText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ClipboardCopyTest {
    @Test
    fun marksCopiedTextSensitiveAndStripsInvisibleCharacters() {
        val context = RuntimeEnvironment.getApplication()
        copySensitiveText(context, "message", "Hello\u200B Ben\u202E")
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val clip = clipboard.primaryClip
        assertEquals("Hello Ben", clip?.getItemAt(0)?.text.toString())
        assertTrue(clip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
    }

    /** Words picked out of a message go the same way as a whole one. */
    @Test
    fun selectedWordsAreSensitiveToo() {
        val context = RuntimeEnvironment.getApplication()
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val system = object : Clipboard {
            override val nativeClipboard get() = clipboard
            override suspend fun getClipEntry(): ClipEntry? = null
            override suspend fun setClipEntry(clipEntry: ClipEntry?) = error("not past the app")
        }
        runBlocking { SensitiveClipboard(system, context).setClipEntry(ClipEntry(ClipData.newPlainText("", "Hello\u200B Ben"))) }
        assertEquals("Hello Ben", clipboard.primaryClip?.getItemAt(0)?.text.toString())
        assertTrue(clipboard.primaryClip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
    }
}
