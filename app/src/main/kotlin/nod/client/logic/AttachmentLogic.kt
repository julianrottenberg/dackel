package nod.client.logic

import java.io.File
import java.text.Normalizer
import java.util.Locale
import nod.client.net.BodySource
import nod.client.net.HttpRequest
import org.json.JSONArray
import org.json.JSONObject

class EmptyFileException : IllegalArgumentException("File is empty")

object AttachmentLogic {
    /** Nod's per-file multipart and storage limit. */
    const val MAX_UPLOAD_BYTES = 90L * 1024L * 1024L
    private const val LONGEST_NAME = 100

    /** Uploads expire 24 hours after upload; renew with a margin before sending an old draft. */
    const val UPLOAD_EXPIRY_MS = 24L * 60L * 60L * 1000L
    const val RENEW_AFTER_MS = 23L * 60L * 60L * 1000L

    /** Nod's limit for one voice message. */
    const val MAX_RECORDING_BYTES = 25L * 1024L * 1024L

    const val MAX_IMAGE_EDGE = 1600
    const val MAX_IMAGE_FETCH_BYTES = 32L * 1024L * 1024L

    private val mimePattern = Regex("^[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+-]+$")

    fun validateUploadSize(size: Long) {
        if (size <= 0) throw EmptyFileException()
        require(size <= MAX_UPLOAD_BYTES) { "File is larger than 90 MB" }
    }

    fun safeMimeType(mimeType: String): String {
        val trimmed = mimeType.trim()
        return if (mimePattern.matches(trimmed)) trimmed.lowercase(Locale.ROOT) else "application/octet-stream"
    }

    /** A name to save under: no path, nothing invisible, and not too long to see its ending. */
    fun sanitizeFileName(name: String): String {
        val plain = Normalizer.normalize(ClipboardText.stripInvisible(name), Normalizer.Form.NFC)
        val base = plain.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = buildString {
            for (ch in base) {
                if (ch.isISOControl() || ch == '/' || ch == '\\') continue
                append(ch)
            }
        }
        val trimmed = cleaned.trim().trim('.')
        val ending = trimmed.substringAfterLast('.', "").takeIf { it.length in 1..10 }?.let { ".$it" }.orEmpty()
        return (trimmed.removeSuffix(ending).take(LONGEST_NAME - ending.length) + ending).ifBlank { "file" }
    }

    /**
     * A name for a file whose system display name is missing. The Photo Picker often returns
     * only a media number as the last path segment, with no extension. Image media get
     * `picture-<number>.<ext>`; other files get the segment plus an extension for their type.
     */
    fun nameWithExtension(segment: String?, mimeType: String): String {
        val ext = when (mimeType.substringBefore(';').trim().lowercase()) {
            "image/png" -> "png"
            "image/jpeg" -> "jpg"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/heic" -> "heic"
            "application/pdf" -> "pdf"
            else -> null
        }
        val isImage = mimeType.startsWith("image/")
        val raw = segment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        val stem = when {
            raw == null -> if (isImage) "picture" else "file"
            raw.all { it.isDigit() } && isImage -> "picture-$raw"
            else -> raw
        }
        val named = if (ext != null && !stem.substringAfterLast('.', "").equals(ext, ignoreCase = true)) {
            "$stem.$ext"
        } else {
            stem
        }
        return sanitizeFileName(named)
    }

    private fun partFileName(name: String): String =
        sanitizeFileName(name).replace("\"", "_").replace("\\", "_")

    fun uploadRequest(
        body: BodySource,
        name: String,
        mimeType: String,
        token: String,
        boundary: String,
    ): HttpRequest {
        validateUploadSize(body.length)
        val safeName = partFileName(name)
        val safeType = safeMimeType(mimeType)
        val prefix = buildString {
            append("--").append(boundary).append("\r\n")
            append("Content-Disposition: form-data; name=\"file\"; filename=\"")
                .append(safeName).append("\"\r\n")
            append("Content-Type: ").append(safeType).append("\r\n")
            append("\r\n")
        }.toByteArray(Charsets.UTF_8)
        val suffix = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val headers = LinkedHashMap<String, String>()
        headers["Authorization"] = "Bearer $token"
        headers["Accept"] = "application/json"
        headers["Content-Type"] = "multipart/form-data; boundary=$boundary"
        return HttpRequest(
            method = "POST",
            path = "/api/uploads",
            headers = headers,
            bodyPrefix = prefix,
            bodySource = body,
            bodySuffix = suffix,
        )
    }

