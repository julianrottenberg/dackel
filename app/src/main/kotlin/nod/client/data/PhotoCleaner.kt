package nod.client.data

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.zip.CRC32

/** What a file is, judged only by its first bytes. */
enum class PhotoKind(val mimeType: String?) {
    JPEG("image/jpeg"),
    PNG("image/png"),
    WEBP("image/webp"),
    GIF("image/gif"),

    /** HEIC, AVIF, JPEG XL, raw pictures: they can hold a place too, but this app does not take them apart. */
    OTHER_PICTURE(null),
    NO_PICTURE(null),
}

/** What removing the extra data from a picture came to. */
enum class StripResult { CLEANED, BROKEN, ANIMATED }

/**
 * Takes the place, time, camera and other hidden data out of photos without encoding the picture
 * again. It copies only what a decoder needs and leaves out everything else, also what it does not
 * know. No length in a file is trusted.
 */
object PhotoCleaner {
    private const val BUFFER_SIZE = 64 * 1024
    private const val MAX_METADATA = 2 * 1024 * 1024
    private const val EXIF = "Exif\u0000\u0000"
    private const val ICC = "ICC_PROFILE\u0000"
    private const val PROFILE_NAME = "icc"
    private const val ADOBE = "Adobe"
    private const val ADOBE_SIZE = 12
    private const val JFIF = "JFIF\u0000"
    private const val WEBP_HAS_EXIF = 0x08

    private val pngSignature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val pngKeep = setOf(
        "IHDR", "PLTE", "IDAT", "IEND", "tRNS", "cHRM", "gAMA", "sBIT", "sRGB",
        "cICP", "mDCV", "cLLI", "bKGD", "pHYs", "acTL", "fcTL", "fdAT",
    )
    private val imageBrands = setOf(
        "heic", "heix", "hevc", "hevx", "heim", "heis", "hevm", "hevs", "heif",
        "mif1", "msf1", "avif", "avis", "crx ",
    )

    /** TIFF and DNG in both byte orders and as BigTIFF, the raw kinds of Fuji, Olympus, Panasonic and Sigma, JPEG XL, JPEG 2000. */
    private val otherPictures = listOf(
        "II*\u0000", "II+\u0000", "MM\u0000*", "MM\u0000+",
        "FUJIFILMCCD-RAW", "IIRO", "IIRS", "MMOR", "IIU\u0000", "FOVb",
        "\u00FF\u000A", "\u0000\u0000\u0000\u000CJXL ", "\u0000\u0000\u0000\u000CjP  ",
    )

    fun kindOf(file: File): PhotoKind = file.inputStream().use(::kindOf)

    fun kindOf(input: InputStream): PhotoKind {
        val head = ByteArray(64)
        val count = input.readNBytes(head, 0, head.size)
        return kindOf(head.copyOf(count))
    }

    fun kindOf(head: ByteArray): PhotoKind {
        val text = String(head, Charsets.ISO_8859_1)
        return when {
            text.startsWith("\u00FF\u00D8") -> PhotoKind.JPEG
            head.size >= 8 && head.copyOf(8).contentEquals(pngSignature) -> PhotoKind.PNG
            text.startsWith("GIF87a") || text.startsWith("GIF89a") -> PhotoKind.GIF
            text.startsWith("RIFF") && text.startsWith("WEBP", 8) -> PhotoKind.WEBP
            otherPictures.any(text::startsWith) -> PhotoKind.OTHER_PICTURE
            text.startsWith("ftyp", 4) && brandsOf(head, text).any { it in imageBrands } -> PhotoKind.OTHER_PICTURE
            else -> PhotoKind.NO_PICTURE
        }
    }

    private fun brandsOf(head: ByteArray, text: String): List<String> {
        val box = u32be(head, 0)
        val end = if (box in 12..text.length) box.toInt() else text.length
        return text.substring(8, end).chunked(4)
    }

