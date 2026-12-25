package nod.client

import java.io.File
import java.io.RandomAccessFile
import nod.client.logic.AttachmentLogic
import nod.client.net.DownloadResult
import nod.client.net.FileBody
import nod.client.net.HttpRequest
import nod.client.net.HttpResponse
import nod.client.net.HttpTransport
import nod.client.net.NodApiClient
import nod.client.net.StreamResult
import org.json.JSONObject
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

private class UploadFakeTransport : HttpTransport {
    val requests = mutableListOf<HttpRequest>()
    val responses = ArrayDeque<String>()

    override fun execute(request: HttpRequest): HttpResponse {
        requests += request
        val body = responses.removeFirstOrNull() ?: """{"error":"no stub"}"""
        return HttpResponse(200, emptyMap(), body)
    }

    override fun stream(request: HttpRequest, onLine: (String) -> Unit): StreamResult = StreamResult(200, "")

    override fun download(
        request: HttpRequest,
        onHeaders: (Int, Map<String, String>) -> Unit,
        onBytes: (ByteArray, Int) -> Unit,
    ): DownloadResult = DownloadResult(500, """{"error":"no stub"}""")
}

@RunWith(RobolectricTestRunner::class)
class UploadTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val token = "synthetic-test-token-not-a-real-secret"
    private val artifactId = "b1111111-1111-4111-8111-111111111111"

    private fun tempFile(name: String, bytes: ByteArray): File =
        temp.newFile(name).apply { writeBytes(bytes) }

    @Test
    fun uploadRequestUsesOneFileFieldAndBearerAuth() {
        val file = tempFile("ben.txt", "hello Ada".toByteArray())
        val request = AttachmentLogic.uploadRequest(
            body = FileBody(file),
            name = "notes for Ben.txt",
            mimeType = "text/plain",
            token = token,
            boundary = "test-boundary-123",
        )
        assertEquals("POST", request.method)
        assertEquals("/api/uploads", request.path)
        assertEquals("Bearer $token", request.headers["Authorization"])
        assertEquals("application/json", request.headers["Accept"])
        assertEquals("multipart/form-data; boundary=test-boundary-123", request.headers["Content-Type"])
        assertFalse(request.headers.keys.any { it.equals("Host", ignoreCase = true) })
        assertNull(request.body)
        assertEquals(FileBody(file), request.bodySource)
        val prefixBytes = requireNotNull(request.bodyPrefix)
        val suffixBytes = requireNotNull(request.bodySuffix)
        assertEquals(file.length(), request.bodyLength - prefixBytes.size - suffixBytes.size)
        val prefix = String(prefixBytes, Charsets.UTF_8)
        val suffix = String(suffixBytes, Charsets.UTF_8)
        assertTrue(prefix.startsWith("--test-boundary-123\r\n"))
        assertTrue(prefix.contains("Content-Disposition: form-data; name=\"file\"; filename=\"notes for Ben.txt\"\r\n"))
        assertTrue(prefix.endsWith("Content-Type: text/plain\r\n\r\n"))
        assertEquals("\r\n--test-boundary-123--\r\n", suffix)
        assertFalse(request.toString().contains(token))
        assertFalse(request.toString().contains("hello Ada"))
    }

    @Test
    fun uploadRejectsAFileOverNinetyMiBBeforeStarting() {
        val huge = temp.newFile("big.bin")
        RandomAccessFile(huge, "rw").use { it.setLength(AttachmentLogic.MAX_UPLOAD_BYTES + 1) }
        try {
            AttachmentLogic.uploadRequest(FileBody(huge), "big.bin", "application/octet-stream", token, "b")
            fail("expected rejection")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        val empty = tempFile("empty.txt", ByteArray(0))
        try {
            AttachmentLogic.uploadRequest(FileBody(empty), "empty.txt", "text/plain", token, "b")
            fail("expected rejection")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        val atLimit = temp.newFile("limit.bin")
        RandomAccessFile(atLimit, "rw").use { it.setLength(AttachmentLogic.MAX_UPLOAD_BYTES) }
        val request = AttachmentLogic.uploadRequest(FileBody(atLimit), "limit.bin", "application/octet-stream", token, "b")
        assertEquals(AttachmentLogic.MAX_UPLOAD_BYTES, atLimit.length())
        assertNotNull(request.bodySource)
    }

    @Test
    fun uploadContentTypeAndNameAreSafeInThePartHeaders() {
        val file = tempFile("x.txt", "Ada".toByteArray())
        val request = AttachmentLogic.uploadRequest(
            body = FileBody(file),
            name = "C:\\Users\\Ben\\bad\r\nX-Evil: 1\".txt",
            mimeType = "text/plain\r\nX-Evil: 1",
            token = token,
            boundary = "b",
        )
        val prefix = String(requireNotNull(request.bodyPrefix), Charsets.UTF_8)
        val headerLines = prefix.split("\r\n")
        assertTrue(headerLines.none { it.startsWith("X-Evil") })
        assertTrue(prefix.contains("filename=\"badX-Evil: 1_.txt\""))
        assertTrue(prefix.contains("Content-Type: application/octet-stream\r\n\r\n"))
        assertFalse(prefix.contains("\\"))
    }

    @Test
    fun apiUploadSendsTheRequestAndParsesTheArtifact() {
        val file = tempFile("ben.png", byteArrayOf(1, 2, 3))
        val transport = UploadFakeTransport()
        transport.responses += """
            {"id":"$artifactId","name":"ben.png","mimeType":"image/png","size":3,"url":"/api/artifacts/$artifactId"}
        """.trimIndent()
        val artifact = NodApiClient(transport, token).upload(file, "ben.png", "image/png")
        assertEquals(artifactId, artifact.id)
        assertEquals("ben.png", artifact.name)
        assertEquals("image/png", artifact.mimeType)
        assertEquals(3L, artifact.size)
        assertEquals("/api/artifacts/$artifactId", artifact.url)
        val request = transport.requests.single()
        assertEquals("/api/uploads", request.path)
        assertEquals("Bearer $token", request.headers["Authorization"])
        assertTrue(request.headers["Content-Type"]!!.startsWith("multipart/form-data; boundary="))
        assertEquals(FileBody(file), request.bodySource)
    }

    @Test
    fun renewPostsTheIdsAndParsesAvailableArtifacts() {
        val transport = UploadFakeTransport()
        transport.responses += """
            [{"id":"$artifactId","name":"ben.png","mimeType":"image/png","size":3,"url":"/api/artifacts/$artifactId"}]
        """.trimIndent()
        val api = NodApiClient(transport, token)
        val renewed = api.renewUploads(listOf(artifactId))
        assertEquals(artifactId, renewed.single().id)
        val request = transport.requests.single()
        assertEquals("POST", request.method)
        assertEquals("/api/uploads/renew", request.path)
        assertEquals("Bearer $token", request.headers["Authorization"])
        assertEquals("application/json", request.headers["Content-Type"])
        val body = JSONObject(String(request.body!!, Charsets.UTF_8))
        assertEquals(setOf("ids"), body.keys().asSequence().toSet())
        assertEquals(artifactId, body.getJSONArray("ids").getString(0))
    }

    @Test
    fun renewPayloadIsEmptyForNoIdsAndChunksAboveOneHundred() {
        val ids = (1..205).map { "%08d-1111-4111-8111-111111111111".format(it) }
        assertEquals(emptyList<JSONObject>(), AttachmentLogic.renewPayloads(emptyList()))
        val payloads = AttachmentLogic.renewPayloads(ids)
        assertEquals(listOf(100, 100, 5), payloads.map { it.getJSONArray("ids").length() })
        assertEquals(ids.first(), payloads.first().getJSONArray("ids").getString(0))
        assertEquals(ids.last(), payloads.last().getJSONArray("ids").getString(4))
    }

    @Test
    fun formatSizeAndSanitizeNameAndExpiryRule() {
        assertEquals("0 B", AttachmentLogic.formatSize(0))
        assertEquals("999 B", AttachmentLogic.formatSize(999))
        assertEquals("1 KB", AttachmentLogic.formatSize(1024))
        assertEquals("1.5 MB", AttachmentLogic.formatSize(1024L * 1024L + 512L * 1024L))
        assertEquals("notes for Ben.txt", AttachmentLogic.sanitizeFileName("../../tmp/notes for Ben.txt"))
        assertEquals("passwd", AttachmentLogic.sanitizeFileName("C:\\Windows\\passwd"))
        assertEquals("ada.txt", AttachmentLogic.sanitizeFileName("ada\u0000\n\r\u001f.txt"))
        assertEquals("file", AttachmentLogic.sanitizeFileName("..."))
        assertEquals("plan fdp.exe", AttachmentLogic.sanitizeFileName("plan \u202Efdp.exe"))
        val long = AttachmentLogic.sanitizeFileName("a".repeat(300) + ".pdf")
        assertEquals(100, long.length)
        assertTrue(long.endsWith("a.pdf"))
        assertEquals("file", AttachmentLogic.sanitizeFileName("/\\"))
        val hour = 60L * 60L * 1000L
        val uploaded = 1_000_000L
        assertFalse(AttachmentLogic.needsRenewal(uploaded, uploaded + 22 * hour))
        assertTrue(AttachmentLogic.needsRenewal(uploaded, uploaded + 23 * hour))
        assertTrue(AttachmentLogic.needsRenewal(uploaded, uploaded + 24 * hour))
        assertTrue(AttachmentLogic.needsRenewal(uploaded, uploaded - hour))
    }

    @Test
    fun pickerMediaNumberBecomesAPictureNameWithExtension() {
        assertEquals("picture-1000000027.png", AttachmentLogic.nameWithExtension("1000000027", "image/png"))
        assertEquals("picture-1000000027.jpg", AttachmentLogic.nameWithExtension("/media/1000000027", "image/jpeg; charset=binary"))
        assertEquals("picture.webp", AttachmentLogic.nameWithExtension(null, "image/webp"))
    }

    @Test
    fun namesThatAlreadyHaveAnExtensionKeepIt() {
        assertEquals("test-document.pdf", AttachmentLogic.nameWithExtension("test-document.pdf", "application/pdf"))
        assertEquals("holiday.JPG", AttachmentLogic.nameWithExtension("holiday.JPG", "image/jpeg"))
        assertEquals("notes", AttachmentLogic.nameWithExtension("notes", "application/octet-stream"))
    }

    @Test
    fun nameWithExtensionStillSanitises() {
        assertEquals("passwd.png", AttachmentLogic.nameWithExtension("../../etc/passwd", "image/png"))
        assertEquals("file", AttachmentLogic.nameWithExtension("", "application/octet-stream"))
    }
}
