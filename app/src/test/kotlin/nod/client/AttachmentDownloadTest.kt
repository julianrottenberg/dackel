package nod.client

import android.content.Intent
import android.net.Uri
import nod.client.logic.AttachmentLogic
import nod.client.logic.AttachmentOpen
import nod.client.model.Artifact
import nod.client.net.ApiException
import nod.client.net.DownloadResult
import nod.client.net.HttpRequest
import nod.client.net.HttpResponse
import nod.client.net.HttpTransport
import nod.client.net.NodApiClient
import nod.client.net.StreamResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream

private class DownloadFakeTransport(
    private val status: Int = 200,
    private val headers: Map<String, String> = emptyMap(),
    private val chunks: List<ByteArray> = emptyList(),
    private val errorBody: String = "",
) : HttpTransport {
    val requests = mutableListOf<HttpRequest>()
    var headersSeen: Map<String, String> = emptyMap()

    override fun execute(request: HttpRequest): HttpResponse = HttpResponse(500, emptyMap(), "")

    override fun stream(request: HttpRequest, onLine: (String) -> Unit): StreamResult = StreamResult(200, "")

    override fun download(
        request: HttpRequest,
        onHeaders: (Int, Map<String, String>) -> Unit,
        onBytes: (ByteArray, Int) -> Unit,
    ): DownloadResult {
        requests += request
        onHeaders(status, headers)
        if (status in 200..299) {
            for (chunk in chunks) onBytes(chunk, chunk.size)
            return DownloadResult(status, "")
        }
        return DownloadResult(status, errorBody)
    }
}

@RunWith(RobolectricTestRunner::class)
class AttachmentDownloadTest {
    private val token = "synthetic-test-token-not-a-real-secret"
    private val artifactId = "c1111111-1111-4111-8111-111111111111"

    private fun artifact(
        size: Long = 1_048_576,
        mime: String = "image/png",
        url: String = "/api/artifacts/$artifactId",
    ) = Artifact(
        id = artifactId,
        name = "Ada notes.png",
        mimeType = mime,
        size = size,
        url = url,
    )

    @Test
    fun downloadUsesAuthenticatedArtifactRouteAndStreamsChunks() {
        val transport = DownloadFakeTransport(
            headers = mapOf("content-length" to "6"),
            chunks = listOf("Ada".toByteArray(), "!!".toByteArray()),
        )
        val out = ByteArrayOutputStream()
        NodApiClient(transport, token).downloadArtifact(artifact(size = 5), AttachmentLogic.MAX_IMAGE_FETCH_BYTES) { buffer, count ->
            out.write(buffer, 0, count)
        }
        assertEquals("Ada!!", out.toString(Charsets.UTF_8.name()))
        val request = transport.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/api/artifacts/$artifactId", request.path)
        assertEquals("Bearer $token", request.headers["Authorization"])
        assertFalse(request.headers.keys.any { it.equals("Host", ignoreCase = true) })
        assertFalse(request.toString().contains(token))
    }

    @Test
    fun downloadNeverUsesTheServerSuppliedUrlAsAHost() {
        val transport = DownloadFakeTransport(chunks = listOf(byteArrayOf(1)))
        NodApiClient(transport, token).downloadArtifact(
            artifact(size = 1, url = "https://evil.example.org/steal"),
            1024,
        ) { _, _ -> }
        val request = transport.requests.single()
        assertEquals("/api/artifacts/$artifactId", request.path)
        assertFalse(request.path.contains("evil.example.org"))
    }

