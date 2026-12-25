package nod.client

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import nod.client.data.NotificationContent
import nod.client.logic.NotificationKind
import nod.client.logic.NotificationLogic
import nod.client.logic.PendingNotification
import nod.client.logic.PostedItem
import nod.client.logic.SeenState
import nod.client.model.ModelParser
import nod.client.notify.NotificationChannels
import nod.client.notify.NotificationPoster
import nod.client.notify.HeldBackAlerts
import nod.client.notify.NodPoller
import nod.client.notify.AlertStore
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File

/** Withdrawn asks (M11), per-chat groups (L10) and honest kinds and names. */
@RunWith(RobolectricTestRunner::class)
class NotificationWithdrawGroupTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    @Before
    fun clean() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        manager.cancelAll()
        File(context.noBackupFilesDir, "bg/seen.json").delete()
    }

    @After
    fun cleanAfter() {
        manager.cancelAll()
    }

    private fun childNotifications(tag: String? = null): List<Notification> =
        manager.activeNotifications.filter { (tag == null || it.tag == tag) && !it.notification.isSummary() }.map { it.notification }

    private fun summaryNotifications(tag: String? = null): List<Notification> =
        manager.activeNotifications.filter { (tag == null || it.tag == tag) && it.notification.isSummary() }.map { it.notification }

    private fun Notification.isSummary(): Boolean = flags and Notification.FLAG_GROUP_SUMMARY != 0

    private fun clearMemoryOnly() {
        val field = NotificationPoster.javaClass.getDeclaredField("shown").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(NotificationPoster) as MutableMap<String, MutableSet<Int>>).clear()
    }

    private fun stateJson(messages: String, bots: String = "[]", hasEarlier: Boolean = false): String =
        """{"threadId":"t1","configuration":{"llmReady":true},"messages":$messages,"bots":$bots,"tasks":[],"turns":[],"hasEarlierMessages":$hasEarlier}"""

    @Test
    fun afterSuccessfulPollClosedAsksVanishEvenAfterRestartButOpenAndNewOnesStay() {
        val nod = FakeNod()
        val m0 = """{"id":"m0","role":"assistant","text":"Earlier","createdAt":"2026-12-24T08:00:00Z"}"""
        nod.on("GET /api/state", stateJson("[$m0]"))
        assertNotNull(NodPoller.poll(context, nod.api, 0))

        val ap = """{"id":"m-ap","role":"assistant","text":"","createdAt":"2026-12-24T09:00:00Z",
            "approval":{"id":"ap-1","state":"pending","title":"Send to Ben","app":"Mail"}}"""
        val q = """{"id":"m-q","role":"assistant","text":"Which day?","createdAt":"2026-12-24T09:01:00Z","answerChoicesPending":true}"""
        nod.on("GET /api/state", stateJson("[$m0,$ap,$q]"))
        assertNotNull(NodPoller.poll(context, nod.api, 1))
        assertEquals(2, childNotifications().size)
        assertEquals("two children make one group summary", 1, summaryNotifications().size)

        // Persisted bookkeeping carries what we posted, not RAM alone.
        assertEquals(2, AlertStore(context).load().postedItems.size)
        clearMemoryOnly()
        assertEquals("restart: RAM of poster is gone", 0, seenShownSize())
        assertEquals(2, AlertStore(context).load().postedItems.size)

        val answeredAp = ap.replace("\"pending\"", "\"approved\"")
        val answeredQ = q.replace("\"answerChoicesPending\":true", "\"answerChoicesPending\":false")
        val stillOpen = """{"id":"m-ap2","role":"assistant","text":"","createdAt":"2026-12-24T09:05:00Z",
            "approval":{"id":"ap-2","state":"pending","title":"Another mail","app":"Mail"}}"""
        val plain = """{"id":"m-plain","role":"assistant","text":"Plain hello","createdAt":"2026-12-24T09:06:00Z"}"""
        nod.on("GET /api/state", stateJson("[$m0,$answeredAp,$answeredQ,$stillOpen,$plain]"))
        assertNotNull(NodPoller.poll(context, nod.api, 2))

        val left = childNotifications()
        assertEquals("answered approval and answered question are withdrawn; new approval and plain message stay", 2, left.size)
        assertEquals(listOf("ap-2"), AlertStore(context).load().postedItems.map { it.id })
        assertEquals(1, summaryNotifications().size)
    }

    private fun seenShownSize(): Int {
        val field = NotificationPoster.javaClass.getDeclaredField("shown").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val map = field.get(NotificationPoster) as Map<String, MutableSet<Int>>
        return map.values.sumOf { it.size }
    }

    @Test
    fun helperAskWithdrawnWhenBotStopsNeedingYou() {
        val nod = FakeNod()
        val botsIdle = """[{"id":"bot-ada","name":"Ada","job":"Helps","status":"idle","question":null,"latestReply":{"id":"m1","at":"2026-12-24T08:00:00Z"},"lastMessage":{"from":"bot","text":"Hi","at":"2026-12-24T08:00:00Z"}}]"""
        nod.on("GET /api/state", stateJson("[]", botsIdle))
        NodPoller.poll(context, nod.api, 0)

        val botsAsking = """[{"id":"bot-ada","name":"Ada","job":"Helps","status":"needs_you","question":"Tea?","latestReply":{"id":"m2","at":"2026-12-24T09:00:00Z"},"lastMessage":{"from":"bot","text":"Tea?","at":"2026-12-24T09:00:00Z"}}]"""
        nod.on("GET /api/state", stateJson("[]", botsAsking))
        NodPoller.poll(context, nod.api, 1)
        val tag = NotificationPoster.tagFor(context, "bot-ada")
        assertEquals(1, childNotifications(tag).size)

        clearMemoryOnly()
        nod.on("GET /api/state", stateJson("[]", botsIdle))
        NodPoller.poll(context, nod.api, 2)
        assertEquals("answered on laptop: helper notification withdrawn", 0, childNotifications(tag).size)
        assertEquals(0, summaryNotifications(tag).size)
    }

    @Test
    fun failedOrUnreadablePollWithdrawsNothing() {
        val ap = """{"id":"m-ap","role":"assistant","text":"","createdAt":"2026-12-24T09:00:00Z",
            "approval":{"id":"ap-1","state":"pending","title":"Send to Ben","app":"Mail"}}"""
        val nod = FakeNod()
        nod.on("GET /api/state", stateJson("[]"))
        NodPoller.poll(context, nod.api, 0)
        nod.on("GET /api/state", stateJson("[$ap]"))
        NodPoller.poll(context, nod.api, 1)
        assertEquals(1, childNotifications().size)
        clearMemoryOnly()

        nod.on("GET /api/state", """{"error":"busy"}""", 503)
        assertEquals(null, NodPoller.poll(context, nod.api, 2))
        assertEquals("503 poll never withdraws", 1, childNotifications().size)

        nod.on("GET /api/state", "<html>not json</html>", 200)
        assertEquals(null, NodPoller.poll(context, nod.api, 3))
        assertEquals("partial/unreadable poll never withdraws", 1, childNotifications().size)
    }

    @Test
    fun itemsThatScrolledOutOfThe150NewestAreNeverWithdrawn() {
        val oldApproval = """{"id":"m-old","role":"assistant","text":"","createdAt":"2026-12-01T09:00:00Z",
            "approval":{"id":"ap-old","state":"pending","title":"Old card","app":"Mail"}}"""
        val baseline = NotificationLogic.decide(SeenState(), ModelParser.parseState(JSONObject(stateJson("[$oldApproval]")))).next
        // First posted when visible, then 150 newer messages push it out of state.messages.
        val postedDecision = NotificationLogic.decide(
            baseline,
            ModelParser.parseState(JSONObject(stateJson("[$oldApproval]"))),
        )
        assertTrue(postedDecision.items.isEmpty())

        val withOldPosted = baseline.copy(
            helpersInitialized = true,
            postedItems = listOf(PostedItem(NotificationKind.APPROVAL, "ap-old", NotificationLogic.MAIN_CHAT)),
        )
        NotificationPoster.post(
            context,
            nod.client.logic.NotificationDecision(
                listOf(PendingNotification(NotificationKind.APPROVAL, "ap-old", NotificationLogic.MAIN_CHAT)),
                withOldPosted,
            ),
        )
        assertEquals(1, childNotifications().size)

        val newer = (1..150).joinToString(",") { i ->
            """{"id":"new-$i","role":"assistant","text":"Answer $i","createdAt":"2026-12-24T10:${"%02d".format(i % 60)}:00Z"}"""
        }
        val scrolled = NotificationLogic.decide(
            withOldPosted,
            ModelParser.parseState(JSONObject(stateJson("[$newer]", hasEarlier = true))),
        )
        assertTrue("scrolled out of newest 150 is not taken away", scrolled.withdraw.none { it.id == "ap-old" })
        NotificationPoster.withdraw(context, scrolled.withdraw)
        assertEquals(1, childNotifications().size)

        // When it is still inside the window and closed on server, it is withdrawn.
        val closedInside = NotificationLogic.decide(
            withOldPosted,
            ModelParser.parseState(JSONObject(stateJson("""[${oldApproval.replace("\"pending\"", "\"done\"")}]""", hasEarlier = true))),
        )
        assertTrue(closedInside.withdraw.any { it.id == "ap-old" })
        NotificationPoster.withdraw(context, closedInside.withdraw)
        assertEquals(0, childNotifications().size)
    }

    @Test
    fun groupSummaryIsSilentContentFreeAndVanishesWithLastChildAndClearChat() {
        val tag = NotificationPoster.tagFor(context, NotificationLogic.MAIN_CHAT)
        val secret = "Secret tea for Ben"
        NotificationPoster.post(
            context,
            nod.client.logic.NotificationDecision(
                listOf(PendingNotification(NotificationKind.MESSAGE, "m1", NotificationLogic.MAIN_CHAT, secret)),
                SeenState(initialized = true),
            ),
            contentOverride = NotificationContent.FULL_TEXT,
        )
        assertEquals(1, childNotifications(tag).size)
        assertEquals("one child needs no summary", 0, summaryNotifications(tag).size)

        NotificationPoster.post(
            context,
            nod.client.logic.NotificationDecision(
                listOf(PendingNotification(NotificationKind.MESSAGE, "m2", NotificationLogic.MAIN_CHAT, secret)),
                SeenState(initialized = true),
            ),
            contentOverride = NotificationContent.FULL_TEXT,
        )
        assertEquals(2, childNotifications(tag).size)
        val summaries = summaryNotifications(tag)
        assertEquals(1, summaries.size)
        val summary = summaries.single()
        assertEquals(Notification.VISIBILITY_SECRET, summary.visibility)
        assertNull(summary.publicVersion)
        assertTrue(summary.actions.isNullOrEmpty())
        assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(summary.channelId).importance)
        assertEquals(tag, summary.group)
        for (key in listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT, Notification.EXTRA_SUB_TEXT)) {
            val value = summary.extras.getCharSequence(key)?.toString().orEmpty()
            assertFalse(value.contains("Secret"))
            assertFalse(value.contains("Ada"))
        }

        assertEquals(2, childNotifications(tag).size)
        NotificationPoster.clearChat(context, NotificationLogic.MAIN_CHAT)
        assertEquals("clearChat takes children and summary away", 0, manager.activeNotifications.count { it.tag == tag })
    }

    @Test
    fun withdrawingLastChildTakesGroupSummaryWithIt() {
        val tag = NotificationPoster.tagFor(context, NotificationLogic.MAIN_CHAT)
        val items = listOf(
            PendingNotification(NotificationKind.APPROVAL, "ap1", NotificationLogic.MAIN_CHAT),
            PendingNotification(NotificationKind.APPROVAL, "ap2", NotificationLogic.MAIN_CHAT),
        )
        NotificationPoster.post(context, nod.client.logic.NotificationDecision(items, SeenState(initialized = true)))
        assertEquals(2, childNotifications(tag).size)
        assertEquals(1, summaryNotifications(tag).size)

        val oneLeft = NotificationLogic.decide(
            SeenState(
                initialized = true,
                helpersInitialized = true,
                postedItems = items.map { PostedItem(it.kind, it.id, it.chatKey) },
            ),
            ModelParser.parseState(JSONObject(stateJson("""[{"id":"x","role":"assistant","createdAt":"2026-12-24T10:00:00Z",
                "approval":{"id":"ap2","state":"pending","title":"Keep","app":"Mail"}}]"""))),
        )
        NotificationPoster.withdraw(context, oneLeft.withdraw)
        assertEquals(1, childNotifications(tag).size)
        assertEquals(0, summaryNotifications(tag).size)

        val noneLeft = NotificationLogic.decide(
            oneLeft.next.copy(postedItems = listOf(PostedItem(NotificationKind.APPROVAL, "ap2", NotificationLogic.MAIN_CHAT))),
            ModelParser.parseState(JSONObject(stateJson("""[{"id":"x","role":"assistant","createdAt":"2026-12-24T10:00:00Z",
                "approval":{"id":"ap2","state":"done","title":"Keep","app":"Mail"}}]"""))),
        )
        NotificationPoster.withdraw(context, noneLeft.withdraw)
        assertEquals("summary vanishes with its last child", 0, manager.activeNotifications.count { it.tag == tag })
    }

    @Test
    fun helperNameAppearsOnlyInFullTextModeWithConsentProfileAnd40CharCut() {
        val longMarkedName = "Ada\u202E" + "x".repeat(60)
        val item = PendingNotification(
            NotificationKind.QUESTION,
            "ask-1",
            "bot-ada",
            previewText = "Secret question for Ben",
            helperName = longMarkedName,
        )
        val decision = nod.client.logic.NotificationDecision(listOf(item), SeenState(initialized = true))

        NotificationPoster.post(context, decision, contentOverride = NotificationContent.HIDDEN)
        var n = childNotifications().single()
        assertEquals(Notification.VISIBILITY_SECRET, n.visibility)
        assertFalse(n.extras.getCharSequence(Notification.EXTRA_TITLE).toString().contains("Ada"))
        assertFalse(n.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("Ada"))

        manager.cancelAll()
        NotificationPoster.post(context, decision, contentOverride = NotificationContent.TYPE_ONLY)
        n = childNotifications().single()
        assertFalse(n.extras.getCharSequence(Notification.EXTRA_TITLE).toString().contains("Ada"))
        assertTrue(n.extras.getCharSequence(Notification.EXTRA_TEXT).isNullOrBlank())

        manager.cancelAll()
        NotificationPoster.post(context, decision, contentOverride = NotificationContent.FULL_TEXT)
        n = childNotifications().single()
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
        assertTrue("helper name shown in FULL_TEXT", title.contains("Ada"))
        assertTrue("CON-2 marker for invisible bidi character", title.contains("[U+202E]"))
        assertFalse("no raw bidi control leaks", title.contains('\u202E'))
        val expectedHelper = context.getString(R.string.notif_helper_asks, nod.client.logic.ClipboardText.mark(longMarkedName).take(40))
        assertEquals(expectedHelper, title)
        // Lock screen version never carries the helper name or preview.
        val pub = n.publicVersion!!
        assertFalse(pub.extras.getCharSequence(Notification.EXTRA_TITLE).toString().contains("Ada"))
        assertFalse(pub.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("Secret"))
    }

    @Test
    fun aQuestionAnsweredWhileNotificationsWereOffIsNoNewMessage() {
        val nod = FakeNod()
        val m0 = """{"id":"m0","role":"assistant","text":"Earlier","createdAt":"2026-12-24T08:00:00Z"}"""
        val open = """{"id":"m-q","role":"assistant","text":"Which day?","createdAt":"2026-12-24T09:01:00Z","answerChoicesPending":true}"""
        nod.on("GET /api/state", stateJson("[$m0]"))
        NodPoller.poll(context, nod.api, 0)
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        nod.on("GET /api/state", stateJson("[$m0,$open]"))
        repeat(2) { NodPoller.poll(context, nod.api, 1) }
        nod.on("GET /api/state", stateJson("[$m0,${open.replace("true", "false")}]"))
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        repeat(2) { NodPoller.poll(context, nod.api, 2) }
        assertEquals(0, childNotifications().size)
        assertFalse("no mark stays behind", AlertStore(context).load().chatMessageIds.values.flatten().any { "held" in it })
    }

    @Test
    fun whatStillNeedsYouIsShownOnceNotificationsAreAllowedAgain() {
        val nod = FakeNod()
        val m0 = """{"id":"m0","role":"assistant","text":"Earlier","createdAt":"2026-12-24T08:00:00Z"}"""
        val idle = """[{"id":"bot-ada","name":"Ada","job":"Helps","status":"idle","question":null}]"""
        nod.on("GET /api/state", stateJson("[$m0]", idle))
        NodPoller.poll(context, nod.api, 0)
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val ap = """{"id":"m-ap","role":"assistant","text":"","createdAt":"2026-12-24T09:00:00Z",
            "approval":{"id":"ap-1","state":"pending","title":"Send to Ben","app":"Mail"}}"""
        val q = """{"id":"m-q","role":"assistant","text":"Which day?","createdAt":"2026-12-24T09:01:00Z","answerChoicesPending":true}"""
        val plain = """{"id":"m-plain","role":"assistant","text":"Plain hello","createdAt":"2026-12-24T09:06:00Z"}"""
        val asking = """[{"id":"bot-ada","name":"Ada","job":"Helps","status":"needs_you","question":"Tea?","lastMessage":{"from":"bot","text":"Tea?","at":"2026-12-24T09:00:00Z"}}]"""
        nod.on("GET /api/state", stateJson("[$m0,$ap,$q,$plain]", asking))
        repeat(2) { NodPoller.poll(context, nod.api, 1) }
        assertEquals(0, childNotifications().size)
        assertEquals("nothing was posted", emptyList<Any>(), AlertStore(context).load().postedItems)

        assertNull("still not allowed", HeldBackAlerts.showIfAllowed(context) { error("asked Nod") })

        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        // The app comes back to the front. Nothing else has to happen on the server.
        HeldBackAlerts.showIfAllowed(context) { NodPoller.poll(it, nod.api, 2) }!!.join(10_000)
        assertNull("only once", HeldBackAlerts.showIfAllowed(context) { error("asked Nod") })
        assertEquals("the approval and both questions, not the message from back then", 3, childNotifications().size)
        NodPoller.poll(context, nod.api, 3)
        assertEquals(3, childNotifications().size)
        assertEquals(3, AlertStore(context).load().postedItems.size)
    }
}
