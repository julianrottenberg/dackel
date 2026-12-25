package nod.client

import nod.client.logic.ArtifactBrowserLogic
import nod.client.logic.ArtifactSort
import nod.client.model.Artifact
import nod.client.model.ModelParser
import nod.client.net.ApiException
import nod.client.net.DownloadResult
import nod.client.net.HttpRequest
import nod.client.net.HttpResponse
import nod.client.net.HttpTransport
import nod.client.net.NodApiClient
import nod.client.net.StreamResult
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Locale

private class ArtifactFakeTransport(
    private val responseBodies: List<String>,
) : HttpTransport {
    constructor(responseBody: String) : this(listOf(responseBody))

    val requests = mutableListOf<HttpRequest>()

    override fun execute(request: HttpRequest): HttpResponse {
        requests += request
        val body = responseBodies.getOrElse(requests.size - 1) { responseBodies.last() }
        return HttpResponse(200, emptyMap(), body)
    }

    override fun stream(request: HttpRequest, onLine: (String) -> Unit): StreamResult =
        StreamResult(200, "")

    override fun download(
        request: HttpRequest,
        onHeaders: (Int, Map<String, String>) -> Unit,
        onBytes: (ByteArray, Int) -> Unit,
    ): DownloadResult = DownloadResult(200, "")
}

@RunWith(RobolectricTestRunner::class)
class ArtifactBrowserTest {
    private val token = "synthetic-test-token-not-a-real-secret"
    private val artifactId = "22222222-2222-4222-8222-222222222222"
    private val groupId = "11111111-1111-4111-8111-111111111111"

    private fun artifact(
        id: String = artifactId,
        name: String = "report.pdf",
        size: Long = 100,
        createdAt: String = "2026-01-02T03:04:05Z",
        title: String = "Quarterly report",
        type: String = "docs",
    ) = Artifact(
        id = id,
        name = name,
        mimeType = "application/pdf",
        size = size,
        url = "/api/artifacts/$id",
        title = title,
        type = type,
        groupId = groupId,
        version = 1,
        createdAt = createdAt,
    )

    private val listJson = """
        {
          "artifacts": [
            {
              "id": "$groupId",
              "title": "Quarterly report",
              "type": "docs",
              "version": 2,
              "createdAt": "2026-01-02T03:04:05Z",
              "artifact": {
                "id": "$artifactId",
                "name": "report.pdf",
                "mimeType": "application/pdf",
                "size": 1234,
                "url": "/api/artifacts/$artifactId",
                "version": {
                  "id": "$groupId",
                  "version": 2,
                  "title": "Quarterly report",
                  "type": "docs"
                }
              }
            }
          ]
        }
    """.trimIndent()

    @Test
    fun listArtifactsUsesQueryParametersAndParsesEntryFields() {
        val transport = ArtifactFakeTransport(listJson)
        val api = NodApiClient(transport, token)
        val items = api.listArtifacts(query = "annual report", type = "docs", sort = "title")
        val request = transport.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/api/artifacts?q=annual%20report&type=docs&sort=title", request.path)
        assertEquals("Bearer $token", request.headers["Authorization"])
        val item = items.single()
        assertEquals(artifactId, item.id)
        assertEquals(groupId, item.groupId)
        assertEquals("Quarterly report", item.title)
        assertEquals("docs", item.type)
        assertEquals(2, item.version)
        assertEquals("2026-01-02T03:04:05Z", item.createdAt)
        assertEquals("report.pdf", item.name)
        assertEquals("application/pdf", item.mimeType)
        assertEquals(1234L, item.size)
        assertEquals("/api/artifacts/$artifactId", item.url)
    }

    @Test
    fun listArtifactsWithoutFiltersUsesPlainRoute() {
        val transport = ArtifactFakeTransport("""{"artifacts":[]}""")
        val items = NodApiClient(transport, token).listArtifacts()
        assertEquals("/api/artifacts", transport.requests.single().path)
        assertTrue(items.isEmpty())
    }