    /** Writes [input] without its extra data to [output]. What is in [output] counts only when the result is CLEANED. */
    fun strip(input: File, output: File, kind: PhotoKind): StripResult {
        val seen = Seen()
        return try {
            input.inputStream().use { from ->
                val reader = Reader(from)
                if (kind == PhotoKind.WEBP) {
                    RandomAccessFile(output, "rw").use {
                        it.setLength(0)
                        stripWebp(reader, it, seen)
                    }
                } else {
                    output.outputStream().buffered(BUFFER_SIZE).use {
                        when (kind) {
                            PhotoKind.JPEG -> stripJpeg(reader, it)
                            PhotoKind.PNG -> stripPng(reader, it, seen)
                            PhotoKind.GIF -> stripGif(reader, it, seen)
                            else -> throw Broken()
                        }
                    }
                }
            }
            StripResult.CLEANED
        } catch (_: Broken) {
            if (seen.animated) StripResult.ANIMATED else StripResult.BROKEN
        } catch (_: IOException) {
            if (seen.animated) StripResult.ANIMATED else StripResult.BROKEN
        }
    }

    /** A moving picture must not turn into its first frame. */
    private class Seen {
        var animated = false
    }

    // JPEG

    private fun stripJpeg(r: Reader, output: OutputStream) {
        if (r.readByte() != 0xFF || r.readByte() != 0xD8) throw Broken()
        output.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        var sawSof = false
        var sawSos = false
        var sawExif = false
        var pending: Int? = null
        val profile = JpegProfile()
        while (true) {
            val code = pending ?: readJpegMarker(r)
            pending = null
            when {
                code == 0xD9 -> {
                    if (!sawSos) throw Broken()
                    output.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
                    // What follows is a second picture or the film of a motion photo.
                    return
                }
                code == 0xD8 || code == 0x01 -> Unit
                code in 0xD0..0xD7 -> {
                    output.write(0xFF)
                    output.write(code)
                }
                // Rare ways to encode that need more than what is copied here.
                code == 0x00 || code == 0xCC || code in 0xDC..0xDF && code != 0xDD -> throw Broken()
                else -> {
                    val lengthBytes = ByteArray(2)
                    r.readFully(lengthBytes)
                    val length = (lengthBytes[0].u() shl 8) or lengthBytes[1].u()
                    if (length < 2) throw Broken()
                    val payload = length - 2
                    when {
                        code == 0xE0 -> {
                            val data = r.readMetadata(payload.toLong()) ?: throw Broken()
                            if (data.size >= 14 && data.copyOfRange(0, 5).contentEquals(JFIF.toByteArray(Charsets.ISO_8859_1))) {
                                writeJpegSegment(output, 0xE0, sanitizeJfif(data))
                            }
                        }
                        code == 0xE1 -> {
                            val data = r.readMetadata(payload.toLong()) ?: throw Broken()
                            if (!sawExif && data.size >= 6 &&
                                data.copyOfRange(0, 6).contentEquals(EXIF.toByteArray(Charsets.ISO_8859_1))
                            ) {
                                sawExif = true
                                val orientation = orientationIn(data, 6, data.size)
                                if (orientation != null && orientation.value != 1) {
                                    writeJpegSegment(output, 0xE1, exifWithOrientation(orientation.value, orientation.littleEndian))
                                }
                            }
                        }
                        code == 0xE2 -> {
                            val data = r.readMetadata(payload.toLong()) ?: throw Broken()
                            if (String(data, 0, minOf(data.size, ICC.length), Charsets.ISO_8859_1) == ICC) {
                                val kept = profile.keep(data)
                                writeJpegSegment(output, 0xE2, data.copyOf(kept))
                            }
                        }
                        code == 0xEE -> {
                            val data = r.readMetadata(payload.toLong()) ?: throw Broken()
                            if (data.size >= ADOBE_SIZE && String(data, 0, ADOBE.length, Charsets.ISO_8859_1) == ADOBE) {
                                writeJpegSegment(output, 0xEE, data.copyOf(ADOBE_SIZE))
                            }
                        }
                        code == 0xDB -> {
                            val data = r.readMetadata(payload.toLong()) ?: throw Broken()
                            validateDqt(data)
                            writeJpegSegment(output, 0xDB, data)
                        }
                        code == 0xC4 -> {
                            val data = r.readMetadata(payload.toLong()) ?: throw Broken()
                            validateDht(data)
                            writeJpegSegment(output, 0xC4, data)
                        }
                        code == 0xDD -> {
                            if (payload != 2) throw Broken()
                            val data = r.readMetadata(payload.toLong()) ?: throw Broken()
                            writeJpegSegment(output, 0xDD, data)
                        }
                        code in 0xC0..0xCF && code != 0xC4 && code != 0xC8 && code != 0xCC -> {
                            val data = r.readMetadata(payload.toLong()) ?: throw Broken()
                            validateSof(data)
                            sawSof = true
                            writeJpegSegment(output, code, data)
                        }
                        code == 0xDA -> {
                            if (!sawSof) throw Broken()
                            val data = r.readMetadata(payload.toLong()) ?: throw Broken()
                            validateSos(data)
                            sawSos = true
                            writeJpegSegment(output, 0xDA, data)
                            pending = copyJpegScan(r, output)
                        }
                        else -> r.skip(payload.toLong())
                    }
                }
            }
        }
    }

