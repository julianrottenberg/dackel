package nod.client.logic

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale

/** Which files the file page can show as words. */
object TextPreview {
    const val MAX_BYTES = 512 * 1024L
    private const val PIECE_CHARS = 4_000
    private const val PIECE_LINES = 100

    private val types = setOf(
        "application/json", "application/xml", "application/yaml", "application/x-yaml", "application/toml",
        "application/javascript", "application/x-sh", "application/x-shellscript", "application/sql", "application/csv",
        "application/x-python-code", "application/x-python",
    )

    /** For files that came without a telling type. */
    private val endings = setOf(
        "txt", "md", "markdown", "csv", "tsv", "json", "yaml", "yml", "toml", "xml", "html", "css", "js", "ts", "tsx",
        "kt", "java", "py", "go", "rs", "sh", "sql", "c", "h", "cpp", "rb", "php", "log", "ini", "conf", "diff",
    )

    fun fits(mimeType: String, name: String, size: Long): Boolean {
        if (size !in 1..MAX_BYTES) return false
        val type = base(mimeType)
        if (type.startsWith("text/") || type in types) return true
        return (type.isEmpty() || type == "application/octet-stream") && ending(name) in endings
    }

    fun isMarkdown(mimeType: String, name: String): Boolean =
        base(mimeType) == "text/markdown" || ending(name) == "md" || ending(name) == "markdown"

    /** Null when the bytes are not UTF-8 text. */
    fun decode(bytes: ByteArray): String? = if (bytes.contains(0)) {
        null
    } else {
        try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        } catch (_: CharacterCodingException) {
            null
        }
    }

    /** Blocks of whole lines, so that a list only has to lay out what is on the screen. */
    fun pieces(text: String): List<String> {
        val pieces = ArrayList<String>()
        val piece = StringBuilder()
        var lines = 0
        fun close() {
            if (lines > 0) pieces += piece.toString()
            piece.setLength(0)
            lines = 0
        }
        for (line in text.lineSequence()) {
            for (part in if (line.isEmpty()) listOf("") else line.chunked(PIECE_CHARS)) {
                if (lines == PIECE_LINES || piece.length + part.length + 1 > PIECE_CHARS) close()
                if (lines > 0) piece.append('\n')
                piece.append(part)
                lines++
            }
        }
        close()
        return pieces
    }

    private fun base(mimeType: String) = mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)

    private fun ending(name: String) = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
}