    @Test
    fun listArtifactsFollowsNextCursorWithBeforeAndStopsWithoutNext() {
        val secondId = "33333333-3333-4333-8333-333333333333"
        val pageOne = """
            {
              "artifacts": [
                {
                  "id": "$groupId", "title": "First", "type": "docs", "version": 1,
                  "createdAt": "2026-01-03T00:00:00Z",
                  "artifact": {
                    "id": "$artifactId", "name": "first.txt", "mimeType": "text/plain",
                    "size": 10, "url": "/api/artifacts/$artifactId",
                    "version": {"id": "$groupId", "version": 1, "title": "First", "type": "docs"}
                  }
                }
              ],
              "next": "cursor/one+two"
            }
        """.trimIndent()
        val pageTwo = """
            {
              "artifacts": [
                {
                  "id": "$secondId", "title": "Second", "type": "files", "version": 1,
                  "createdAt": "2026-01-02T00:00:00Z",
                  "artifact": {
                    "id": "$secondId", "name": "second.txt", "mimeType": "text/plain",
                    "size": 20, "url": "/api/artifacts/$secondId",
                    "version": {"id": "$secondId", "version": 1, "title": "Second", "type": "files"}
                  }
                }
              ]
            }
        """.trimIndent()
        val transport = ArtifactFakeTransport(listOf(pageOne, pageTwo))
        val items = NodApiClient(transport, token).listArtifacts(query = "a b", sort = "newest")
        assertEquals(2, transport.requests.size)
        assertEquals("/api/artifacts?q=a%20b&sort=newest", transport.requests[0].path)
        assertEquals(
            "/api/artifacts?q=a%20b&sort=newest&before=cursor%2Fone%2Btwo",
            transport.requests[1].path,
        )
        assertEquals(listOf("First", "Second"), items.map { it.title })
        assertEquals(secondId, items[1].groupId)
    }

    @Test
    fun artifactVersionsParsesNewestFirstAndCarriesGroupId() {
        val body = """
            {
              "versions": [
                {
                  "version": 2,
                  "createdAt": "2026-01-03T04:05:06Z",
                  "artifact": {
                    "id": "$artifactId",
                    "name": "report-v2.pdf",
                    "mimeType": "application/pdf",
                    "size": 2000,
                    "url": "/api/artifacts/$artifactId",
                    "version": {"id": "$groupId", "version": 2, "title": "Report", "type": "docs"}
                  }
                },
                {
                  "version": 1,
                  "createdAt": "2026-01-02T04:05:06Z",
                  "artifact": {
                    "id": "$artifactId",
                    "name": "report-v1.pdf",
                    "mimeType": "application/pdf",
                    "size": 1000,
                    "url": "/api/artifacts/$artifactId",
                    "version": {"id": "$groupId", "version": 1, "title": "Report", "type": "docs"}
                  }
                }
              ]
            }
        """.trimIndent()
        val transport = ArtifactFakeTransport(body)
        val versions = NodApiClient(transport, token).artifactVersions(groupId)
        assertEquals("GET", transport.requests.single().method)
        assertEquals("/api/artifacts/$groupId/versions", transport.requests.single().path)
        assertEquals(2, versions.size)
        assertEquals(2, versions[0].version)
        assertEquals("2026-01-03T04:05:06Z", versions[0].createdAt)
        assertEquals(groupId, versions[0].groupId)
        assertEquals("Report", versions[0].title)
        assertEquals("docs", versions[0].type)
        assertEquals("report-v2.pdf", versions[0].name)
        assertEquals(2000L, versions[0].size)
        assertEquals(1, versions[1].version)
    }

    @Test
    fun artifactMetadataReturnsJsonAndParsesMetadata() {
        val body = """
            {
              "id": "$artifactId",
              "name": "report.pdf",
              "mimeType": "application/pdf",
              "size": 1234,
              "url": "/api/artifacts/$artifactId",
              "version": {"id": "$groupId", "version": 3, "title": "Report", "type": "docs"}
            }
        """.trimIndent()
        val transport = ArtifactFakeTransport(body)
        val json = NodApiClient(transport, token).artifactMetadata(artifactId)
        val request = transport.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/api/artifacts/$artifactId/metadata", request.path)
        assertEquals(artifactId, json.getString("id"))
        val metadata = ModelParser.parseArtifactMetadata(json)
        assertNotNull(metadata)
        assertEquals(artifactId, metadata!!.id)
        assertEquals(groupId, metadata.groupId)
        assertEquals(3, metadata.version)
        assertEquals("Report", metadata.title)
        assertEquals("docs", metadata.type)
        assertEquals(1234L, metadata.size)
    }