    /** A colour profile can span several segments. Bytes after the size it names itself are left out. */
    private class JpegProfile {
        private var part = 0
        private var left = 0L

        /** How much of the segment [data] belongs to the profile. */
        fun keep(data: ByteArray): Int {
            val head = ICC.length + 2
            if (data.size < head) throw Broken()
            part++
            if (data[ICC.length].u() != part) throw Broken()
            if (part == 1) {
                if (data.size < head + 4) throw Broken()
                left = u32be(data, head)
            }
            val kept = minOf((data.size - head).toLong(), left)
            left -= kept
            return head + kept.toInt()
        }
    }

    private fun readJpegMarker(r: Reader): Int {
        if (r.readByte() != 0xFF) throw Broken()
        while (true) {
            val next = r.readByte()
            if (next != 0xFF) return next
        }
    }

    /** Copies entropy data unchanged and returns the marker code that ends the scan. */
    private fun copyJpegScan(r: Reader, output: OutputStream): Int {
        while (true) {
            val b = r.readByte()
            if (b != 0xFF) {
                output.write(b)
                continue
            }
            val next = r.readByte()
            when {
                next == 0x00 -> {
                    output.write(0xFF)
                    output.write(0x00)
                }
                next in 0xD0..0xD7 -> {
                    output.write(0xFF)
                    output.write(next)
                }
                next == 0xFF -> {
                    var code = r.readByte()
                    while (code == 0xFF) code = r.readByte()
                    return code
                }
                else -> return next
            }
        }
    }

    private fun sanitizeJfif(data: ByteArray): ByteArray {
        if (data.size < 14) throw Broken()
        val kept = data.copyOfRange(0, 14)
        kept[12] = 0
        kept[13] = 0
        return kept
    }

    private fun writeJpegSegment(output: OutputStream, marker: Int, data: ByteArray) {
        output.write(0xFF)
        output.write(marker)
        val length = data.size + 2
        output.write((length shr 8) and 0xFF)
        output.write(length and 0xFF)
        output.write(data)
    }

    private fun exifWithOrientation(orientation: Int, littleEndian: Boolean): ByteArray {
        val tiff = tiffWithOrientation(orientation, littleEndian)
        val out = ByteArray(6 + tiff.size)
        EXIF.toByteArray(Charsets.ISO_8859_1).copyInto(out, 0)
        tiff.copyInto(out, 6)
        return out
    }

