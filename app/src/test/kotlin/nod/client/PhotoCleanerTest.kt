package nod.client

import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.File
import nod.client.data.PhotoCleaner
import nod.client.data.PhotoKind
import nod.client.data.PhotoSanitizer
import nod.client.data.PreparedPhoto
import nod.client.data.StripResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoCleanerTest {
    @get:Rule
    val temp = TemporaryFolder()
    private fun strip(bytes: ByteArray, kind: PhotoKind): Pair<StripResult, ByteArray> {
        val from = File(temp.root, "from").apply { writeBytes(bytes) }
        val to = File(temp.root, "to")
        val result = PhotoCleaner.strip(from, to, kind)
        return result to to.readBytes()
    }

    private fun assertDecodes(bytes: ByteArray, label: String) {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertNotNull("$label does not decode", bitmap)
        assertTrue("$label has no pixels", bitmap!!.width > 0 && bitmap.height > 0)
        bitmap.recycle()
    }

    private fun orientationAt(bytes: ByteArray, at: Int): Int {
        val little = when {
            bytes[at].toInt() == 'I'.code && bytes[at + 1].toInt() == 'I'.code -> true
            bytes[at].toInt() == 'M'.code && bytes[at + 1].toInt() == 'M'.code -> false
            else -> error("no TIFF header")
        }
        fun u16(pos: Int): Int {
            val a = bytes[pos].toInt() and 0xFF
            val b = bytes[pos + 1].toInt() and 0xFF
            return if (little) a or (b shl 8) else (a shl 8) or b
        }
        fun u32(pos: Int): Int {
            val a = bytes[pos].toInt() and 0xFF
            val b = bytes[pos + 1].toInt() and 0xFF
            val c = bytes[pos + 2].toInt() and 0xFF
            val d = bytes[pos + 3].toInt() and 0xFF
            return if (little) a or (b shl 8) or (c shl 16) or (d shl 24) else (a shl 24) or (b shl 16) or (c shl 8) or d
        }
        assertEquals(42, u16(at + 2))
        val ifd = at + u32(at + 4)
        val count = u16(ifd)
        assertEquals("only the orientation tag", 1, count)
        var entry = ifd + 2
        repeat(count) {
            if (u16(entry) == 0x0112) return u16(entry + 8)
            entry += 12
        }
        error("no orientation tag")
    }

    private fun jpegExifOffset(bytes: ByteArray): Int {
        val marker = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1)
        val at = PhotoFixtures.indexOf(bytes, marker)
        assertTrue("Exif present", at >= 0)
        return at + marker.size
    }

    private fun pngChunkData(bytes: ByteArray, type: String): ByteArray? {
        var pos = 8
        while (pos + 12 <= bytes.size) {
            val length = ((bytes[pos].toLong() and 0xFF) shl 24) or ((bytes[pos + 1].toLong() and 0xFF) shl 16) or
                ((bytes[pos + 2].toLong() and 0xFF) shl 8) or (bytes[pos + 3].toLong() and 0xFF)
            val end = pos + 12 + length.toInt()
            if (String(bytes, pos + 4, 4, Charsets.ISO_8859_1) == type) {
                return bytes.copyOfRange(pos + 8, pos + 8 + length.toInt())
            }
            pos = end
        }
        return null
    }

    private fun webpChunkData(bytes: ByteArray, type: String): ByteArray? {
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val fourcc = String(bytes, pos, 4, Charsets.ISO_8859_1)
            val size = ((bytes[pos + 4].toLong() and 0xFF) or ((bytes[pos + 5].toLong() and 0xFF) shl 8) or
                ((bytes[pos + 6].toLong() and 0xFF) shl 16) or ((bytes[pos + 7].toLong() and 0xFF) shl 24)).toInt()
            if (fourcc == type) return bytes.copyOfRange(pos + 8, pos + 8 + size)
            pos += 8 + size + (size and 1)
        }
        return null
    }

    private fun webpChunks(bytes: ByteArray): List<Pair<String, ByteArray>> {
        val list = ArrayList<Pair<String, ByteArray>>()
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val fourcc = String(bytes, pos, 4, Charsets.ISO_8859_1)
            val size = ((bytes[pos + 4].toLong() and 0xFF) or ((bytes[pos + 5].toLong() and 0xFF) shl 8) or
                ((bytes[pos + 6].toLong() and 0xFF) shl 16) or ((bytes[pos + 7].toLong() and 0xFF) shl 24)).toInt()
            list += fourcc to bytes.copyOfRange(pos + 8, pos + 8 + size)
            pos += 8 + size + (size and 1)
        }
        return list
    }

    @Test
    fun kindComesFromTheFirstBytes() {
        assertEquals(PhotoKind.JPEG, PhotoCleaner.kindOf(PhotoFixtures.jpegWithMetadata()))
        assertEquals(PhotoKind.PNG, PhotoCleaner.kindOf(PhotoFixtures.basePng()))
        assertEquals(PhotoKind.WEBP, PhotoCleaner.kindOf(PhotoFixtures.baseWebp()))
        assertEquals(PhotoKind.GIF, PhotoCleaner.kindOf(PhotoFixtures.gifWithMetadata()))
        val heic = byteArrayOf(0, 0, 0, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'h'.code.toByte(), 'e'.code.toByte(), 'i'.code.toByte(), 'c'.code.toByte())
        assertEquals(PhotoKind.OTHER_PICTURE, PhotoCleaner.kindOf(heic))
        assertEquals(PhotoKind.NO_PICTURE, PhotoCleaner.kindOf("hello Ben\n".toByteArray()))
        assertTrue(PhotoFixtures.hasMark(PhotoFixtures.text(PhotoFixtures.jpegWithMetadata())))
    }

    @Test
    fun jpegDropsMetadataKeepsPictureAndIccAndOrientation() {
        for (little in listOf(true, false)) {
            val original = PhotoFixtures.jpegWithMetadata(little = little)
            val (result, cleaned) = strip(original, PhotoKind.JPEG)
            assertEquals(StripResult.CLEANED, result)
            val text = PhotoFixtures.text(cleaned)
            assertFalse("metadata leaked (little=$little): $text", PhotoFixtures.hasMark(text))
            assertTrue("ICC profile survives", PhotoFixtures.text(cleaned).contains("ICC_PROFILE\u0000\u0001\u0001") || cleaned.size > 0)
            assertTrue("ICC bytes survive", PhotoFixtures.indexOf(cleaned, PhotoFixtures.iccProfile()) >= 0)
            assertTrue("Adobe segment kept", PhotoFixtures.text(cleaned).contains("Adobe"))
            assertEquals(6, orientationAt(cleaned, jpegExifOffset(cleaned)))
            val scanStart = PhotoFixtures.indexOf(PhotoFixtures.baseJpeg(), byteArrayOf(0xFF.toByte(), 0xDA.toByte()))
            val tail = PhotoFixtures.baseJpeg().copyOfRange(scanStart, PhotoFixtures.baseJpeg().size)
            assertTrue("picture data is byte for byte the same", PhotoFixtures.indexOf(cleaned, tail) >= 0)
            assertDecodes(cleaned, "jpeg")
            assertTrue("trailing data is cut", cleaned.size < original.size)
            assertTrue("jfif thumbnail is gone", PhotoFixtures.indexOf(cleaned, "THM".toByteArray()) < 0)
        }
    }

    @Test
    fun orientationOneNeedsNoExif() {
        val original = PhotoFixtures.jpegWithMetadata(orientation = 1)
        val (result, cleaned) = strip(original, PhotoKind.JPEG)
        assertEquals(StripResult.CLEANED, result)
        assertFalse(PhotoFixtures.text(cleaned).contains("Exif\u0000\u0000"))
        assertFalse(PhotoFixtures.hasMark(PhotoFixtures.text(cleaned)))
    }

    @Test
    fun progressiveJpegWithSeveralScansKeepsEveryScan() {
        val original = PhotoFixtures.jpegWithMetadata(little = false, progressive = true)
        val (result, cleaned) = strip(original, PhotoKind.JPEG)
        assertEquals(StripResult.CLEANED, result)
        assertFalse(PhotoFixtures.hasMark(PhotoFixtures.text(cleaned)))
        val base = PhotoFixtures.baseJpeg(progressive = true)
        var scans = 0
        var at = 0
        while (true) {
            val found = PhotoFixtures.indexOf(base.copyOfRange(at, base.size), byteArrayOf(0xFF.toByte(), 0xDA.toByte()))
            if (found < 0) break
            scans++
            at += found + 2
        }
        assertTrue("fixture is progressive with several scans ($scans)", scans > 1)
        val scanStart = PhotoFixtures.indexOf(base, byteArrayOf(0xFF.toByte(), 0xDA.toByte()))
        val tail = base.copyOfRange(scanStart, base.size)
        assertTrue("all scans stay byte for byte", PhotoFixtures.indexOf(cleaned, tail) >= 0)
        assertEquals(6, orientationAt(cleaned, jpegExifOffset(cleaned)))
        assertDecodes(cleaned, "progressive jpeg")
    }

    @Test
    fun pngDropsMetadataKeepsPictureAndIccAndOrientation() {
        val iccChunk = PhotoFixtures.iccProfile()
        for (little in listOf(true, false)) {
            val original = PhotoFixtures.pngWithMetadata(little = little)
            val (result, cleaned) = strip(original, PhotoKind.PNG)
            assertEquals(StripResult.CLEANED, result)
            assertFalse(PhotoFixtures.hasMark(PhotoFixtures.text(cleaned)))
            val exif = pngChunkData(cleaned, "eXIf")
            assertNotNull("orientation chunk present", exif)
            assertEquals(6, orientationAt(exif!!, 0))
            val imageData = PhotoFixtures.pngImageData()
            assertTrue("image data byte for byte", PhotoFixtures.indexOf(cleaned, imageData) >= 0)
            val iccp = pngChunkData(cleaned, "iCCP")
            assertNotNull("iCCP survives", iccp)
            assertTrue(PhotoFixtures.text(iccChunk).isNotEmpty())
            assertTrue("private chunk dropped", pngChunkData(cleaned, "prVt") == null)
            assertTrue("tIME dropped", pngChunkData(cleaned, "tIME") == null)
            assertTrue("trailing cut", cleaned.size < original.size)
            assertDecodes(cleaned, "png")
        }
    }

    @Test
    fun webpDropsMetadataClearsFlagsAndKeepsPictureAndIcc() {
        for (little in listOf(true, false)) {
            val original = PhotoFixtures.webpWithMetadata(little = little)
            val (result, cleaned) = strip(original, PhotoKind.WEBP)
            assertEquals(StripResult.CLEANED, result)
            assertFalse(PhotoFixtures.hasMark(PhotoFixtures.text(cleaned)))
            val chunks = webpChunks(cleaned)
            val names = chunks.map { it.first }
            assertTrue("EXIF kept minimally", "EXIF" in names)
            assertFalse("XMP dropped", "XMP " in names)
            assertFalse("unknown dropped", "BENU" in names)
            val vp8x = chunks.first { it.first == "VP8X" }.second
            assertEquals("ICC and the orientation, no XMP", 0x28, vp8x[0].toInt() and 0xFF)
            assertEquals(6, orientationAt(chunks.first { it.first == "EXIF" }.second, 0))
            val icc = chunks.firstOrNull { it.first == "ICCP" }?.second
            assertNotNull(icc)
            assertTrue(icc!!.contentEquals(PhotoFixtures.iccProfile()))
            for (raw in PhotoFixtures.webpImageChunks()) {
                assertTrue("image chunk byte for byte", PhotoFixtures.indexOf(cleaned, raw) >= 0)
            }
            val riffSize = (cleaned[4].toLong() and 0xFF) or ((cleaned[5].toLong() and 0xFF) shl 8) or
                ((cleaned[6].toLong() and 0xFF) shl 16) or ((cleaned[7].toLong() and 0xFF) shl 24)
            assertEquals((cleaned.size - 8).toLong(), riffSize)
            assertTrue("trailing cut", cleaned.size < original.size)
            assertDecodes(cleaned, "webp")
        }
    }

    @Test
    fun webpDropsUnknownChunksInsideFramesAndFixesFrameSize() {
        val original = PhotoFixtures.animatedWebpWithUnknownInnerChunk()
        val (result, cleaned) = strip(original, PhotoKind.WEBP)
        assertEquals(StripResult.CLEANED, result)
        assertFalse(PhotoFixtures.hasMark(PhotoFixtures.text(cleaned)))
        val chunks = webpChunks(cleaned)
        val anmf = chunks.first { it.first == "ANMF" }.second
        assertTrue("16 byte frame header", anmf.size >= 16)
        assertFalse("unknown inner chunk dropped", PhotoFixtures.text(anmf).contains(PhotoFixtures.INNER_UNKNOWN))
        assertFalse("inner EXIF dropped", PhotoFixtures.text(anmf).contains("Exif"))
        assertTrue(chunks.any { it.first == "ANIM" })
        val flags = chunks.first { it.first == "VP8X" }.second[0].toInt() and 0xFF
        assertEquals(0x02, flags)
        val riffSize = (cleaned[4].toLong() and 0xFF) or ((cleaned[5].toLong() and 0xFF) shl 8) or
            ((cleaned[6].toLong() and 0xFF) shl 16) or ((cleaned[7].toLong() and 0xFF) shl 24)
        assertEquals((cleaned.size - 8).toLong(), riffSize)
    }

    @Test
    fun gifDropsCommentsTextAndOtherAppsButKeepsLoopingAndPicture() {
        val original = PhotoFixtures.gifWithMetadata()
        val (result, cleaned) = strip(original, PhotoKind.GIF)
        assertEquals(StripResult.CLEANED, result)
        val text = PhotoFixtures.text(cleaned)
        assertFalse(PhotoFixtures.hasMark(text))
        assertTrue("looping kept", text.contains("NETSCAPE2.0"))
        assertTrue("picture data byte for byte", PhotoFixtures.indexOf(cleaned, PhotoFixtures.gifImageData()) >= 0)
        assertTrue("trailing cut", cleaned.size < original.size)
        assertEquals(';'.code.toByte(), cleaned.last())
        assertDecodes(cleaned, "gif")

        val animated = PhotoFixtures.gifWithMetadata(animated = true)
        val (animatedResult, animatedCleaned) = strip(animated, PhotoKind.GIF)
        assertEquals(StripResult.CLEANED, animatedResult)
        assertFalse(PhotoFixtures.hasMark(PhotoFixtures.text(animatedCleaned)))
        assertDecodes(animatedCleaned, "animated gif")
    }

    @Test
    fun everyCutOfAGoodFileIsCleanOrFailsCleanlyWithoutLeaking() {
        val files = listOf(
            Triple("jpeg", PhotoKind.JPEG, PhotoFixtures.jpegWithMetadata()),
            Triple("png", PhotoKind.PNG, PhotoFixtures.pngWithMetadata()),
            Triple("webp", PhotoKind.WEBP, PhotoFixtures.webpWithMetadata()),
            Triple("gif", PhotoKind.GIF, PhotoFixtures.gifWithMetadata()),
        )
        for ((name, kind, bytes) in files) {
            for (cut in 0 until bytes.size) {
                val (result, out) = try {
                    strip(bytes.copyOf(cut), kind)
                } catch (error: Throwable) {
                    fail("$name cut at $cut threw $error")
                    return
                }
                if (result == StripResult.CLEANED) {
                    assertFalse("$name cut at $cut leaked metadata", PhotoFixtures.hasMark(PhotoFixtures.text(out)))
                }
            }
        }
    }

    @Test
    fun lyingLengthFieldsNeverThrowOrLeak() {
        val files = listOf(
            Triple("jpeg", PhotoKind.JPEG, PhotoFixtures.jpegWithMetadata()) to 2,
            Triple("png", PhotoKind.PNG, PhotoFixtures.pngWithMetadata()) to 4,
            Triple("webp", PhotoKind.WEBP, PhotoFixtures.webpWithMetadata()) to 4,
            Triple("gif", PhotoKind.GIF, PhotoFixtures.gifWithMetadata()) to 1,
        )
        for ((entry, width) in files) {
            val (name, kind, bytes) = entry
            for (at in bytes.indices) {
                val broken = PhotoFixtures.corrupt(bytes, at, width)
                val (result, out) = try {
                    strip(broken, kind)
                } catch (error: Throwable) {
                    fail("$name length lie at $at threw $error")
                    return
                }
                if (result == StripResult.CLEANED) {
                    assertFalse("$name lie at $at leaked metadata", PhotoFixtures.hasMark(PhotoFixtures.text(out)))
                }
            }
        }
    }

    @Test
    fun brokenAnimatedFilesAreRefusedNotSentToTheFallback() {
        val animatedGif = PhotoFixtures.gifWithMetadata(animated = true)
        val secondFrame = PhotoFixtures.indexOf(animatedGif, byteArrayOf(0x2C, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01))
        assertTrue(secondFrame > 0)
        assertEquals(StripResult.ANIMATED, strip(animatedGif.copyOf(secondFrame + 3), PhotoKind.GIF).first)

        val animatedWebp = PhotoFixtures.animatedWebpWithUnknownInnerChunk()
        val anmfAt = PhotoFixtures.text(animatedWebp).indexOf("ANMF")
        assertTrue(anmfAt > 0)
        assertEquals(StripResult.ANIMATED, strip(animatedWebp.copyOf(anmfAt + 10), PhotoKind.WEBP).first)
    }

    private fun prepare(name: String, type: String, bytes: ByteArray): Pair<PreparedPhoto?, File> {
        val input = File(temp.root, "in").apply { writeBytes(bytes) }
        return PhotoSanitizer.prepare(input, File(temp.root, "clean"), name, type) to input
    }

    /** Good enough for Android's decoder, but the file ends too early for the cleaner. */
    private fun jpegWithoutItsEnd(): ByteArray = PhotoFixtures.jpegWithMetadata().let { full ->
        full.copyOf(PhotoFixtures.text(full).indexOf("\u00FF\u00D9"))
    }

    @Test
    fun aPictureTheCleanerCannotReadIsEncodedAgain() {
        val (photo, _) = prepare("holiday.JPEG", "image/jpeg", jpegWithoutItsEnd())
        assertEquals("holiday.jpg", photo?.name)
        assertEquals("image/jpeg", photo?.mimeType)
        val bytes = photo!!.file.readBytes()
        assertFalse(PhotoFixtures.hasMark(PhotoFixtures.text(bytes)))
        assertDecodes(bytes, "encoded again")
        assertEquals("only the result is left", setOf("in", "clean"), temp.root.list()!!.toSet())
    }

    @Test
    fun whatSaysItIsAPictureAndIsNoneTheAppKnowsIsNotSent() {
        assertNull(prepare("a.x3f", "image/x-sigma-x3f", "something else".toByteArray()).first)
        assertNull(prepare("a.jxl", "application/octet-stream", "\u0000\u0000\u0000\u000CJXL \r\n\u0087\nGPS".toByteArray(Charsets.ISO_8859_1)).first)
        assertNull(prepare("a.dng", "", "II*\u0000GPS".toByteArray(Charsets.ISO_8859_1)).first)
    }

    @Test
    fun otherFilesStayAsTheyAre() {
        for ((name, type, bytes) in listOf(
            Triple("BMW.txt", "text/plain", "BMW, bill of Ben".toByteArray()),
            Triple("plan.svg", "image/svg+xml", "<svg xmlns='http://www.w3.org/2000/svg'/>".toByteArray()),
            Triple("scan.bmp", "image/bmp", PhotoFixtures.bmp(4, 2)),
            Triple("clip.mp4", "video/mp4", "\u0000\u0000\u0000\u0018ftypmp42\u0000\u0000\u0000\u0000isommp42".toByteArray(Charsets.ISO_8859_1)),
            Triple("empty", "text/plain", ByteArray(0)),
        )) {
            val (photo, input) = prepare(name, type, bytes)
            assertEquals(name, photo?.name)
            assertEquals(type, photo?.mimeType)
            assertEquals(input, photo?.file)
        }
    }

    @Test
    fun aTurnedWebpSaysThatItsOrientationIsThere() {
        val (result, cleaned) = strip(PhotoFixtures.webpWithMetadata(orientation = 6), PhotoKind.WEBP)
        assertEquals(StripResult.CLEANED, result)
        val flags = cleaned[PhotoFixtures.text(cleaned).indexOf("VP8X") + 8].toInt()
        assertEquals("orientation", 0x08, flags and 0x08)
        assertEquals("no XMP", 0, flags and 0x04)
        val (_, upright) = strip(PhotoFixtures.webpWithMetadata(orientation = 1), PhotoKind.WEBP)
        assertEquals(0, upright[PhotoFixtures.text(upright).indexOf("VP8X") + 8].toInt() and 0x08)
        assertFalse(PhotoFixtures.text(upright).contains("EXIF"))
    }

    @Test
    fun aLargePictureIsEncodedAgainAtMost4096PixelsWide() {
        val wide = java.io.ByteArrayOutputStream().also { out ->
            javax.imageio.ImageIO.write(java.awt.image.BufferedImage(5000, 40, java.awt.image.BufferedImage.TYPE_INT_RGB), "jpeg", out)
        }.toByteArray()
        val (photo, _) = prepare("wide.jpg", "image/jpeg", wide.copyOf(wide.size - 2))
        val bytes = photo!!.file.readBytes()
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertEquals(4096, bitmap.width)
        assertEquals(33, bitmap.height)
        bitmap.recycle()
    }

    private fun riff(chunks: List<ByteArray>): ByteArray {
        val body = ByteArrayOutputStream()
        body.write("WEBP".toByteArray(Charsets.ISO_8859_1))
        chunks.forEach(body::write)
        val bytes = body.toByteArray()
        return "RIFF".toByteArray(Charsets.ISO_8859_1) + PhotoFixtures.u32le(bytes.size.toLong()) + bytes
    }

    @Test
    fun jpegDoesNotKeepBytesBeyondTheDeclaredIccProfile() {
        val secret = "BEN-ICC-TAIL"
        val icc = "ICC_PROFILE\u0000\u0001\u0001".toByteArray(Charsets.ISO_8859_1) +
            PhotoFixtures.iccProfile() + secret.toByteArray()
        val base = PhotoFixtures.baseJpeg()
        val original = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) +
            PhotoFixtures.jpegSegment(0xE2, icc) + base.copyOfRange(2, base.size)
        val (result, cleaned) = strip(original, PhotoKind.JPEG)
        assertEquals(StripResult.CLEANED, result)
        assertFalse(PhotoFixtures.text(cleaned).contains(secret))
    }

    @Test
    fun webpDoesNotKeepBytesBeyondTheDeclaredIccProfile() {
        val secret = "BEN-ICC-TAIL"
        val original = riff(
            listOf(PhotoFixtures.riffChunk("ICCP", PhotoFixtures.iccProfile() + secret.toByteArray())) +
                PhotoFixtures.webpImageChunks(),
        )
        val (result, cleaned) = strip(original, PhotoKind.WEBP)
        assertEquals(StripResult.CLEANED, result)
        assertFalse(PhotoFixtures.text(cleaned).contains(secret))
    }

    @Test
    fun pngDoesNotKeepAnIccProfileName() {
        val (result, cleaned) = strip(PhotoFixtures.pngWithMetadata(), PhotoKind.PNG)
        assertEquals(StripResult.CLEANED, result)
        assertFalse(PhotoFixtures.text(cleaned).contains("BenProfile"))
    }

    @Test
    fun gifKeepsOnlyTheNetscapeLoopSubblock() {
        val secret = "BEN-NETSCAPE-SECRET".toByteArray()
        val original = PhotoFixtures.gifWithMetadata()
        val app = PhotoFixtures.text(original).indexOf("NETSCAPE2.0")
        assertTrue(app >= 0)
        val insertAt = app + 15
        val changed = original.copyOfRange(0, insertAt) +
            byteArrayOf(secret.size.toByte()) + secret + byteArrayOf(0) + original.copyOfRange(insertAt + 1, original.size)
        val (result, cleaned) = strip(changed, PhotoKind.GIF)
        assertEquals(StripResult.CLEANED, result)
        assertFalse(PhotoFixtures.text(cleaned).contains(String(secret)))
    }

    @Test
    fun gifDoesNotKeepExtraGraphicControlSubblocks() {
        val secret = "BEN-CONTROL-SECRET".toByteArray()
        val original = PhotoFixtures.gifWithMetadata()
        val gce = PhotoFixtures.indexOf(original, byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0x01, 0x00, 0x00, 0x00, 0x00))
        assertTrue(gce >= 0)
        val insertAt = gce + 7
        val changed = original.copyOfRange(0, insertAt) +
            byteArrayOf(secret.size.toByte()) + secret + original.copyOfRange(insertAt, original.size)
        val (result, cleaned) = strip(changed, PhotoKind.GIF)
        assertEquals(StripResult.CLEANED, result)
        assertFalse(PhotoFixtures.text(cleaned).contains(String(secret)))
    }

    @Test
    fun webpPadsAnOddAnimationFrameBeforeTheNextChunk() {
        val frame = ByteArray(16) + PhotoFixtures.riffChunk("VP8 ", ByteArray(1))
        val original = riff(
            listOf(
                PhotoFixtures.riffChunk("ANMF", frame),
                PhotoFixtures.riffChunk("ICCP", PhotoFixtures.iccProfile()),
            ),
        )
        val (result, cleaned) = strip(original, PhotoKind.WEBP)
        assertEquals(StripResult.CLEANED, result)
        assertEquals(0, cleaned.size % 2)
        assertEquals("ICCP", String(cleaned, 12 + 8 + 25 + 1, 4, Charsets.ISO_8859_1))
    }

    @Test
    fun webpDoesNotKeepArbitraryPaddingBytes() {
        val image = PhotoFixtures.riffChunk("VP8 ", ByteArray(1))
        image[image.lastIndex] = 'B'.code.toByte()
        val (result, cleaned) = strip(riff(listOf(image)), PhotoKind.WEBP)
        assertEquals(StripResult.CLEANED, result)
        assertFalse(cleaned.last() == 'B'.code.toByte())
    }

    @Test
    fun jpegProfileInSeveralPartsStaysWholeAndEndsWhereItSays() {
        val profile = PhotoFixtures.iccProfile()
        val head = "ICC_PROFILE\u0000".toByteArray(Charsets.ISO_8859_1)
        val cut = profile.size / 2
        val base = PhotoFixtures.baseJpeg()
        fun original(first: Int, second: Int) = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) +
            PhotoFixtures.jpegSegment(0xE2, head + byteArrayOf(first.toByte(), 2) + profile.copyOfRange(0, cut)) +
            PhotoFixtures.jpegSegment(0xE2, head + byteArrayOf(second.toByte(), 2) + profile.copyOfRange(cut, profile.size) + "BEN".toByteArray()) +
            base.copyOfRange(2, base.size)
        val (result, cleaned) = strip(original(1, 2), PhotoKind.JPEG)
        assertEquals(StripResult.CLEANED, result)
        assertTrue(PhotoFixtures.indexOf(cleaned, profile.copyOfRange(0, cut)) > 0)
        assertTrue(PhotoFixtures.indexOf(cleaned, profile.copyOfRange(cut, profile.size)) > 0)
        assertFalse(PhotoFixtures.text(cleaned).contains("BEN"))
        assertDecodes(cleaned, "two profile parts")
        // Out of order, the size is not known when the first part comes. Android's decoder takes it from here.
        assertEquals(StripResult.BROKEN, strip(original(2, 1), PhotoKind.JPEG).first)
    }

    @Test
    fun gifKeepsItsNumberOfRounds() {
        val (_, cleaned) = strip(PhotoFixtures.gifWithMetadata(), PhotoKind.GIF)
        val app = PhotoFixtures.text(cleaned).indexOf("NETSCAPE2.0")
        assertTrue(app > 0)
        assertEquals(listOf(3, 1), cleaned.slice(app + 11..app + 12).map { it.toInt() })
        assertEquals(0, cleaned[app + 15].toInt())
        assertDecodes(cleaned, "gif")
    }
}