    @Test
    fun deleteArtifactUsesDeleteMethodAndReturnsBody() {
        val transport = ArtifactFakeTransport("""{"ok":true}""")
        val result = NodApiClient(transport, token).deleteArtifact(groupId)
        val request = transport.requests.single()
        assertEquals("DELETE", request.method)
        assertEquals("/api/artifacts/$groupId", request.path)
        assertTrue(result.optBoolean("ok"))
        assertFalse(request.toString().contains(token))
    }

    @Test
    fun invalidArtifactIdIsRefusedBeforeAnyRequest() {
        val transport = ArtifactFakeTransport("{}")
        val api = NodApiClient(transport, token)
        try {
            api.deleteArtifact("../other")
            fail("expected rejection")
        } catch (error: ApiException) {
            assertEquals(400, error.status)
        }
        try {
            api.artifactVersions("bad/path")
            fail("expected rejection")
        } catch (error: ApiException) {
            assertEquals(400, error.status)
        }
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun sortArtifactsOrdersByLargestNewestOldestAndName() {
        val small = artifact(id = "small", name = "zebra.txt", size = 10, title = "zebra", createdAt = "2026-01-03T00:00:00Z")
        val large = artifact(id = "large", name = "alpha.txt", size = 500, title = "Alpha", createdAt = "2026-01-01T00:00:00Z")
        val middle = artifact(id = "middle", name = "mango.txt", size = 100, title = "mango", createdAt = "2026-01-02T00:00:00Z")
        val items = listOf(small, large, middle)

        assertEquals(
            listOf("large", "middle", "small"),
            ArtifactBrowserLogic.sortArtifacts(items, ArtifactSort.LARGEST).map { it.id },
        )
        assertEquals(
            listOf("small", "middle", "large"),
            ArtifactBrowserLogic.sortArtifacts(items, ArtifactSort.NEWEST).map { it.id },
        )
        assertEquals(
            listOf("large", "middle", "small"),
            ArtifactBrowserLogic.sortArtifacts(items, ArtifactSort.OLDEST).map { it.id },
        )
        assertEquals(
            listOf("large", "middle", "small"),
            ArtifactBrowserLogic.sortArtifacts(items, ArtifactSort.NAME).map { it.id },
        )
    }

    @Test
    fun serverSortMapsUnsupportedLargestToNewest() {
        assertEquals("newest", ArtifactBrowserLogic.serverSort(ArtifactSort.NEWEST))
        assertEquals("newest", ArtifactBrowserLogic.serverSort(ArtifactSort.LARGEST))
        assertEquals("oldest", ArtifactBrowserLogic.serverSort(ArtifactSort.OLDEST))
        assertEquals("title", ArtifactBrowserLogic.serverSort(ArtifactSort.NAME))
    }

    @Test
    fun displayTitleFallsBackToNameThenId() {
        assertEquals("Quarterly report", ArtifactBrowserLogic.displayTitle(artifact()))
        assertEquals("report.pdf", ArtifactBrowserLogic.displayTitle(artifact(title = "")))
        assertEquals("abc", ArtifactBrowserLogic.displayTitle(artifact(id = "abc", title = "", name = "")))
    }

    @Test
    fun datesFormatInLocalStyleAndBlankStaysEmpty() {
        assertEquals("", ArtifactBrowserLogic.formatDate(""))
        assertEquals("", ArtifactBrowserLogic.formatDate(null))
        val formatted = ArtifactBrowserLogic.formatDate("2026-01-02T03:04:05Z", locale = Locale.US)
        assertTrue(formatted.contains("2026"))
        assertTrue(formatted.contains("2"))
        val dateTime = ArtifactBrowserLogic.formatDateTime("2026-01-02T03:04:05Z", locale = Locale.US)
        assertTrue(dateTime.contains("2026"))
        assertTrue(dateTime.length > formatted.length)
    }

    @Test
    fun metadataEndpointJsonParsesWithoutVersionField() {
        val json = JSONObject(
            """{"id":"$artifactId","name":"notes.txt","mimeType":"text/plain","size":12,"url":"/api/artifacts/$artifactId"}""",
        )
        val metadata = ModelParser.parseArtifactMetadata(json)
        assertNotNull(metadata)
        assertEquals("notes.txt", metadata!!.name)
        assertEquals("", metadata.groupId)
        assertEquals(0, metadata.version)
    }
}