    private fun tiffWithOrientation(orientation: Int, littleEndian: Boolean): ByteArray {
        val out = ByteArray(26)
        fun put16(at: Int, value: Int) {
            if (littleEndian) {
                out[at] = (value and 0xFF).toByte()
                out[at + 1] = ((value shr 8) and 0xFF).toByte()
            } else {
                out[at] = ((value shr 8) and 0xFF).toByte()
                out[at + 1] = (value and 0xFF).toByte()
            }
        }
        fun put32(at: Int, value: Int) {
            if (littleEndian) {
                out[at] = (value and 0xFF).toByte()
                out[at + 1] = ((value shr 8) and 0xFF).toByte()
                out[at + 2] = ((value shr 16) and 0xFF).toByte()
                out[at + 3] = ((value shr 24) and 0xFF).toByte()
            } else {
                out[at] = ((value shr 24) and 0xFF).toByte()
                out[at + 1] = ((value shr 16) and 0xFF).toByte()
                out[at + 2] = ((value shr 8) and 0xFF).toByte()
                out[at + 3] = (value and 0xFF).toByte()
            }
        }
        if (littleEndian) {
            out[0] = 'I'.code.toByte()
            out[1] = 'I'.code.toByte()
        } else {
            out[0] = 'M'.code.toByte()
            out[1] = 'M'.code.toByte()
        }
        put16(2, 42)
        put32(4, 8)
        put16(8, 1)
        put16(10, 0x0112)
        put16(12, 3)
        put32(14, 1)
        put16(18, orientation)
        put32(22, 0)
        return out
    }

    private data class Orientation(val value: Int, val littleEndian: Boolean)

    private fun orientationIn(bytes: ByteArray, offset: Int, end: Int): Orientation? {
        if (offset < 0 || end > bytes.size || end - offset < 8) return null
        val little = when {
            bytes[offset].u() == 0x49 && bytes[offset + 1].u() == 0x49 -> true
            bytes[offset].u() == 0x4D && bytes[offset + 1].u() == 0x4D -> false
            else -> return null
        }
        if (u16(bytes, offset + 2, little) != 42) return null
        val ifdOffset = u32(bytes, offset + 4, little)
        if (ifdOffset < 8 || ifdOffset > (end - offset).toLong() - 2) return null
        val ifd = offset + ifdOffset.toInt()
        val count = u16(bytes, ifd, little)
        if (count > 4096) return null
        var entry = ifd + 2
        if (entry + count * 12 > end) return null
        repeat(count) {
            val tag = u16(bytes, entry, little)
            if (tag == 0x0112) {
                val type = u16(bytes, entry + 2, little)
                val valueCount = u32(bytes, entry + 4, little)
                if (valueCount >= 1) {
                    val value = when (type) {
                        3 -> u16(bytes, entry + 8, little)
                        4 -> u32(bytes, entry + 8, little).toInt()
                        else -> 0
                    }
                    if (value in 1..8) return Orientation(value, little)
                }
            }
            entry += 12
        }
        return null
    }

    private fun validateDqt(data: ByteArray) {
        if (data.isEmpty()) throw Broken()
        var at = 0
        while (at < data.size) {
            val info = data[at].u()
            val wide = (info shr 4) and 0x0F
            if (wide > 1) throw Broken()
            val tableBytes = if (wide == 1) 128 else 64
            if (at + 1 + tableBytes > data.size) throw Broken()
            at += 1 + tableBytes
        }
    }

    private fun validateDht(data: ByteArray) {
        if (data.isEmpty()) throw Broken()
        var at = 0
        while (at < data.size) {
            if (at + 17 > data.size) throw Broken()
            val info = data[at].u()
            if (((info shr 4) and 0x0F) > 1) throw Broken()
            var symbols = 0
            for (index in 0 until 16) symbols += data[at + 1 + index].u()
            if (at + 17 + symbols > data.size) throw Broken()
            at += 17 + symbols
        }
    }

    private fun validateSof(data: ByteArray) {
        if (data.size < 6) throw Broken()
        val parts = data[5].u()
        if (parts == 0 || data.size != 6 + parts * 3) throw Broken()
    }

    private fun validateSos(data: ByteArray) {
        if (data.size < 4) throw Broken()
        val count = data[0].u()
        if (count == 0 || data.size != 4 + count * 2) throw Broken()
    }

    // PNG

