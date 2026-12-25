package nod.client.data

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale
import kotlin.math.roundToInt

/** What to upload after [PhotoSanitizer] looked at a file. */
data class PreparedPhoto(
    val file: File,
    val name: String,
    val mimeType: String,
)

/**
 * Prepares a picked, shared or taken picture for Nod. A container the app can clean keeps its
 * picture data untouched. Anything else is decoded and written as a fresh JPEG without metadata.
 */
object PhotoSanitizer {
    const val MAX_EDGE = 4096
    private const val JPEG_QUALITY = 92

    /** Pictures by their type that hold no such data, or are read as text. */
    private val harmless = setOf("image/svg+xml", "image/bmp", "image/x-ms-bmp", "image/x-icon", "image/vnd.microsoft.icon")

    /** Returns the file to upload, or null when the picture carries data the app cannot remove. */
    fun prepare(input: File, temp: File, name: String, mimeType: String): PreparedPhoto? {
        val kind = PhotoCleaner.kindOf(input)
        if (kind.mimeType != null) {
            when (PhotoCleaner.strip(input, temp, kind)) {
                StripResult.CLEANED -> return PreparedPhoto(temp, name, kind.mimeType)
                StripResult.ANIMATED -> return null
                // Android's decoder may be more patient with it.
                StripResult.BROKEN -> Unit
            }
        }
        if (!cleans(kind, mimeType)) return PreparedPhoto(input, name, mimeType)
        return reencode(input, temp, name)
    }

    /** False for a file that goes as it is, such as a document or a video. */
    fun cleans(open: () -> InputStream, mimeType: String): Boolean = cleans(open().use { PhotoCleaner.kindOf(it) }, mimeType)

    private fun cleans(kind: PhotoKind, mimeType: String): Boolean {
        val type = mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)
        return kind != PhotoKind.NO_PICTURE || (type.startsWith("image/") && type !in harmless)
    }

    private fun reencode(input: File, output: File, name: String): PreparedPhoto? {
        val encoded = File(output.parentFile, output.name + ".enc")
        try {
            val decoded = try {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(input)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    // A file that ends too early shows what it has, as in every gallery.
                    decoder.setOnPartialImageListener { true }
                    val longest = maxOf(info.size.width, info.size.height)
                    if (longest > MAX_EDGE) {
                        val scale = MAX_EDGE.toDouble() / longest
                        decoder.setTargetSize(
                            (info.size.width * scale).roundToInt().coerceAtLeast(1),
                            (info.size.height * scale).roundToInt().coerceAtLeast(1),
                        )
                    }
                }
            } catch (_: Exception) {
                // Whatever the decoder says about a file from outside: it cannot be cleaned.
                null
            } catch (_: OutOfMemoryError) {
                null
            }
            val bitmap = decoded ?: return null
            val written = try {
                FileOutputStream(encoded).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                }
            } finally {
                bitmap.recycle()
            }
            // The encoder adds a second picture for bright screens, with a text about it.
            if (!written || PhotoCleaner.strip(encoded, output, PhotoKind.JPEG) != StripResult.CLEANED) return null
            return PreparedPhoto(output, jpegName(name), "image/jpeg")
        } finally {
            encoded.delete()
        }
    }

    /** The name says what the file is now. */
    fun jpegName(name: String): String {
        val slash = maxOf(name.lastIndexOf('/'), name.lastIndexOf('\\'))
        val prefix = if (slash >= 0) name.substring(0, slash + 1) else ""
        val base = name.substring(slash + 1)
        val dot = base.lastIndexOf('.')
        val stem = if (dot > 0) base.substring(0, dot) else base
        return prefix + stem + ".jpg"
    }
}
