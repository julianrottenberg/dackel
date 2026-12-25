package nod.client

import nod.client.notify.BootReceiver
import android.content.pm.PackageManager
import android.content.Intent
import android.content.ContextWrapper
import android.content.ComponentName
import nod.client.data.AppSettings
import nod.client.data.NotificationContent
import nod.client.data.NotificationMode
import nod.client.logic.NotificationDecision
import nod.client.logic.NotificationKind
import nod.client.logic.NotificationLogic
import nod.client.logic.NotificationPolicy
import nod.client.logic.NotificationRouting
import nod.client.logic.NotificationStatus
import nod.client.logic.PendingNotification
import nod.client.logic.SeenCodec
import nod.client.logic.SeenState
import nod.client.logic.VisibleChat
import nod.client.model.Approval
import nod.client.model.AppState
import nod.client.model.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.pm.ServiceInfo
import android.app.job.JobScheduler
import nod.client.notify.NotificationChannels
import nod.client.notify.NotificationJobService
import nod.client.notify.NotificationPoster
import nod.client.notify.NotificationRouterActivity
import nod.client.notify.NotificationScheduler
import nod.client.notify.NotificationService
import nod.client.notify.NotificationState
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class NotificationLogicTest {
    private fun message(
        id: String,
        role: String,
        text: String = "",
        approval: Approval? = null,
        botId: String? = null,
        question: Boolean = false,
    ) = ChatMessage(
        id, role, text, "2026-01-02T03:04:05Z", "turn", botId, approval,
        answerChoicesPending = question, interactionOpen = false,
    )

    private fun state(vararg messages: ChatMessage) = AppState("thread", messages.toList(), emptyList(), true)

    private val approval = Approval("approval-1", "pending", "Send email to Ben", null, "Mail", "mail", emptyList(), "", false)

    @Test
    fun firstPollOnlySetsTheBaseline() {
        val decision = NotificationLogic.decide(
            SeenState(),
            state(message("m1", "assistant", "Hello Ben"), message("m2", "user", "Hi")),
        )
        assertTrue(decision.items.isEmpty())
        assertTrue(decision.next.initialized)
        assertEquals(listOf("m1"), decision.next.messageIds)
    }

    @Test
    fun newAssistantMessagesAndApprovalsNotifyOnce() {
        val baseline = NotificationLogic.decide(SeenState(), state(message("m1", "assistant", "Hello Ben"))).next
        val next = NotificationLogic.decide(
            baseline,
            state(
                message("m1", "assistant", "Hello Ben"),
                message("m2", "assistant", "Sent it"),
                message("m3", "assistant", "Approve?", approval = approval),
                message("m4", "user", "Owner text does not notify"),
            ),
        )
        assertEquals(listOf(NotificationKind.MESSAGE, NotificationKind.APPROVAL), next.items.map { it.kind })
        assertEquals("m2", next.items[0].id)
        assertEquals("approval-1", next.items[1].id)
        assertEquals("main", next.items[0].chatKey)
        // Second poll with the same state yields nothing.
        val again = NotificationLogic.decide(next.next, state(
            message("m1", "assistant", "Hello Ben"),
            message("m2", "assistant", "Sent it"),
            message("m3", "assistant", "Approve?", approval = approval),
        ))
        assertTrue(again.items.isEmpty())
    }

    @Test
    fun helperChatMessagesAreNotified() {
        // /api/state's messages holds only the main chat; a helper's reply arrives in bots.
        val helper = nodBot(id = "bot-ada", name = "Ada", status = "idle", latestReplyAt = "2026-01-02T03:04:05Z", lastText = "First answer")
        val baseline = NotificationLogic.decide(SeenState(), AppState("thread", emptyList(), listOf(helper), true)).next
        val replied = helper.copy(
            latestReplyAt = "2026-01-02T04:05:06Z",
            lastMessageAt = "2026-01-02T04:05:06Z",
            lastMessageText = "Done, Ben",
        )
        val decision = NotificationLogic.decide(baseline, AppState("thread", emptyList(), listOf(replied), true))
        assertEquals(1, decision.items.size)
        assertEquals("bot-ada", decision.items.single().chatKey)
        assertEquals(NotificationKind.MESSAGE, decision.items.single().kind)
        assertEquals("Done, Ben", decision.items.single().previewText)
    }

    @Test
    fun answeredApprovalDoesNotNotifyAgain() {
        val baseline = NotificationLogic.decide(SeenState(), state()).next
        val pending = NotificationLogic.decide(baseline, state(message("m3", "assistant", "?", approval = approval)))
        assertEquals(NotificationKind.APPROVAL, pending.items.single().kind)
        val answered = NotificationLogic.decide(
            pending.next,
            state(message("m3", "assistant", "?", approval = approval.copy(state = "done"))),
        )
        assertTrue(answered.items.isEmpty())
    }

    @Test
    fun seenStateRoundTripsWithoutContent() {
        val seen = SeenState(true, listOf("a", "b"), listOf("c"))
        val encoded = SeenCodec.encode(seen)
        assertFalse(encoded.contains("Hello"))
        assertEquals(seen, SeenCodec.decode(encoded))
    }

    @Test
    fun notificationSchedulingChoosesInstantServiceOrFifteenMinuteJob() {
        assertEquals(15, NotificationPolicy.POLL_INTERVAL_MINUTES)
        assertEquals(15L * 60L * 1000L, NotificationPolicy.POLL_INTERVAL_MILLIS)
        assertTrue(NotificationPolicy.usesPersistentService(NotificationMode.INSTANT))
        assertFalse(NotificationPolicy.usesPersistentService(NotificationMode.EVERY_15_MINUTES))
        assertNull(NotificationPolicy.periodicIntervalMillis(NotificationMode.INSTANT))
        assertEquals(15L * 60L * 1000L, NotificationPolicy.periodicIntervalMillis(NotificationMode.EVERY_15_MINUTES))
        assertEquals(NotificationMode.EVERY_15_MINUTES, NotificationMode.fromWire("every15"))
        assertEquals(NotificationMode.INSTANT, NotificationMode.fromWire("bogus"))
    }

    @Test
    fun schedulerRegistersTheFifteenMinutePeriodicJob() {
        val context = RuntimeEnvironment.getApplication()
        val jobs = context.getSystemService(JobScheduler::class.java)
        jobs.cancel(NotificationScheduler.JOB_ID)
        NotificationScheduler(context).apply(NotificationMode.EVERY_15_MINUTES)
        val job = jobs.getPendingJob(NotificationScheduler.JOB_ID)
        assertTrue(job != null)
        assertTrue(job!!.isPeriodic)
        assertTrue(job.intervalMillis in (15L * 60L * 1000L * 9 / 10)..(15L * 60L * 1000L))
        assertEquals(NotificationJobService::class.java.name, job.service.className)
        jobs.cancel(NotificationScheduler.JOB_ID)
    }
    @Test
    fun modeToIntervalMappingCoversAllThreeModes() {
        assertEquals(null, NotificationPolicy.periodicIntervalMillis(NotificationMode.OFF))
        assertNull(NotificationPolicy.periodicIntervalMillis(NotificationMode.INSTANT))
        assertEquals(15L * 60L * 1000L, NotificationPolicy.periodicIntervalMillis(NotificationMode.EVERY_15_MINUTES))
        assertFalse(NotificationPolicy.usesPersistentService(NotificationMode.OFF))
        assertTrue(NotificationPolicy.usesPersistentService(NotificationMode.INSTANT))
        assertFalse(NotificationPolicy.usesPersistentService(NotificationMode.EVERY_15_MINUTES))
        assertEquals(NotificationMode.OFF, NotificationMode.fromWire("off"))
        assertEquals(NotificationMode.INSTANT, NotificationMode.fromWire("anything-else"))
    }

    @Test
    fun reconnectBackoffStartsAtOneSecondDoublesAndCapsAtSixtySeconds() {
        val waits = (0..8).map { NotificationPolicy.reconnectDelayMillis(it) }
        assertEquals(
            listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L, 60_000L),
            waits,
        )
        assertEquals(1_000L, NotificationPolicy.reconnectDelayMillis(-3))
    }

    @Test
    fun assistantQuestionsNotifyWithoutMessageText() {
        val baseline = NotificationLogic.decide(SeenState(), state()).next
        val decision = NotificationLogic.decide(
            baseline,
            state(message("q1", "assistant", "", question = true)),
        )
        assertEquals(NotificationKind.QUESTION, decision.items.single().kind)
        assertEquals("q1", decision.items.single().id)
        val again = NotificationLogic.decide(decision.next, state(message("q1", "assistant", "", question = true)))
        assertTrue(again.items.isEmpty())
    }

    private fun nodBot(
        id: String,
        name: String,
        status: String = "idle",
        question: String = "",
        latestReplyAt: String,
        lastText: String = "",
        lastAt: String = latestReplyAt,
        lastMine: Boolean = false,
    ) = nod.client.model.Bot(
        id = id,
        name = name,
        job = "Plans",
        status = status,
        question = question,
        lastMessageText = lastText,
        lastMessageAt = lastAt,
        lastMessageMine = lastMine,
        latestReplyAt = latestReplyAt,
    )

    @Test
    fun seenMessageIdsAreTrackedPerChat() {
        val ada = nodBot("bot-ada", "Ada", latestReplyAt = "2026-01-02T03:04:05Z", lastText = "Ada hello")
        val ben = nodBot("bot-ben", "Ben", latestReplyAt = "2026-01-02T03:05:00Z", lastText = "Ben hello")
        val baseline = NotificationLogic.decide(
            SeenState(),
            AppState("thread", listOf(message("m1", "assistant", "Main hello")), listOf(ada, ben), true),
        ).next
        val decision = NotificationLogic.decide(
            baseline,
            AppState(
                "thread",
                listOf(message("m1", "assistant", "Main hello"), message("u1", "user", "Owner words")),
                listOf(
                    ada,
                    ben.copy(
                        latestReplyAt = "2026-01-02T04:00:00Z",
                        lastMessageAt = "2026-01-02T04:00:00Z",
                        lastMessageText = "Ben again",
                    ),
                ),
                true,
            ),
        )
        assertEquals(1, decision.items.size)
        assertEquals("bot-ben", decision.items.single().chatKey)
        assertTrue(decision.items.single().id.isNotBlank())
        assertTrue(decision.next.chatMessageIds["bot-ada"].orEmpty().containsAll(baseline.chatMessageIds["bot-ada"].orEmpty()))
        assertTrue(SeenCodec.decode(SeenCodec.encode(decision.next)) == decision.next)
    }

    @Test
    fun messagesFromBeforeFirstConnectNeverNotify() {
        val decision = NotificationLogic.decide(
            SeenState(),
            state(
                message("old1", "assistant", "Old reply"),
                message("old2", "assistant", "Old approval", approval = approval),
            ),
        )
        assertTrue(decision.items.isEmpty())
        assertEquals(listOf("old1", "old2"), decision.next.messageIds)
    }

    @Test
    fun lockScreenTextIsGenericPrivateAndHasNoMessageBody() {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
        val baseline = NotificationLogic.decide(SeenState(), state()).next
        val body = "Secret body for Ben at ben@example.org"
        val decision = NotificationLogic.decide(
            baseline,
            state(
                message("m1", "assistant", body),
                message("m2", "assistant", "Approve mail to Ben", approval = approval),
                message("m3", "assistant", body, question = true),
            ),
        )
        val result = NotificationPoster.post(context, decision)
        assertEquals(3, result.posted)
        assertFalse(result.permissionMissing)
        val all = shadowOf(manager).allNotifications
        val notifications = all.filter { it.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
        assertEquals(3, notifications.size)
        val summaries = all.filter { it.flags and Notification.FLAG_GROUP_SUMMARY != 0 }
        assertEquals(1, summaries.size)
        assertFalse(summaries.single().extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("Secret body"))
        val titles = notifications.map { it.extras.getCharSequence(Notification.EXTRA_TITLE).toString() }.toSet()
        assertTrue(titles.contains("New message from Nod"))
        assertTrue(titles.contains("Nod needs your approval"))
        for (notification in notifications) {
            val title = notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
            val text = notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
            assertFalse(title.contains("Secret body"))
            assertFalse(text.contains("Secret body"))
            assertFalse(title.contains("Approve mail"))
            assertFalse(text.contains("ben@example.org"))
            assertEquals(Notification.VISIBILITY_SECRET, notification.visibility)
            val routed = shadowOf(notification.contentIntent).savedIntent
            assertEquals(NotificationRouterActivity::class.java.name, routed.component?.className)
            assertEquals("main", routed.getStringExtra(NotificationRouting.EXTRA_CHAT_ID))
        }
        assertEquals(
            Notification.VISIBILITY_SECRET,
            manager.getNotificationChannel("nod_messages").lockscreenVisibility,
        )
        assertEquals(
            Notification.VISIBILITY_SECRET,
            manager.getNotificationChannel("nod_approvals").lockscreenVisibility,
        )
        assertEquals(
            Notification.VISIBILITY_SECRET,
            manager.getNotificationChannel("nod_service").lockscreenVisibility,
        )
        assertEquals(Notification.VISIBILITY_SECRET, NotificationPoster.serviceNotification(context).visibility)
    }

    @Test
    fun anOpenChatTakesItsNotificationsAwayAndGetsNoNewOnes() {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
        val ada0 = nodBot("bot-ada", "Ada", latestReplyAt = "2026-01-02T03:04:05Z", lastText = "Earlier")
        val baseline = NotificationLogic.decide(
            SeenState(),
            AppState("thread", emptyList(), listOf(ada0), true),
        ).next
        val ada1 = ada0.copy(
            status = "needs_you",
            question = "Approve Ada's plan?",
            latestReplyAt = "2026-01-02T04:00:00Z",
            lastMessageAt = "2026-01-02T04:00:00Z",
            lastMessageText = "Approve Ada's plan?",
        )
        val first = NotificationLogic.decide(
            baseline,
            AppState("thread", listOf(message("m1", "assistant", "Hello")), listOf(ada1), true),
        )
        assertEquals(2, NotificationPoster.post(context, first).posted)
        for (each in manager.activeNotifications) {
            assertFalse("the tag does not name the chat", each.tag.contains("bot-ada") || each.tag.contains("main"))
        }
        NotificationPoster.clearChat(context, "bot-ada")
        val left = manager.activeNotifications.toList()
        assertEquals("Ada's ask is gone", 1, left.size)
        assertEquals(NotificationPoster.tagFor(context, "main"), left.single().tag)
        assertEquals("the tag stays the same for a chat", NotificationPoster.tagFor(context, "main"), NotificationPoster.tagFor(context, "main"))

        VisibleChat.show("main")
        try {
            val ada2 = ada1.copy(latestReplyAt = "2026-01-02T05:00:00Z", question = "Another ask")
            val next = NotificationLogic.decide(
                first.next,
                AppState("thread", listOf(message("m2", "assistant", "Again")), listOf(ada2), true),
            )
            assertEquals("Nod's chat is on the screen, only Ada's message goes out", 1, NotificationPoster.post(context, next).posted)
        } finally {
            VisibleChat.hide("main")
        }
        assertNull(VisibleChat.current())
        VisibleChat.show("bot-ada")
        VisibleChat.hide("main")
        assertEquals("hiding another chat leaves this one", "bot-ada", VisibleChat.current())
        VisibleChat.hide("bot-ada")
    }

    @Test
    fun aDamagedTagKeyIsMadeAgainWithoutACrash() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("nod_notifications", android.content.Context.MODE_PRIVATE)
        prefs.edit().putInt("tag_salt", 7).commit()
        val tag = NotificationPoster.tagFor(context, "main")
        assertTrue(tag.startsWith("chat-"))
        assertEquals("the new key is kept", tag, NotificationPoster.tagFor(context, "main"))
        prefs.edit().putString("tag_salt", "not base64 !").commit()
        assertTrue(NotificationPoster.tagFor(context, "main").startsWith("chat-"))
    }

    @Test
    fun typeOnlyContentShowsTitleWithoutRepeatingItAsText() {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
        val baseline = NotificationLogic.decide(SeenState(), state()).next
        val decision = NotificationLogic.decide(
            baseline,
            state(message("m1", "assistant", "Secret body for Ben")),
        )
        val result = NotificationPoster.post(context, decision, NotificationContent.TYPE_ONLY)
        assertEquals(1, result.posted)
        val notification = shadowOf(manager).allNotifications.single()
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        val title = notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
        val text = notification.extras.getCharSequence(Notification.EXTRA_TEXT)
        assertEquals("New message from Nod", title)
        assertTrue("kind only does not repeat the title", text.isNullOrBlank())
        assertFalse(text.toString().contains("Secret body"))
        // Public version (lock screen) always shows generic text.
        val publicVersion = notification.publicVersion
        assertNotNull(publicVersion)
        val publicText = publicVersion!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertEquals(context.getString(R.string.notif_generic_text), publicText)
        assertEquals(Notification.VISIBILITY_SECRET, publicVersion.visibility)
    }

    @Test
    fun fullTextContentShowsPreviewTextWithPrivateVisibilityAndGenericPublicVersion() {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
        val baseline = NotificationLogic.decide(SeenState(), state()).next
        val decision = NotificationLogic.decide(
            baseline,
            state(message("m1", "assistant", "Hello Ben, this is a secret message")),
        )
        val result = NotificationPoster.post(context, decision, NotificationContent.FULL_TEXT)
        assertEquals(1, result.posted)
        val notification = shadowOf(manager).allNotifications.single()
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        val text = notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertEquals("Hello Ben, this is a secret message", text)
        // Public version (lock screen) always shows generic text, never the body.
        val publicVersion = notification.publicVersion
        assertNotNull(publicVersion)
        val publicText = publicVersion!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertEquals(context.getString(R.string.notif_generic_text), publicText)
        assertFalse(publicText.contains("secret message"))
    }

    @Test
    fun fullTextContentTruncatesLongPreviewTo100Chars() {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
        val baseline = NotificationLogic.decide(SeenState(), state()).next
        val longText = "A".repeat(200)
        val decision = NotificationLogic.decide(
            baseline,
            state(message("m1", "assistant", longText)),
        )
        val result = NotificationPoster.post(context, decision, NotificationContent.FULL_TEXT)
        assertEquals(1, result.posted)
        val notification = shadowOf(manager).allNotifications.single()
        val text = notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertEquals(100, text.length)
        assertEquals("A".repeat(100), text)
    }

    @Test
    fun hiddenContentKeepsSecretVisibilityAndGenericText() {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
        val baseline = NotificationLogic.decide(SeenState(), state()).next
        val decision = NotificationLogic.decide(
            baseline,
            state(message("m1", "assistant", "Secret body")),
        )
        val result = NotificationPoster.post(context, decision, NotificationContent.HIDDEN)
        assertEquals(1, result.posted)
        val notification = shadowOf(manager).allNotifications.single()
        assertEquals(Notification.VISIBILITY_SECRET, notification.visibility)
        val text = notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertEquals(context.getString(R.string.notif_generic_text), text)
        assertNull(notification.publicVersion)
    }

    @Test
    fun decidePopulatesPreviewTextForAllKinds() {
        val baseline = NotificationLogic.decide(SeenState(), state()).next
        val decision = NotificationLogic.decide(
            baseline,
            state(
                message("m1", "assistant", "Hello there"),
                message("m2", "assistant", "Approve?", approval = approval),
                message("m3", "assistant", "Question text", question = true),
            ),
        )
        assertEquals(3, decision.items.size)
        val byKind = decision.items.associateBy { it.kind }
        assertEquals("Hello there", byKind[NotificationKind.MESSAGE]?.previewText)
        assertEquals("Send email to Ben", byKind[NotificationKind.APPROVAL]?.previewText)
        assertEquals("Question text", byKind[NotificationKind.QUESTION]?.previewText)
    }

    @Test
    fun appOpenReappliesSavedNotificationMode() {
        val context = RuntimeEnvironment.getApplication()
        val jobs = context.getSystemService(JobScheduler::class.java)
        val valid = AppSettings(
            serverUrl = "https://nod.example.ts.net",
            token = "synthetic-token-value",
            notificationMode = NotificationMode.INSTANT,
        )

        jobs.cancel(NotificationScheduler.JOB_ID)
        shadowOf(context).clearStartedServices()
        NotificationState.setInstantPaused(context, true)
        assertTrue(NotificationScheduler(context) { valid }.applySaved())
        assertEquals(
            NotificationService::class.java.name,
            shadowOf(context).nextStartedService?.component?.className,
        )
        assertFalse(NotificationState.isInstantPaused(context))

        jobs.cancel(NotificationScheduler.JOB_ID)
        val every15 = valid.copy(notificationMode = NotificationMode.EVERY_15_MINUTES)
        assertTrue(NotificationScheduler(context) { every15 }.applySaved())
        assertTrue(jobs.getPendingJob(NotificationScheduler.JOB_ID) != null)

        val off = valid.copy(notificationMode = NotificationMode.OFF)
        assertTrue(NotificationScheduler(context) { off }.applySaved())
        assertNull(jobs.getPendingJob(NotificationScheduler.JOB_ID))

        shadowOf(context).clearStartedServices()
        assertFalse(NotificationScheduler(context) { null }.applySaved())
        assertNull(shadowOf(context).nextStartedService)
        assertFalse(NotificationScheduler(context) { AppSettings() }.applySaved())
    }

    /** Android 15 ends a dataSync service after six hours a day and never starts one at boot. */
    @Test
    fun theServiceIsOfTheKindWithoutATimeLimit() {
        val context = RuntimeEnvironment.getApplication()
        val service = context.packageManager.getServiceInfo(
            ComponentName(context, NotificationService::class.java),
            PackageManager.ComponentInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
        )
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE, service.foregroundServiceType)
    }

    @Test
    fun aRefusedServiceFallsBackToTheFifteenMinuteChecks() {
        val context = RuntimeEnvironment.getApplication()
        val jobs = context.getSystemService(JobScheduler::class.java)
        jobs.cancel(NotificationScheduler.JOB_ID)
        NotificationState.setInstantPaused(context, false)

        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val refusing = object : ContextWrapper(context) {
            override fun startForegroundService(service: Intent?): ComponentName = throw IllegalStateException("not now")
        }
        NotificationScheduler(refusing).apply(NotificationMode.INSTANT)

        assertTrue(jobs.getPendingJob(NotificationScheduler.JOB_ID)!!.isPeriodic)
        assertTrue(NotificationState.isInstantPaused(context))
        val note = context.getSystemService(NotificationManager::class.java).activeNotifications.single { it.id == NotificationPoster.PAUSED_ID }
        assertEquals(context.getString(R.string.notif_paused_text), note.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        // What is scheduled must also look for news. For instant alerts it once did nothing.
        for (mode in NotificationMode.entries) assertEquals(mode.name, mode != NotificationMode.OFF, NotificationPolicy.checksInJob(mode))
    }

    @Test
    fun aRestartAndAnUpdateBringTheInstantServiceBack() {
        val context = RuntimeEnvironment.getApplication()
        val receivers = context.packageManager.queryBroadcastReceivers(
            Intent(Intent.ACTION_MY_PACKAGE_REPLACED).setPackage(context.packageName),
            PackageManager.ResolveInfoFlags.of(0),
        )
        assertEquals(listOf(BootReceiver::class.java.name), receivers.map { it.activityInfo.name })

        val jobs = context.getSystemService(JobScheduler::class.java)
        val receiver = BootReceiver { AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token-not-a-real-secret") }
        for (action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) {
            shadowOf(context).clearStartedServices()
            NotificationState.setInstantPaused(context, true)
            receiver.onReceive(context, Intent(action))
            assertEquals(action, NotificationService::class.java.name, shadowOf(context).nextStartedService?.component?.className)
            assertTrue("the watchdog", jobs.getPendingJob(NotificationScheduler.JOB_ID)!!.isPeriodic)
            assertFalse(NotificationState.isInstantPaused(context))
        }
        shadowOf(context).clearStartedServices()
        receiver.onReceive(context, Intent(Intent.ACTION_TIME_CHANGED))
        assertNull(shadowOf(context).nextStartedService)
    }

    @Test
    fun settingsStateMapsModePermissionAndPause() {
        assertEquals(
            NotificationStatus.PERMISSION_MISSING,
            NotificationPolicy.notificationStatus(NotificationMode.INSTANT, permissionGranted = false, instantPaused = false),
        )
        assertEquals(
            NotificationStatus.PERMISSION_MISSING,
            NotificationPolicy.notificationStatus(NotificationMode.OFF, permissionGranted = false, instantPaused = false),
        )
        assertEquals(
            NotificationStatus.OFF,
            NotificationPolicy.notificationStatus(NotificationMode.OFF, permissionGranted = true, instantPaused = false),
        )
        assertEquals(
            NotificationStatus.RUNNING,
            NotificationPolicy.notificationStatus(NotificationMode.INSTANT, permissionGranted = true, instantPaused = false),
        )
        assertEquals(
            NotificationStatus.PAUSED,
            NotificationPolicy.notificationStatus(NotificationMode.INSTANT, permissionGranted = true, instantPaused = true),
        )
        assertEquals(
            NotificationStatus.RUNNING,
            NotificationPolicy.notificationStatus(NotificationMode.EVERY_15_MINUTES, permissionGranted = true, instantPaused = false),
        )
        assertEquals(
            NotificationStatus.RUNNING,
            NotificationPolicy.notificationStatus(NotificationMode.EVERY_15_MINUTES, permissionGranted = true, instantPaused = true),
        )
    }

    @Test
    fun postReportsMissingPermissionInsteadOfSilentlyReturningZero() {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val decision = NotificationDecision(
            listOf(PendingNotification(NotificationKind.MESSAGE, "m1", "main")),
            SeenState(initialized = true),
        )
        val result = NotificationPoster.post(context, decision)
        assertTrue(result.permissionMissing)
        assertEquals(0, result.posted)
    }

    @Test
    fun offModeCancelsPeriodicChecks() {
        val context = RuntimeEnvironment.getApplication()
        val jobs = context.getSystemService(JobScheduler::class.java)
        NotificationScheduler(context).apply(NotificationMode.EVERY_15_MINUTES)
        assertTrue(jobs.getPendingJob(NotificationScheduler.JOB_ID) != null)
        NotificationScheduler(context).apply(NotificationMode.OFF)
        assertNull(jobs.getPendingJob(NotificationScheduler.JOB_ID))
    }

}