    private fun stripPng(r: Reader, output: OutputStream, seen: Seen) {
        val signature = ByteArray(8)
        r.readFully(signature)
        if (!signature.contentEquals(pngSignature)) throw Broken()
        output.write(signature)
        var first = true
        var sawIhdr = false
        var sawIdat = false
        var sawExif = false
        while (true) {
            val lengthBytes = ByteArray(4)
            r.readFully(lengthBytes)
            val length = u32be(lengthBytes, 0)
            if (length > 0x7FFFFFFFL) throw Broken()
            val typeBytes = ByteArray(4)
            r.readFully(typeBytes)
            val type = String(typeBytes, Charsets.ISO_8859_1)
            if (type.length != 4 || !type.all { it in 'A'..'Z' || it in 'a'..'z' }) throw Broken()
            if (first && type != "IHDR") throw Broken()
            first = false
            val crcBytes = ByteArray(4)
            when {
                type == "eXIf" -> {
                    val data = r.readMetadata(length)
                    r.readFully(crcBytes)
                    if (!sawExif) {
                        sawExif = true
                        if (data != null && data.isNotEmpty()) {
                            val orientation = orientationIn(data, 0, data.size)
                            if (orientation != null && orientation.value != 1) {
                                writePngChunk(output, "eXIf", tiffWithOrientation(orientation.value, orientation.littleEndian))
                            }
                        }
                    }
                }
                type == "IHDR" -> {
                    if (sawIhdr || length != 13L) throw Broken()
                    val data = ByteArray(13)
                    r.readFully(data)
                    r.readFully(crcBytes)
                    val width = u32be(data, 0)
                    val height = u32be(data, 4)
                    if (width <= 0 || height <= 0) throw Broken()
                    sawIhdr = true
                    output.write(lengthBytes)
                    output.write(typeBytes)
                    output.write(data)
                    output.write(crcBytes)
                }
                type == "IEND" -> {
                    if (length != 0L) throw Broken()
                    r.readFully(crcBytes)
                    output.write(lengthBytes)
                    output.write(typeBytes)
                    output.write(crcBytes)
                    if (!sawIhdr || !sawIdat) throw Broken()
                    return
                }
                type == "iCCP" -> {
                    // The profile's name is free text. Without a readable one the colours stay as they are.
                    val data = r.readMetadata(length)
                    r.readFully(crcBytes)
                    val nameEnd = data?.indexOf(0) ?: -1
                    if (data != null && nameEnd in 1..79) {
                        writePngChunk(output, "iCCP", PROFILE_NAME.toByteArray(Charsets.ISO_8859_1) + data.copyOfRange(nameEnd, data.size))
                    }
                }
                type in pngKeep -> {
                    if (type == "IDAT") sawIdat = true
                    if (type == "acTL") {
                        if (length != 8L) throw Broken()
                        val data = ByteArray(8)
                        r.readFully(data)
                        r.readFully(crcBytes)
                        if (u32be(data, 0) > 1) seen.animated = true
                        output.write(lengthBytes)
                        output.write(typeBytes)
                        output.write(data)
                        output.write(crcBytes)
                    } else {
                        if (type == "PLTE" && (length == 0L || length % 3L != 0L || length > 768L)) throw Broken()
                        output.write(lengthBytes)
                        output.write(typeBytes)
                        r.copyTo(output, length)
                        r.readFully(crcBytes)
                        output.write(crcBytes)
                    }
                }
                else -> {
                    r.skip(length)
                    r.readFully(crcBytes)
                }
            }
        }
    }

    private fun writePngChunk(output: OutputStream, type: String, data: ByteArray) {
        val length = ByteArray(4)
        putU32be(length, 0, data.size.toLong())
        val typeBytes = type.toByteArray(Charsets.ISO_8859_1)
        val crc = CRC32()
        crc.update(typeBytes)
        crc.update(data)
        val crcBytes = ByteArray(4)
        putU32be(crcBytes, 0, crc.value)
        output.write(length)
        output.write(typeBytes)
        output.write(data)
        output.write(crcBytes)
    }

    // WebP