    @Test
    fun declaredSizeOverTheCapIsRejectedBeforeAnyRequest() {
        val transport = DownloadFakeTransport(chunks = listOf(byteArrayOf(1)))
        try {
            NodApiClient(transport, token).downloadArtifact(artifact(size = 1025), 1024) { _, _ -> }
            fail("expected rejection")
        } catch (error: ApiException) {
            assertEquals(413, error.status)
        }
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun contentLengthOverTheCapIsRejectedBeforeReadingBytes() {
        val transport = DownloadFakeTransport(
            headers = mapOf("content-length" to "5000"),
            chunks = listOf(ByteArray(10)),
        )
        try {
            NodApiClient(transport, token).downloadArtifact(artifact(size = 10), 1024) { _, _ -> }
            fail("expected rejection")
        } catch (error: ApiException) {
            assertEquals(413, error.status)
        }
        assertTrue(transport.requests.isNotEmpty())
    }

    @Test
    fun actualStreamOverTheCapIsCutOff() {
        val transport = DownloadFakeTransport(chunks = listOf(ByteArray(600), ByteArray(600)))
        var written = 0
        try {
            NodApiClient(transport, token).downloadArtifact(artifact(size = 10), 1024) { _, count ->
                written += count
            }
            fail("expected rejection")
        } catch (error: ApiException) {
            assertEquals(413, error.status)
        }
        assertEquals(600, written)
    }

    @Test
    fun errorStatusBecomesAnApiExceptionWithoutTheBody() {
        val transport = DownloadFakeTransport(
            status = 404,
            errorBody = """{"error":"File not found.","secret":"$token"}""",
        )
        try {
            NodApiClient(transport, token).downloadArtifact(artifact(size = 10), 1024) { _, _ -> }
            fail("expected rejection")
        } catch (error: ApiException) {
            assertEquals(404, error.status)
            assertEquals("File not found.", error.message)
            assertFalse(error.message!!.contains(token))
        }
    }

    @Test
    fun imageSampleSizeKeepsTheLongestEdgeWithin1600() {
        assertEquals(1, AttachmentLogic.imageSampleSize(1600, 1200))
        assertEquals(2, AttachmentLogic.imageSampleSize(2000, 1000))
        assertEquals(4, AttachmentLogic.imageSampleSize(4000, 3000))
        assertEquals(4, AttachmentLogic.imageSampleSize(1000, 4001))
        assertEquals(4, AttachmentLogic.imageSampleSize(3201, 1000))
        assertEquals(1, AttachmentLogic.imageSampleSize(0, 0))
        assertTrue(AttachmentLogic.isDisplayableImage("image/png"))
        assertTrue(AttachmentLogic.isDisplayableImage("IMAGE/JPEG"))
        assertFalse(AttachmentLogic.isDisplayableImage("image/svg+xml"))
        assertFalse(AttachmentLogic.isDisplayableImage("application/pdf"))
    }

    @Test
    fun fileTypeMapsMimeTypesToIconCategories() {
        assertEquals(AttachmentLogic.FileType.IMAGE, AttachmentLogic.fileType("image/png"))
        assertEquals(AttachmentLogic.FileType.IMAGE, AttachmentLogic.fileType("IMAGE/JPEG"))
        assertEquals(AttachmentLogic.FileType.PDF, AttachmentLogic.fileType("application/pdf"))
        assertEquals(AttachmentLogic.FileType.PDF, AttachmentLogic.fileType("Application/PDF; charset=binary"))
        assertEquals(AttachmentLogic.FileType.TEXT, AttachmentLogic.fileType("text/plain"))
        assertEquals(AttachmentLogic.FileType.TEXT, AttachmentLogic.fileType("text/markdown"))
        assertEquals(AttachmentLogic.FileType.DOCUMENT, AttachmentLogic.fileType("application/msword"))
        assertEquals(AttachmentLogic.FileType.DOCUMENT, AttachmentLogic.fileType("application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
        assertEquals(AttachmentLogic.FileType.SPREADSHEET, AttachmentLogic.fileType("application/vnd.ms-excel"))
        assertEquals(AttachmentLogic.FileType.SPREADSHEET, AttachmentLogic.fileType("text/csv"))
        assertEquals(AttachmentLogic.FileType.ARCHIVE, AttachmentLogic.fileType("application/zip"))
        assertEquals(AttachmentLogic.FileType.ARCHIVE, AttachmentLogic.fileType("application/x-tar"))
        assertEquals(AttachmentLogic.FileType.ARCHIVE, AttachmentLogic.fileType("application/gzip"))
        assertEquals(AttachmentLogic.FileType.AUDIO, AttachmentLogic.fileType("audio/mpeg"))
        assertEquals(AttachmentLogic.FileType.AUDIO, AttachmentLogic.fileType("audio/ogg"))
        assertEquals(AttachmentLogic.FileType.VIDEO, AttachmentLogic.fileType("video/mp4"))
        assertEquals(AttachmentLogic.FileType.VIDEO, AttachmentLogic.fileType("video/webm"))
        assertEquals(AttachmentLogic.FileType.GENERIC, AttachmentLogic.fileType("application/octet-stream"))
        assertEquals(AttachmentLogic.FileType.GENERIC, AttachmentLogic.fileType(""))
        assertEquals(AttachmentLogic.FileType.GENERIC, AttachmentLogic.fileType("application/json"))
    }

    @Test
    fun openIntentViewsTheReturnedDocumentUriWithReadGrant() {
        val uri = Uri.parse("content://com.example.docs/document/ada-1")
        val intent = AttachmentOpen.viewIntent(uri, "text/plain")
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(uri, intent.data)
        assertEquals("text/plain", intent.type)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val odd = AttachmentOpen.viewIntent(uri, "text/plain\r\nX-Evil: 1")
        assertEquals("application/octet-stream", odd.type)
    }
}
