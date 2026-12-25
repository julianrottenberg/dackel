package nod.client

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import kotlinx.coroutines.runBlocking
import nod.client.data.AppSettings
import nod.client.data.LockAfter
import nod.client.logic.AppLock
import nod.client.logic.ChatUiLogic
import nod.client.logic.ClipboardText
import nod.client.logic.LinkLogic
import nod.client.logic.LiveEvent
import nod.client.logic.LiveState
import nod.client.logic.LiveStream
import nod.client.logic.QuickReplyLogic
import nod.client.logic.SafeJson
import nod.client.logic.SpokenText
import nod.client.markdown.MAX_PLAIN_CHARS
import nod.client.markdown.MarkdownBlock
import nod.client.markdown.parseMarkdown
import nod.client.model.PresentationBody
import nod.client.model.PresentationParser
import nod.client.ui.PastedSecret
import nod.client.ui.clearCopied
import nod.client.ui.clearCopiedIfOwed
import nod.client.ui.copySensitiveText
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** What the security audit before the first public release found. */
@RunWith(RobolectricTestRunner::class)
class AuditTest {
    private val context = RuntimeEnvironment.getApplication()
    private val clipboard = context.getSystemService(ClipboardManager::class.java)

    @Test
    fun aHiddenCharacterDoesNotCarryClearPastTheQuestion() {
        for (text in listOf("/clear", "\uFEFF/clear", " \uFEFF /clear", "\u00A0/clear")) {
            assertTrue(text, QuickReplyLogic.isCommand(text))
            assertFalse(text, QuickReplyLogic.sendsHere(text))
        }
        assertTrue(QuickReplyLogic.sendsHere("Hello"))
    }

    @Test
    fun onlyPrivateAddressesAreTheOwnNetwork() {
        fun own(host: String) = LinkLogic.factsOf("https://$host/").ownNetwork
        for (host in listOf("[::1]", "[fd7a:115c:a1e0::1]", "[fc00::1]", "[fe80::1]", "[febf::1]")) assertTrue(host, own(host))
        for (host in listOf("[2606:4700:4700::1111]", "[::ffff:8.8.8.8]", "[::2]", "[fec0::1]", "[ff02::1]")) assertFalse(host, own(host))
    }

    @Test
    fun deepJsonIsAnErrorAndNotACrash() {
        for (text in listOf("[".repeat(1_000_000), "{\"a\":".repeat(300_000), "'\"'" + "[".repeat(1_000_000))) {
            assertThrows(JSONException::class.java) { SafeJson.array(text) }
            assertThrows(JSONException::class.java) { SafeJson.obj(text) }
        }
        // A strict reader stops at this comment, Android's parser does not.
        assertThrows(JSONException::class.java) { SafeJson.array("[/* \" */" + "[".repeat(1_000_000)) }
        // Android's parser would read this one, but whoever walks through it later might not.
        assertThrows(JSONException::class.java) { SafeJson.array("[".repeat(150) + "]".repeat(150)) }
        assertEquals("[[[ \\\" {{{", SafeJson.obj("""{"text":"[[[ \\\" {{{"}""").getString("text"))
        assertEquals(200, SafeJson.array("[" + List(200) { "[1]" }.joinToString(",") + "]").length())
    }

    @Test
    fun aHugeCardStaysSmall() {
        val points = JSONArray().apply { repeat(30_000) { put(JSONObject().put("label", "p$it").put("value", it)) } }
        val series = JSONArray().apply { repeat(50) { put(JSONObject().put("label", "s").put("points", points)) } }
        val chart = PresentationParser.parse(JSONObject().put("type", "chart").put("title", "T").put("series", series))
        assertTrue((chart?.body as PresentationBody.Chart).series.sumOf { it.points.size } in 1..5_000)

        val nodes = JSONArray().apply { repeat(50_000) { put(JSONObject().put("id", "n$it").put("label", "x")) } }
        val diagram = PresentationParser.parse(JSONObject().put("type", "diagram").put("title", "T").put("nodes", nodes))
        assertEquals(500, (diagram?.body as PresentationBody.Diagram).nodes.size)

        val many = JSONArray().apply { repeat(2_000) { put(JSONObject().put("label", "c")) } }
        val compare = PresentationParser.parse(JSONObject().put("type", "compare").put("title", "T").put("columns", many).put("rows", many))
        val table = compare?.body as PresentationBody.Compare
        assertTrue(table.columns.size * table.rows.size in 1..5_000)
    }

    @Test
    fun aNumberBeyondReasonIsNotDrawn() {
        val points = """[{"label":"a","value":1e308},{"label":"b","value":-1e308},{"label":"c","value":4}]"""
        val chart = PresentationParser.parse(JSONObject("""{"type":"chart","title":"T","series":[{"label":"s","points":$points}]}"""))
        assertEquals(listOf(4.0), (chart?.body as PresentationBody.Chart).series.single().points.map { it.value })
    }