    private fun stripWebp(r: Reader, raf: RandomAccessFile, seen: Seen) {
        val header = ByteArray(12)
        r.readFully(header)
        val riffSize = u32le(header, 4)
        if (riffSize < 4L) throw Broken()
        val end = 8L + riffSize
        val out = RafStream(raf)
        out.write(header)
        var pos = 12L
        var flagsAt = -1L
        var keptFlags = 0
        var sawExif = false
        while (pos < end) {
            if (end - pos < 8L) throw Broken()
            val chunkHeader = ByteArray(8)
            r.readFully(chunkHeader)
            pos += 8
            val fourcc = String(chunkHeader, 0, 4, Charsets.ISO_8859_1)
            val size = u32le(chunkHeader, 4)
            val pad = size and 1L
            if (size > end - pos || size + pad > end - pos) throw Broken()
            when (fourcc) {
                "VP8X" -> {
                    if (size != 10L) throw Broken()
                    val payload = r.readBytes(10)
                    val flags = payload[0].u()
                    if ((flags and 0x02) != 0) seen.animated = true
                    payload[0] = (flags and 0xF3).toByte()
                    flagsAt = raf.filePointer + 8
                    keptFlags = flags and 0xF3
                    out.write(chunkHeader, 0, 4)
                    writeU32le(out, size)
                    out.write(payload)
                }
                "EXIF" -> {
                    if (!sawExif && size > 0) {
                        val data = r.readMetadata(size)
                        if (data != null) {
                            sawExif = true
                            val start = if (data.size >= 6 &&
                                data.copyOfRange(0, 6).contentEquals(EXIF.toByteArray(Charsets.ISO_8859_1))
                            ) 6 else 0
                            val orientation = orientationIn(data, start, data.size)
                            if (orientation != null && orientation.value != 1) {
                                val minimal = tiffWithOrientation(orientation.value, orientation.littleEndian)
                                out.write("EXIF".toByteArray(Charsets.ISO_8859_1))
                                writeU32le(out, minimal.size.toLong())
                                out.write(minimal)
                                if (flagsAt >= 0) {
                                    val here = raf.filePointer
                                    raf.seek(flagsAt)
                                    raf.write(keptFlags or WEBP_HAS_EXIF)
                                    raf.seek(here)
                                }
                            }
                        }
                    } else {
                        r.skip(size)
                    }
                    if (pad == 1L) r.readByte()
                }
                "XMP " -> {
                    r.skip(size)
                    if (pad == 1L) r.readByte()
                }
                "ANIM" -> {
                    seen.animated = true
                    copyWebpChunk(r, out, chunkHeader, size, pad)
                }
                "ANMF" -> {
                    seen.animated = true
                    filterAnmf(r, raf, out, size)
                    if (pad == 1L) r.readByte()
                }
                "VP8 ", "VP8L", "ALPH" -> copyWebpChunk(r, out, chunkHeader, size, pad)
                "ICCP" -> {
                    val data = r.readMetadata(size)
                    if (pad == 1L) r.readByte()
                    if (data == null || data.size < 4) throw Broken()
                    val kept = minOf(data.size.toLong(), u32be(data, 0)).toInt()
                    out.write(chunkHeader, 0, 4)
                    writeU32le(out, kept.toLong())
                    out.write(data, 0, kept)
                    if (kept % 2 == 1) out.write(0)
                }
                else -> {
                    r.skip(size)
                    if (pad == 1L) r.readByte()
                }
            }
            pos += size + pad
        }
        val total = raf.length()
        if (total - 8 > 0xFFFFFFFFL) throw Broken()
        raf.seek(4)
        writeU32le(out, total - 8)
    }

    private fun copyWebpChunk(
        r: Reader,
        out: OutputStream,
        header: ByteArray,
        size: Long,
        pad: Long,
    ) {
        out.write(header, 0, 4)
        writeU32le(out, size)
        r.copyTo(out, size)
        if (pad == 1L) {
            r.readByte()
            out.write(0)
        }
    }

