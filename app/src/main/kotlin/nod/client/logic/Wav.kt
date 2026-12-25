package nod.client.logic

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The plain recording format Nod can write down: 16 bit, one channel. */
object Wav {
    const val RATE = 16_000
    const val HEADER_BYTES = 44
    private const val BYTES_PER_SAMPLE = 2

    /** Nod refuses a recording of more than five minutes when it writes it down itself. */
    const val MAX_DATA_BYTES = RATE * BYTES_PER_SAMPLE * 300L

    fun millisOf(dataBytes: Long): Long = dataBytes * 1_000 / (RATE * BYTES_PER_SAMPLE)

    fun header(dataBytes: Long): ByteArray = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray(Charsets.US_ASCII))
        putInt((dataBytes + HEADER_BYTES - 8).toInt())
        put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
        putInt(16)
        putShort(1)
        putShort(1)
        putInt(RATE)
        putInt(RATE * BYTES_PER_SAMPLE)
        putShort(BYTES_PER_SAMPLE.toShort())
        putShort(16)
        put("data".toByteArray(Charsets.US_ASCII))
        putInt(dataBytes.toInt())
    }.array()

    /** The loudest sample of a piece, from 0 to 1. */
    fun peak(samples: ByteArray, count: Int): Float {
        var top = 0
        var index = 0
        while (index + 1 < count) {
            val sample = (samples[index].toInt() and 0xFF) or (samples[index + 1].toInt() shl 8)
            top = maxOf(top, if (sample < 0) -sample else sample)
            index += 2
        }
        return (top / 32_768f).coerceIn(0f, 1f)
    }

    /** "1:05" */
    fun clock(millis: Long): String {
        val seconds = millis / 1_000
        return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
    }
}
