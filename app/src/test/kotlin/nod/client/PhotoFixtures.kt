package nod.client

import android.graphics.Bitmap
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

/** Test pictures built in code, with made-up metadata that must not survive. */
object PhotoFixtures {
    const val COMMENT = "BEN-COMMENT"
    const val XMP = "BEN-XMP"
    const val UNKNOWN = "BEN-UNKNOWN"
    const val INNER_UNKNOWN = "BEN-INNER-UNKNOWN"
    const val PLAIN = "BEN-PLAIN"
    const val GPS = "BEN-GPS"
    const val DATE = "BEN-DATE"
    const val CAMERA = "BEN-CAMERA"
    const val THUMBNAIL = "THUMBNAIL-BEN"
    const val MPF = "BEN-MPF"
    const val IPTC = "BEN-IPTC"
    const val TRAILING = "TRAILING-BEN"

    val metadataMarks = listOf(
        COMMENT, XMP, UNKNOWN, INNER_UNKNOWN, PLAIN, GPS, DATE, CAMERA,
        THUMBNAIL, MPF, IPTC, TRAILING,
    )

    fun baseJpeg(progressive: Boolean = false): ByteArray {
        val image = BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 8) for (x in 0 until 8) {
            image.setRGB(x, y, (x * 30 shl 16) or (y * 30 shl 8) or 0x55)
        }
        val out = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        val param = writer.defaultWriteParam
        if (progressive) param.setProgressiveMode(ImageWriteParam.MODE_DEFAULT)
        ImageIO.createImageOutputStream(out).use { stream ->
            writer.output = stream
            writer.write(null, IIOImage(image, null, null), param)
        }
        writer.dispose()
        return out.toByteArray()
    }

    fun basePng(): ByteArray {
        val image = BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until 8) for (x in 0 until 8) {
            image.setRGB(x, y, (x * 30 shl 16) or (y * 30 shl 8) or 0x55)
        }
        val out = ByteArrayOutputStream()
        ImageIO.write(image, "png", out)
        return out.toByteArray()
    }

    fun baseWebp(): ByteArray {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        for (y in 0 until 8) for (x in 0 until 8) {
            bitmap.setPixel(x, y, (0xFF shl 24) or (x * 30 shl 16) or (y * 30 shl 8) or 0x55)
        }
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 85, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    fun iccProfile(): ByteArray {
        val profile = ByteArray(132)
        put32be(profile, 0, 132)
        put32be(profile, 8, 0x02100000)
        "mntr".toByteArray(Charsets.ISO_8859_1).copyInto(profile, 12)
        "RGB ".toByteArray(Charsets.ISO_8859_1).copyInto(profile, 16)
        "XYZ ".toByteArray(Charsets.ISO_8859_1).copyInto(profile, 20)
        "acsp".toByteArray(Charsets.ISO_8859_1).copyInto(profile, 36)
        put32be(profile, 68, 0x0000F6D6)
        put32be(profile, 72, 0x00010000)
        put32be(profile, 76, 0x0000D32D)
        return profile
    }

    fun u16be(value: Int): ByteArray = byteArrayOf((value shr 8).toByte(), value.toByte())

    fun put32be(bytes: ByteArray, at: Int, value: Long) {
        bytes[at] = ((value shr 24) and 0xFF).toByte()
        bytes[at + 1] = ((value shr 16) and 0xFF).toByte()
        bytes[at + 2] = ((value shr 8) and 0xFF).toByte()
        bytes[at + 3] = (value and 0xFF).toByte()
    }

    fun u32be(value: Long): ByteArray {
        val out = ByteArray(4)
        put32be(out, 0, value)
        return out
    }

    fun u32le(value: Long): ByteArray =
        byteArrayOf((value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte(), ((value shr 16) and 0xFF).toByte(), ((value shr 24) and 0xFF).toByte())

    private fun put16(bytes: ByteArray, at: Int, value: Int, little: Boolean) {
        if (little) {
            bytes[at] = (value and 0xFF).toByte()
            bytes[at + 1] = ((value shr 8) and 0xFF).toByte()
        } else {
            bytes[at] = ((value shr 8) and 0xFF).toByte()
            bytes[at + 1] = (value and 0xFF).toByte()
        }
    }

    private fun put32(bytes: ByteArray, at: Int, value: Int, little: Boolean) {
        if (little) {
            bytes[at] = (value and 0xFF).toByte()
            bytes[at + 1] = ((value shr 8) and 0xFF).toByte()
            bytes[at + 2] = ((value shr 16) and 0xFF).toByte()
            bytes[at + 3] = ((value shr 24) and 0xFF).toByte()
        } else {
            bytes[at] = ((value shr 24) and 0xFF).toByte()
            bytes[at + 1] = ((value shr 16) and 0xFF).toByte()
            bytes[at + 2] = ((value shr 8) and 0xFF).toByte()
            bytes[at + 3] = (value and 0xFF).toByte()
        }
    }

    /** TIFF bytes with orientation, camera, GPS, date and an unreferenced thumbnail. */
    fun tiff(orientation: Int, little: Boolean, extras: Boolean = true): ByteArray {
        val make = "$CAMERA\u0000".toByteArray(Charsets.ISO_8859_1)
        val description = "$GPS $DATE\u0000".toByteArray(Charsets.ISO_8859_1)
        val model = "${CAMERA}Model\u0000".toByteArray(Charsets.ISO_8859_1)
        val thumb = "$THUMBNAIL-${"x".repeat(40)}".toByteArray(Charsets.ISO_8859_1)
        val ifd0Size = 2 + 12 * 4 + 4
        val dataStart = 8 + ifd0Size
        val makeOffset = dataStart
        val descriptionOffset = makeOffset + make.size
        val modelOffset = descriptionOffset + description.size
        val thumbOffset = modelOffset + model.size
        val total = if (extras) thumbOffset + thumb.size else 8 + 2 + 12 + 4
        val out = ByteArray(total)
        out[0] = if (little) 'I'.code.toByte() else 'M'.code.toByte()
        out[1] = out[0]
        put16(out, 2, 42, little)
        put32(out, 4, 8, little)
        if (!extras) {
            put16(out, 8, 1, little)
            put16(out, 10, 0x0112, little)
            put16(out, 12, 3, little)
            put32(out, 14, 1, little)
            put16(out, 18, orientation, little)
            put32(out, 22, 0, little)
            return out
        }
        put16(out, 8, 4, little)
        var entry = 10
        put16(out, entry, 0x0112, little)
        put16(out, entry + 2, 3, little)
        put32(out, entry + 4, 1, little)
        put16(out, entry + 8, orientation, little)
        entry += 12
        put16(out, entry, 0x010F, little)
        put16(out, entry + 2, 2, little)
        put32(out, entry + 4, make.size, little)
        put32(out, entry + 8, makeOffset, little)
        entry += 12
        put16(out, entry, 0x010E, little)
        put16(out, entry + 2, 2, little)
        put32(out, entry + 4, description.size, little)
        put32(out, entry + 8, descriptionOffset, little)
        entry += 12
        put16(out, entry, 0x0110, little)
        put16(out, entry + 2, 2, little)
        put32(out, entry + 4, model.size, little)
        put32(out, entry + 8, modelOffset, little)
        put32(out, entry + 12, 0, little)
        make.copyInto(out, makeOffset)
        description.copyInto(out, descriptionOffset)
        model.copyInto(out, modelOffset)
        thumb.copyInto(out, thumbOffset)
        return out
    }

    fun jpegSegment(marker: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0xFF)
        out.write(marker)
        out.write(u16be(payload.size + 2))
        out.write(payload)
        return out.toByteArray()
    }

    fun jpegWithMetadata(little: Boolean = true, orientation: Int = 6, progressive: Boolean = false): ByteArray {
        val base = baseJpeg(progressive)
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        out.write(jpegSegment(0xE0, "JFIF\u0000\u0001\u0001\u0000\u0000\u0001\u0000\u0001\u0001\u0001\u0000".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0x54, 0x48, 0x4D)))
        out.write(jpegSegment(0xE1, "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + tiff(orientation, little)))
        out.write(jpegSegment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000<$XMP>".toByteArray(Charsets.ISO_8859_1)))
        out.write(jpegSegment(0xE2, "ICC_PROFILE\u0000\u0001\u0001".toByteArray(Charsets.ISO_8859_1) + iccProfile()))
        out.write(jpegSegment(0xE2, "MPF\u0000$MPF".toByteArray(Charsets.ISO_8859_1)))
        out.write(jpegSegment(0xED, "Photoshop 3.0\u0000$IPTC".toByteArray(Charsets.ISO_8859_1)))
        out.write(jpegSegment(0xFE, COMMENT.toByteArray(Charsets.ISO_8859_1)))
        out.write(jpegSegment(0xEE, "Adobe\u0000\u0064\u0000\u0000\u0000\u0000\u0001".toByteArray(Charsets.ISO_8859_1)))
        out.write(base, 2, base.size - 2)
        out.write(TRAILING.toByteArray(Charsets.ISO_8859_1))
        return out.toByteArray()
    }

    fun pngChunk(type: String, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(u32be(data.size.toLong()))
        val typeBytes = type.toByteArray(Charsets.ISO_8859_1)
        out.write(typeBytes)
        out.write(data)
        val crc = CRC32()
        crc.update(typeBytes)
        crc.update(data)
        out.write(u32be(crc.value))
        return out.toByteArray()
    }

    private fun pngChunkRaw(bytes: ByteArray, type: String): ByteArray {
        var pos = 8
        while (pos + 12 <= bytes.size) {
            val length = ((bytes[pos].toLong() and 0xFF) shl 24) or ((bytes[pos + 1].toLong() and 0xFF) shl 16) or
                ((bytes[pos + 2].toLong() and 0xFF) shl 8) or (bytes[pos + 3].toLong() and 0xFF)
            val end = pos + 12 + length.toInt()
            if (String(bytes, pos + 4, 4, Charsets.ISO_8859_1) == type) return bytes.copyOfRange(pos, end)
            pos = end
        }
        error("no $type chunk")
    }

    fun pngImageData(bytes: ByteArray = basePng()): ByteArray = pngChunkRaw(bytes, "IDAT")

    fun pngWithMetadata(little: Boolean = true, orientation: Int = 6): ByteArray {
        val base = basePng()
        val ihdrLength = ((base[8].toLong() and 0xFF) shl 24) or ((base[9].toLong() and 0xFF) shl 16) or
            ((base[10].toLong() and 0xFF) shl 8) or (base[11].toLong() and 0xFF)
        val insertAt = 8 + 12 + ihdrLength.toInt()
        val deflater = Deflater()
        deflater.setInput(iccProfile())
        deflater.finish()
        val compressed = ByteArray(4096)
        val count = deflater.deflate(compressed)
        deflater.end()
        val iccp = "BenProfile\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + compressed.copyOf(count)
        val out = ByteArrayOutputStream()
        out.write(base, 0, insertAt)
        out.write(pngChunk("tEXt", "Comment\u0000$COMMENT".toByteArray(Charsets.ISO_8859_1)))
        out.write(pngChunk("tIME", byteArrayOf(0x07, 0xEA.toByte(), 12, 21, 14, 15, 0)))
        out.write(pngChunk("eXIf", tiff(orientation, little)))
        out.write(pngChunk("iCCP", iccp))
        out.write(pngChunk("prVt", UNKNOWN.toByteArray(Charsets.ISO_8859_1)))
        out.write(base, insertAt, base.size - insertAt)
        out.write(TRAILING.toByteArray(Charsets.ISO_8859_1))
        return out.toByteArray()
    }

    fun riffChunk(fourcc: String, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(fourcc.toByteArray(Charsets.ISO_8859_1))
        out.write(u32le(data.size.toLong()))
        out.write(data)
        if (data.size % 2 == 1) out.write(0)
        return out.toByteArray()
    }

    fun webpImageChunks(bytes: ByteArray = baseWebp()): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val size = ((bytes[pos + 4].toLong() and 0xFF) or ((bytes[pos + 5].toLong() and 0xFF) shl 8) or
                ((bytes[pos + 6].toLong() and 0xFF) shl 16) or ((bytes[pos + 7].toLong() and 0xFF) shl 24)).toInt()
            val end = pos + 8 + size + (size and 1)
            val fourcc = String(bytes, pos, 4, Charsets.ISO_8859_1)
            if (fourcc == "VP8 " || fourcc == "VP8L" || fourcc == "ALPH") out += bytes.copyOfRange(pos, minOf(end, bytes.size))
            pos = end
        }
        return out
    }

    private fun vp8x(flags: Int, width: Int, height: Int): ByteArray {
        val data = ByteArray(10)
        data[0] = flags.toByte()
        data[4] = ((width - 1) and 0xFF).toByte()
        data[5] = (((width - 1) shr 8) and 0xFF).toByte()
        data[6] = (((width - 1) shr 16) and 0xFF).toByte()
        data[7] = ((height - 1) and 0xFF).toByte()
        data[8] = (((height - 1) shr 8) and 0xFF).toByte()
        data[9] = (((height - 1) shr 16) and 0xFF).toByte()
        return data
    }

    private fun riff(chunks: List<ByteArray>, trailing: ByteArray = ByteArray(0)): ByteArray {
        val body = ByteArrayOutputStream()
        body.write("WEBP".toByteArray(Charsets.ISO_8859_1))
        for (chunk in chunks) body.write(chunk)
        val bytes = body.toByteArray()
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(Charsets.ISO_8859_1))
        out.write(u32le(bytes.size.toLong()))
        out.write(bytes)
        out.write(trailing)
        return out.toByteArray()
    }

    fun webpWithMetadata(little: Boolean = true, orientation: Int = 6): ByteArray {
        val image = webpImageChunks()
        val chunks = ArrayList<ByteArray>()
        chunks += riffChunk("VP8X", vp8x(0x20 or 0x08 or 0x04, 8, 8))
        chunks += riffChunk("ICCP", iccProfile())
        chunks += image
        chunks += riffChunk("EXIF", tiff(orientation, little))
        chunks += riffChunk("XMP ", "<$XMP>".toByteArray(Charsets.ISO_8859_1))
        chunks += riffChunk("BENU", UNKNOWN.toByteArray(Charsets.ISO_8859_1))
        return riff(chunks, TRAILING.toByteArray(Charsets.ISO_8859_1))
    }

    fun animatedWebpWithUnknownInnerChunk(): ByteArray {
        val image = webpImageChunks()
        val frame = ByteArrayOutputStream()
        frame.write(ByteArray(6)) // frame x/y
        frame.write(byteArrayOf(7, 0, 0, 7, 0, 0)) // 8x8
        frame.write(byteArrayOf(100, 0, 0, 0)) // duration and flags
        for (chunk in image) frame.write(chunk)
        frame.write(riffChunk("BENI", INNER_UNKNOWN.toByteArray(Charsets.ISO_8859_1)))
        frame.write(riffChunk("EXIF", tiff(6, true)))
        val chunks = ArrayList<ByteArray>()
        chunks += riffChunk("VP8X", vp8x(0x02 or 0x08 or 0x04, 8, 8))
        chunks += riffChunk("ANIM", byteArrayOf(0, 0, 0, 0, 0, 0))
        chunks += riffChunk("ANMF", frame.toByteArray())
        chunks += riffChunk("XMP ", "<$XMP>".toByteArray(Charsets.ISO_8859_1))
        return riff(chunks, TRAILING.toByteArray(Charsets.ISO_8859_1))
    }

    private fun gifFrame(): ByteArray =
        byteArrayOf(
            0x21, 0xF9.toByte(), 0x04, 0x01, 0x00, 0x00, 0x00, 0x00,
            0x2C, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
            0x02, 0x02, 0x44, 0x01, 0x00,
        )

    private fun gifBlocks(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var pos = 0
        while (pos < data.size) {
            val count = minOf(255, data.size - pos)
            out.write(count)
            out.write(data, pos, count)
            pos += count
        }
        out.write(0)
        return out.toByteArray()
    }

    fun gifWithMetadata(animated: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("GIF89a".toByteArray(Charsets.ISO_8859_1))
        out.write(byteArrayOf(0x01, 0x00, 0x01, 0x00, 0x80.toByte(), 0x00, 0x00))
        out.write(byteArrayOf(0xFF.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00))
        out.write(byteArrayOf(0x21, 0xFE.toByte()))
        out.write(gifBlocks(COMMENT.toByteArray(Charsets.ISO_8859_1)))
        out.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
        out.write("XMP DataXMP".toByteArray(Charsets.ISO_8859_1))
        out.write(gifBlocks(XMP.toByteArray(Charsets.ISO_8859_1)))
        out.write(byteArrayOf(0x21, 0x01, 0x0C))
        out.write(ByteArray(12))
        out.write(gifBlocks(PLAIN.toByteArray(Charsets.ISO_8859_1)))
        out.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
        out.write("NETSCAPE2.0".toByteArray(Charsets.ISO_8859_1))
        out.write(byteArrayOf(0x03, 0x01, 0x00, 0x00, 0x00))
        out.write(gifFrame())
        if (animated) out.write(gifFrame())
        out.write(0x3B)
        out.write(TRAILING.toByteArray(Charsets.ISO_8859_1))
        return out.toByteArray()
    }

    fun gifImageData(bytes: ByteArray = gifWithMetadata()): ByteArray {
        val start = indexOf(bytes, byteArrayOf(0x2C, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01))
        var pos = start + 10 + 1
        while (true) {
            val size = bytes[pos].toInt() and 0xFF
            pos += 1 + size
            if (size == 0) break
        }
        return bytes.copyOfRange(start, pos)
    }

    fun indexOf(bytes: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..bytes.size - needle.size) {
            for (j in needle.indices) if (bytes[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    fun startsWith(bytes: ByteArray, prefix: ByteArray): Boolean {
        if (bytes.size < prefix.size) return false
        for (i in prefix.indices) if (bytes[i] != prefix[i]) return false
        return true
    }

    fun bmp(width: Int, height: Int): ByteArray {
        val rowSize = ((width * 3 + 3) / 4) * 4
        val pixelSize = rowSize * height
        val out = ByteArray(54 + pixelSize)
        out[0] = 'B'.code.toByte()
        out[1] = 'M'.code.toByte()
        putLittle32(out, 2, out.size)
        putLittle32(out, 10, 54)
        putLittle32(out, 14, 40)
        putLittle32(out, 18, width)
        putLittle32(out, 22, height)
        out[26] = 1
        out[28] = 24
        putLittle32(out, 34, pixelSize)
        for (y in 0 until height) for (x in 0 until width) {
            val at = 54 + y * rowSize + x * 3
            out[at] = (x * 7 and 0xFF).toByte()
            out[at + 1] = (y * 31 and 0xFF).toByte()
            out[at + 2] = 0x80.toByte()
        }
        return out
    }

    private fun putLittle32(bytes: ByteArray, at: Int, value: Int) {
        bytes[at] = (value and 0xFF).toByte()
        bytes[at + 1] = ((value shr 8) and 0xFF).toByte()
        bytes[at + 2] = ((value shr 16) and 0xFF).toByte()
        bytes[at + 3] = ((value shr 24) and 0xFF).toByte()
    }

    fun corrupt(bytes: ByteArray, at: Int, count: Int): ByteArray {
        val copy = bytes.copyOf()
        for (i in 0 until count) if (at + i < copy.size) copy[at + i] = 0xFF.toByte()
        return copy
    }

    fun text(bytes: ByteArray): String = String(bytes, Charsets.ISO_8859_1)

    fun hasMark(text: String): Boolean = metadataMarks.any { text.contains(it) }
}