    private fun filterAnmf(r: Reader, raf: RandomAccessFile, out: OutputStream, size: Long) {
        if (size < 16L) throw Broken()
        val frameHeader = ByteArray(16)
        r.readFully(frameHeader)
        out.write("ANMF".toByteArray(Charsets.ISO_8859_1))
        val sizePos = raf.filePointer
        writeU32le(out, 0L)
        out.write(frameHeader)
        var used = 16L
        var newSize = 16L
        while (used < size) {
            if (size - used < 8L) throw Broken()
            val header = ByteArray(8)
            r.readFully(header)
            used += 8
            val fourcc = String(header, 0, 4, Charsets.ISO_8859_1)
            val innerSize = u32le(header, 4)
            val innerPad = innerSize and 1L
            if (innerSize > size - used || innerSize + innerPad > size - used) throw Broken()
            val keep = fourcc == "VP8 " || fourcc == "VP8L" || fourcc == "ALPH"
            if (keep) {
                out.write(header)
                r.copyTo(out, innerSize)
                if (innerPad == 1L) {
                    r.readByte()
                    out.write(0)
                }
                newSize += 8 + innerSize + innerPad
            } else {
                r.skip(innerSize + innerPad)
            }
            used += innerSize + innerPad
        }
        val end = raf.filePointer
        raf.seek(sizePos)
        writeU32le(out, newSize)
        raf.seek(end)
    }

    // GIF

    private fun stripGif(r: Reader, output: OutputStream, seen: Seen) {
        val header = ByteArray(13)
        r.readFully(header)
        val magic = String(header, 0, 6, Charsets.ISO_8859_1)
        if (magic != "GIF87a" && magic != "GIF89a") throw Broken()
        output.write(header)
        val packed = header[10].u()
        if ((packed and 0x80) != 0) {
            val table = 3 * (1 shl ((packed and 0x07) + 1))
            r.copyTo(output, table.toLong())
        }
        var frames = 0
        while (true) {
            when (val block = r.readByte()) {
                0x3B -> {
                    output.write(0x3B)
                    if (frames == 0) throw Broken()
                    return
                }
                0x21 -> {
                    val label = r.readByte()
                    when (label) {
                        0xF9 -> {
                            if (r.readByte() != 4) throw Broken()
                            output.write(byteArrayOf(0x21, 0xF9.toByte(), 4) + r.readBytes(4) + 0)
                            dropGifBlocks(r)
                        }
                        0xFE, 0x01 -> dropGifBlocks(r)
                        0xFF -> {
                            val firstSize = r.readByte()
                            if (firstSize == 0) continue
                            val first = ByteArray(firstSize)
                            r.readFully(first)
                            val app = if (firstSize >= 11) String(first, 0, 11, Charsets.ISO_8859_1) else ""
                            val keep = app == "NETSCAPE2.0" || app == "ANIMEXTS1.0"
                            if (keep) {
                                if (app == "NETSCAPE2.0") seen.animated = true
                                copyGifLoop(r, output, first.copyOf(11))
                            } else {
                                dropGifBlocks(r)
                            }
                        }
                        else -> dropGifBlocks(r)
                    }
                }
                0x2C -> {
                    frames++
                    if (frames > 1) seen.animated = true
                    output.write(0x2C)
                    val image = ByteArray(9)
                    r.readFully(image)
                    output.write(image)
                    val local = image[8].u()
                    if ((local and 0x80) != 0) {
                        val table = 3 * (1 shl ((local and 0x07) + 1))
                        r.copyTo(output, table.toLong())
                    }
                    output.write(r.readByte())
                    copyGifBlocks(r, output)
                }
                else -> throw Broken()
            }
        }
    }

    private fun copyGifBlocks(r: Reader, output: OutputStream) {
        while (true) {
            val size = r.readByte()
            output.write(size)
            if (size == 0) return
            r.copyTo(output, size.toLong())
        }
    }

    /** From an application block only the number of rounds stays. */
    private fun copyGifLoop(r: Reader, output: OutputStream, app: ByteArray) {
        var rounds: ByteArray? = null
        while (true) {
            val size = r.readByte()
            if (size == 0) break
            val block = r.readBytes(size)
            if (rounds == null && size == 3 && block[0].u() == 1) rounds = block
        }
        if (rounds != null) output.write(byteArrayOf(0x21, 0xFF.toByte(), 11) + app + 3 + rounds + 0)
    }

    private fun dropGifBlocks(r: Reader) {
        while (true) {
            val size = r.readByte()
            if (size == 0) return
            r.skip(size.toLong())
        }
    }

    // Reading with bounds

