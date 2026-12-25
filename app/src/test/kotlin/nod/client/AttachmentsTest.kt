package nod.client

import nod.client.model.Artifact
import nod.client.model.ModelParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AttachmentsTest {
    private val artifactId = "a1111111-1111-4111-8111-111111111111"

    private fun messageJson(): JSONObject = JSONObject(
        """
        {
          "id": "m1111111-1111-4111-8111-111111111111",
          "role": "user",
          "text": "",
          "createdAt": "2026-12-19T10:00:00Z",
          "attachments": [
            {
              "id": "$artifactId",
              "name": "notes for Ben.png",
              "mimeType": "image/png",
              "size": 2048,
              "url": "/api/artifacts/$artifactId",
              "source": "sticker",
              "version": {"id": "v1", "version": 1, "title": "Notes", "type": "images"}
            },
            {"id": "", "name": "ignored", "mimeType": "text/plain", "size": 1, "url": "/api/artifacts/x"},
            "not an object"
          ]
        }
        """.trimIndent(),
    )

    @Test
    fun parsesArtifactFieldsFromMessageAttachments() {
        val message = ModelParser.parseMessage(messageJson())
        assertEquals(1, message.attachments.size)
        val artifact = message.attachments.single()
        assertEquals(artifactId, artifact.id)
        assertEquals("notes for Ben.png", artifact.name)
        assertEquals("image/png", artifact.mimeType)
        assertEquals(2048L, artifact.size)
        assertEquals("/api/artifacts/$artifactId", artifact.url)
    }

    @Test
    fun messagesWithoutAttachmentsGetAnEmptyList() {
        val message = ModelParser.parseMessage(
            JSONObject("""{"id":"m2","role":"assistant","text":"Hello Ada","createdAt":"2026-12-19T10:00:00Z"}"""),
        )
        assertTrue(message.attachments.isEmpty())
        val nulls = ModelParser.parseMessage(
            JSONObject("""{"id":"m3","role":"assistant","text":"Hi","createdAt":"2026-12-19T10:00:00Z","attachments":null}"""),
        )
        assertTrue(nulls.attachments.isEmpty())
    }

    @Test
    fun everyMessageListUsesTheSameAttachmentParser() {
        val state = ModelParser.parseState(
            JSONObject(
                """
                {
                  "threadId": "t1",
                  "configuration": {"llmReady": true},
                  "messages": [${messageJson()}]
                }
                """.trimIndent(),
            ),
        )
        assertEquals(artifactId, state.messages.single().attachments.single().id)
        val page = ModelParser.parsePage(
            JSONObject("""{"messages":[${messageJson()}],"hasMore":false}"""),
        )
        assertEquals(artifactId, page.messages.single().attachments.single().id)
    }

    @Test
    fun artifactDefaultsAreSafeForMissingValues() {
        val message = ModelParser.parseMessage(
            JSONObject(
                """
                {"id":"m4","role":"assistant","text":"","createdAt":"2026-12-19T10:00:00Z",
                 "attachments":[{"id":"$artifactId"}]}
                """.trimIndent(),
            ),
        )
        val artifact: Artifact = message.attachments.single()
        assertEquals(artifactId, artifact.id)
        assertEquals("", artifact.name)
        assertEquals("application/octet-stream", artifact.mimeType)
        assertEquals(0L, artifact.size)
        assertEquals("", artifact.url)
    }
}
