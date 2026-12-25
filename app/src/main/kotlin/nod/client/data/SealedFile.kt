package nod.client.data

import android.content.Context
import java.io.File

/** A small text in no_backup, encrypted with the app's Keystore key and replaced as a whole. */
internal class SealedFile(
    private val file: File,
    private val encrypt: (ByteArray) -> ByteArray,
    private val decrypt: (ByteArray) -> ByteArray,
) {
    constructor(context: Context, name: String) : this(
        File(context.noBackupFilesDir, "drafts/$name"),
        { SecureKeyStore.encrypt(ALIAS, it) },
        { SecureKeyStore.decrypt(ALIAS, it) },
    )

    /** Null when there is nothing or it can't be read any more. */
    @Synchronized
    fun read(): String? = try {
        if (file.isFile) decrypt(file.readBytes()).toString(Charsets.UTF_8) else null
    } catch (_: Exception) {
        null
    }

    @Synchronized
    fun write(text: String) {
        val dir = file.parentFile ?: return
        if (!dir.exists()) dir.mkdirs()
        val blob = encrypt(text.toByteArray(Charsets.UTF_8))
        val temp = File(dir, file.name + ".tmp")
        temp.writeBytes(blob)
        if (!temp.renameTo(file)) {
            file.writeBytes(blob)
            temp.delete()
        }
    }

    @Synchronized
    fun delete() {
        file.delete()
    }

    private companion object {
        const val ALIAS = "nod-drafts"
    }
}