    @Test
    fun hiddenCharactersInCardsAreShownAndLinksStayWhole() {
        val card = PresentationParser.parse(
            JSONObject("""{"type":"facts","title":"T\u202E","items":[{"label":"Bank","value":"ab\u202Ecd"}],"sources":[{"label":"s\u200B","url":"https://example.org/\u200B"}]}"""),
        )
        assertEquals("T[U+202E]", card?.title)
        assertEquals("ab[U+202E]cd", (card?.body as PresentationBody.Facts).items.single().value)
        assertEquals("s[U+200B]", card.sources.single().label)
        assertEquals("https://example.org/\u200B", card.sources.single().url)
    }

    @Test
    fun hiddenCharactersInPreviewsAreShown() {
        assertEquals("Pay [U+202E]now", ChatUiLogic.stripMarkdown("Pay **\u202Enow**"))
        assertEquals("the words still have room", "[U+200B]".repeat(15) + "Hello", ChatUiLogic.stripMarkdown("\u200B".repeat(15) + "Hello"))
        assertEquals("Dev ❤️", ChatUiLogic.stripMarkdown("Dev ❤️"))
        assertEquals("ab and [U+0041]", ClipboardText.unmark("a[U+202E]b and [U+0041]"))
        // The letter tapped on the screen is found again behind a marker.
        assertEquals("a\u202Eb", SpokenText.unmarked("a\u202Ebcd", "a[U+202E]b".length))
    }

    @Test
    fun anAnswerWithoutAnEndStopsGrowing() {
        var state = LiveState()
        repeat(100) { state = LiveStream.apply(state, LiveEvent.Delta("t", "turn", null, "s", "x".repeat(10_000), false), "t") }
        assertEquals(LiveStream.MAX_LIVE_CHARS, state.answers.single().text.length)
        repeat(1_000) { state = LiveStream.apply(state, LiveEvent.Delta("t", "turn", null, "s$it", "x", false), "t") }
        assertEquals(LiveStream.MAX_ANSWERS, state.answers.size)
        val tail = parseMarkdown("y".repeat(5_000_000)).blocks.last() as MarkdownBlock.PlainText
        assertEquals(MAX_PLAIN_CHARS + 1, tail.text.length)
    }

    @Test
    fun lockingTakesAwayWhatWasCopiedHereAndNothingElse() {
        copySensitiveText(context, "message", "Hello Ben")
        clearCopied(context)
        assertFalse(clipboard.hasPrimaryClip())
        // Nothing is owed any more once something new was copied.
        copySensitiveText(context, "message", "Hello Ada")
        clearCopiedIfOwed(context)
        assertTrue(clipboard.hasPrimaryClip())
        clipboard.setPrimaryClip(ClipData.newPlainText("", "from another app"))
        clearCopied(context)
        assertEquals("from another app", clipboard.primaryClip?.getItemAt(0)?.text)
    }

    @Test
    fun theLockSaysOnceThatItClosed() {
        var time = 0L
        var closed = 0
        val lock = AppLock { time }.apply { engaged = { closed++ } }
        lock.configure(AppSettings(serverUrl = "https://nod.example.ts.net", token = "t".repeat(40), lockAfter = LockAfter.FIVE_MINUTES), deviceSecure = true, sampleMode = false)
        lock.activityStarted()
        lock.unlock()
        lock.screenOff()
        lock.screenOff()
        assertEquals(1, closed)
    }

    @Test
    fun aPastedSecretLeavesTheClipboardWithItsField() {
        val system = object : Clipboard {
            override val nativeClipboard get() = clipboard
            override suspend fun getClipEntry(): ClipEntry? = clipboard.primaryClip?.let(::ClipEntry)
            override suspend fun setClipEntry(clipEntry: ClipEntry?) = Unit
        }
        fun clip(text: String, time: Long) {
            val clip = ClipData.newPlainText("", text)
            ClipDescription::class.java.getDeclaredMethod("setTimestamp", Long::class.javaPrimitiveType).apply { isAccessible = true }.invoke(clip.description, time)
            clipboard.setPrimaryClip(clip)
        }
        clip("sk-example", 1_000)
        val field = PastedSecret(system, clipboard)
        // Looking at it is not pasting it.
        runBlocking { field.getClipEntry() }
        field.typed("something else")
        field.typed("typed by hand: sk-example")
        field.forget()
        assertNotNull(clipboard.primaryClip)
        runBlocking { field.getClipEntry() }
        field.typed("sk-example")
        field.forget()
        assertNull(clipboard.primaryClip)
    }
}