    /** The two parts POST /api/messages/audio reads: the message as JSON, then the recording. */
    fun recordingRequest(recording: BodySource, message: JSONObject, token: String, boundary: String): HttpRequest {
        require(recording.length in 1..MAX_RECORDING_BYTES) { "Recording is too long" }
        val prefix = buildString {
            append("--").append(boundary).append("\r\n")
            append("Content-Disposition: form-data; name=\"message\"\r\n\r\n")
            append(message.toString()).append("\r\n")
            append("--").append(boundary).append("\r\n")
            append("Content-Disposition: form-data; name=\"file\"; filename=\"voice.wav\"\r\n")
            append("Content-Type: audio/wav\r\n\r\n")
        }.toByteArray(Charsets.UTF_8)
        return HttpRequest(
            method = "POST",
            path = "/api/messages/audio",
            headers = linkedMapOf(
                "Authorization" to "Bearer $token",
                "Accept" to "application/json",
                "Content-Type" to "multipart/form-data; boundary=$boundary",
            ),
            bodyPrefix = prefix,
            bodySource = recording,
            bodySuffix = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8),
        )
    }

    fun renewPayloads(ids: List<String>): List<JSONObject> =
        ids.chunked(100).map { chunk ->
            JSONObject().put("ids", JSONArray(chunk))
        }

    fun needsRenewal(uploadedAtMs: Long, nowMs: Long): Boolean =
        uploadedAtMs != LIES_IN_NOD && (nowMs < uploadedAtMs || nowMs - uploadedAtMs >= RENEW_AFTER_MS)

    /** The time of upload for a file Nod keeps anyway. Only fresh uploads run out. */
    const val LIES_IN_NOD = Long.MAX_VALUE

    private val shared = setOf(
        "application/pdf", "image/jpeg", "image/png", "image/webp", "image/gif", "image/heic", "image/heif", "image/avif",
        "audio/mpeg", "audio/mp4", "audio/aac", "audio/x-m4a", "audio/ogg", "audio/wav", "audio/x-wav", "video/mp4", "video/webm",
    )

    /** The type another app is told, or null for files that can only be saved (CON-6). */
    fun shareType(mimeType: String): String? {
        val mime = mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)
        return if (mime in setOf("text/plain", "text/markdown", "text/csv")) "text/plain" else mime.takeIf { it in shared }
    }

    fun isDisplayableImage(mimeType: String): Boolean {
        val mime = mimeType.trim().lowercase(Locale.ROOT)
        return mime.startsWith("image/") && !mime.contains("svg")
    }

    fun imageSampleSize(width: Int, height: Int, maxEdge: Int = MAX_IMAGE_EDGE): Int {
        if (width <= 0 || height <= 0 || maxEdge <= 0) return 1
        val longest = maxOf(width, height).toLong()
        var sample = 1
        while ((longest + sample - 1) / sample > maxEdge) {
            if (sample >= (1 shl 30)) break
            sample *= 2
        }
        return sample
    }

    fun formatSize(bytes: Long, locale: Locale = Locale.getDefault()): String {
        if (bytes < 1024L) return "$bytes B"
        val units = listOf("KB", "MB", "GB")
        var value = bytes.toDouble()
        var unit = -1
        while (value >= 1024.0 && unit < units.lastIndex) {
            value /= 1024.0
            unit++
        }
        val text = if (value >= 100.0 || value == value.toLong().toDouble()) {
            String.format(locale, "%.0f", value)
        } else {
            String.format(locale, "%.1f", value)
        }
        return "$text ${units[unit]}"
    }

    /** File type categories for preview card icons. */
    enum class FileType { IMAGE, PDF, DOCUMENT, SPREADSHEET, ARCHIVE, AUDIO, VIDEO, TEXT, GENERIC }

    /** Maps a mime type to a file type category for the preview card icon. */
    fun fileType(mimeType: String): FileType {
        val mime = mimeType.trim().lowercase(Locale.ROOT).substringBefore(';')
        return when {
            mime.startsWith("image/") -> FileType.IMAGE
            mime == "application/pdf" -> FileType.PDF
            mime.contains("sheet") || mime.contains("excel") || mime == "text/csv" -> FileType.SPREADSHEET
            mime.contains("word") || mime.contains("document") ||
                mime == "application/rtf" || mime == "application/msword" -> FileType.DOCUMENT
            mime.contains("zip") || mime.contains("tar") || mime.contains("gzip") ||
                mime.contains("archive") || mime.contains("x-7z") || mime.contains("x-rar") -> FileType.ARCHIVE
            mime.startsWith("audio/") -> FileType.AUDIO
            mime.startsWith("video/") -> FileType.VIDEO
            mime.startsWith("text/") -> FileType.TEXT
            else -> FileType.GENERIC
        }
    }
}