    private class Broken : Exception()

    private class Reader(private val input: InputStream) {
        private val buffer = ByteArray(BUFFER_SIZE)
        private var position = 0
        private var limit = 0

        private fun fill(): Boolean {
            if (position < limit) return true
            val read = input.read(buffer)
            if (read <= 0) return false
            position = 0
            limit = read
            return true
        }

        fun readByte(): Int {
            if (!fill()) throw Broken()
            return buffer[position++].u()
        }

        fun readFully(target: ByteArray, offset: Int = 0, count: Int = target.size) {
            if (count < 0 || offset < 0 || offset + count > target.size) throw Broken()
            var done = 0
            while (done < count) {
                if (!fill()) throw Broken()
                val take = minOf(count - done, limit - position)
                buffer.copyInto(target, offset + done, position, position + take)
                position += take
                done += take
            }
        }

        fun readBytes(count: Int): ByteArray {
            if (count < 0 || count > MAX_METADATA) throw Broken()
            val bytes = ByteArray(count)
            readFully(bytes)
            return bytes
        }

        fun readMetadata(count: Long): ByteArray? {
            if (count < 0) throw Broken()
            if (count > MAX_METADATA) {
                skip(count)
                return null
            }
            return readBytes(count.toInt())
        }

        fun skip(count: Long) {
            if (count < 0) throw Broken()
            var left = count
            while (left > 0) {
                if (!fill()) throw Broken()
                val take = minOf(left, (limit - position).toLong()).toInt()
                position += take
                left -= take
            }
        }

        fun copyTo(output: OutputStream, count: Long) {
            if (count < 0) throw Broken()
            var left = count
            while (left > 0) {
                if (!fill()) throw Broken()
                val take = minOf(left, (limit - position).toLong()).toInt()
                output.write(buffer, position, take)
                position += take
                left -= take
            }
        }
    }

    private class RafStream(private val raf: RandomAccessFile) : OutputStream() {
        override fun write(b: Int) = raf.write(b)
        override fun write(b: ByteArray, off: Int, len: Int) = raf.write(b, off, len)
    }

    private fun Byte.u(): Int = toInt() and 0xFF

    private fun u16(bytes: ByteArray, at: Int, little: Boolean): Int {
        if (at < 0 || at + 2 > bytes.size) return -1
        val a = bytes[at].u()
        val b = bytes[at + 1].u()
        return if (little) a or (b shl 8) else (a shl 8) or b
    }

    private fun u32(bytes: ByteArray, at: Int, little: Boolean): Long {
        if (at < 0 || at + 4 > bytes.size) return -1L
        val a = bytes[at].toLong() and 0xFF
        val b = bytes[at + 1].toLong() and 0xFF
        val c = bytes[at + 2].toLong() and 0xFF
        val d = bytes[at + 3].toLong() and 0xFF
        return if (little) a or (b shl 8) or (c shl 16) or (d shl 24) else (a shl 24) or (b shl 16) or (c shl 8) or d
    }

    private fun u32be(bytes: ByteArray, at: Int): Long = u32(bytes, at, little = false)

    private fun u32le(bytes: ByteArray, at: Int): Long = u32(bytes, at, little = true)

    private fun putU32be(bytes: ByteArray, at: Int, value: Long) {
        bytes[at] = ((value shr 24) and 0xFF).toByte()
        bytes[at + 1] = ((value shr 16) and 0xFF).toByte()
        bytes[at + 2] = ((value shr 8) and 0xFF).toByte()
        bytes[at + 3] = (value and 0xFF).toByte()
    }

    private fun putU32le(bytes: ByteArray, at: Int, value: Long) {
        bytes[at] = (value and 0xFF).toByte()
        bytes[at + 1] = ((value shr 8) and 0xFF).toByte()
        bytes[at + 2] = ((value shr 16) and 0xFF).toByte()
        bytes[at + 3] = ((value shr 24) and 0xFF).toByte()
    }

    private fun writeU32le(output: OutputStream, value: Long) {
        val bytes = ByteArray(4)
        putU32le(bytes, 0, value)
        output.write(bytes)
    }
}
