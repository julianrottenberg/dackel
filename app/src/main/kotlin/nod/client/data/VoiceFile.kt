package nod.client.data

import android.content.Context
import nod.client.logic.Wav
import nod.client.net.BodySource
import java.io.ByteArrayInputStream
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.io.SequenceInputStream
import java.math.BigInteger
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Sound, a photo or a shared file on its way to Nod, encrypted from the first byte. The key exists only in memory, so
 * the file says nothing once the app has ended. Only a voice message that waits to be sent keeps its key, inside the
 * encrypted outbox. It is written from start to end, and a recording that was paused goes on where it stopped.
 */
class VoiceFile private constructor(private val file: File, private val key: ByteArray, private val start: ByteArray) {
    constructor(file: File) : this(
        file,
        ByteArray(32).also(SecureRandom()::nextBytes),
        ByteArray(16).also(SecureRandom()::nextBytes),
    )

    /** The cipher counts blocks, so it can begin at any of them. */
    private fun cipher(mode: Int, block: Long = 0): Cipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
        val counter = BigInteger(1, start).add(BigInteger.valueOf(block)).toByteArray()
        val from = ByteArray(BLOCK)
        val kept = minOf(counter.size, BLOCK)
        counter.copyInto(from, BLOCK - kept, counter.size - kept)
        init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(from))
    }

    fun create(): OutputStream {
        file.parentFile?.mkdirs()
        return CipherOutputStream(file.outputStream(), cipher(Cipher.ENCRYPT_MODE))
    }

    /** Writes on after the first [position] bytes, with the part of the key stream that belongs there. */
    fun append(position: Long): OutputStream {
        check(file.length() >= position) { "the file ended early" }
        val cipher = cipher(Cipher.ENCRYPT_MODE, position / BLOCK)
        cipher.update(ByteArray((position % BLOCK).toInt()))
        val out = FileOutputStream(file, true)
        out.channel.truncate(position)
        return CipherOutputStream(out, cipher)
    }

    /** Name, key and start for the encrypted outbox. Nothing else may hold them. */
    internal fun toJson(): JSONObject = JSONObject()
        .put("name", file.name)
        .put("key", Base64.getEncoder().encodeToString(key))
        .put("start", Base64.getEncoder().encodeToString(start))

    fun open(): InputStream = CipherInputStream(file.inputStream(), cipher(Cipher.DECRYPT_MODE))

    val length: Long get() = file.length()

    val path: String get() = file.absolutePath

    /** Reads from any place, for a player that jumps. Returns how many bytes there were, or -1 at the end. */
    fun read(position: Long, into: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        val sealed = ByteArray(size)
        val count = RandomAccessFile(file, "r").use {
            it.seek(position)
            it.read(sealed)
        }
        if (count <= 0) return -1
        val cipher = cipher(Cipher.DECRYPT_MODE, position / BLOCK)
        cipher.update(ByteArray((position % BLOCK).toInt()))
        cipher.doFinal(sealed, 0, count, into, offset)
        return count
    }

    fun delete() {
        file.delete()
    }

    companion object {
        private const val BLOCK = 16

        /** Null when the file in [directory] is gone or its name is not one of the app's. */
        internal fun fromJson(directory: File, json: JSONObject): VoiceFile? {
            val name = json.optString("name")
            if (runCatching { UUID.fromString(name).toString() }.getOrNull() != name) return null
            val file = File(directory, name)
            if (!file.isFile) return null
            val key = Base64.getDecoder().decode(json.optString("key"))
            val start = Base64.getDecoder().decode(json.optString("start"))
            return if (key.size == 32 && start.size == BLOCK) VoiceFile(file, key, start) else null
        }

        /** Where recordings lie until Nod has them. The cache would not do: Android may empty it. */
        fun recordings(context: Context): File = File(context.noBackupFilesDir, "voice")

        /** Deletes the recordings no waiting message holds. */
        fun purgeRecordings(context: Context, kept: Set<String>) {
            recordings(context).listFiles().orEmpty().filter { it.absolutePath !in kept }.forEach { it.delete() }
        }
    }
}

/** A finished recording. Reading it gives a complete WAV file. */
class Recording(internal val voice: VoiceFile, internal val dataBytes: Long) : BodySource {
    val millis: Long get() = Wav.millisOf(dataBytes)
    override val length: Long get() = Wav.HEADER_BYTES + dataBytes
    override fun open(): InputStream = SequenceInputStream(ByteArrayInputStream(Wav.header(dataBytes)), voice.open())
    fun delete() = voice.delete()
}
