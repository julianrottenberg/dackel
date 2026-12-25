package nod.client

import android.app.job.JobParameters
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import nod.client.notify.NotificationJobService
import nod.client.notify.NotificationService
import nod.client.notify.PollCoalescer
import nod.client.notify.ReconnectControl
import nod.client.notify.pollWhenQuiet
import nod.client.ts.NetworkWatch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowJobService
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Poll coalescing (M12), JobService retry/stop, and network-change handling (NET-2). */
@RunWith(RobolectricTestRunner::class)
class NotificationPollingTest {
    @After
    fun clean() {
        NotificationJobService.testPoll = null
    }

    private fun newJobParams(): JobParameters =
        JobParameters::class.java.getDeclaredConstructor().apply { isAccessible = true }.newInstance()

    private fun awaitTrue(timeoutMs: Long = 3_000L, what: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (what()) return true
            Thread.sleep(10)
        }
        return what()
    }

    @Test
    fun withTheScreenOffTheNextPollWaitsLonger() = runBlocking {
        val pauses = Collections.synchronizedList(mutableListOf<Long>())
        val polled = AtomicInteger()
        lateinit var coalescer: PollCoalescer
        coalescer = PollCoalescer(pauseMillis = 1_000L, pause = { pauses += it; coalescer.close() }, pauseNow = { 10_000L }) { polled.incrementAndGet() }
        coalescer.trigger(1)
        withTimeout(5_000) { coalescer.run() }
        assertEquals("the first check still comes at once", 1, polled.get())
        assertEquals(10_000L, pauses.first())
    }

    @Test
    fun refreshBurstBecomesOnePollNowAndAtMostOneAfterItWithNewestRound() = runBlocking {
        val polls = Collections.synchronizedList(mutableListOf<Int>())
        val events = Collections.synchronizedList(mutableListOf<String>())
        val twoDone = CompletableDeferred<Unit>()
        var concurrent = 0
        var maxConcurrent = 0
        lateinit var coalescer: PollCoalescer
        coalescer = PollCoalescer(
            pauseMillis = 1_000L,
            pause = { ms ->
                events += "pause:$ms"
            },
            poll = { round ->
                concurrent++
                maxConcurrent = maxOf(maxConcurrent, concurrent)
                events += "poll:$round"
                polls += round
                if (polls.size == 1) {
                    // A burst of SSE refresh frames arrives while the first poll runs.
                    repeat(30) { coalescer.trigger(100 + it) }
                }
                concurrent--
                if (polls.size == 2) twoDone.complete(Unit)
            },
        )
        coalescer.trigger(7)
        val job = launch(Dispatchers.Default) { coalescer.run() }
        withTimeout(3_000) { twoDone.await() }
        assertTrue(awaitTrue { polls.size == 2 })
        // Let a wrongly repeating loop have time to show extra polls.
        withContext(Dispatchers.IO) { Thread.sleep(150) }
        assertEquals(listOf(7, 129), polls.toList())
        assertEquals("poll now happens before the pause", "poll:7", events.first())
        assertEquals(1, maxConcurrent)
        coalescer.close()
        job.cancelAndJoin()
    }

    @Test
    fun singleRefreshTriggerPollsOnceAndNeverConcurrentlyUnderParallelTriggers() = runBlocking {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val coalescer = PollCoalescer(
            pauseMillis = 50L,
            pause = { ms -> events += "pause:$ms" },
            poll = { round -> events += "poll:$round" },
        )
        coalescer.trigger(42)
        val job = launch(Dispatchers.Default) { coalescer.run() }
        assertTrue(awaitTrue { events.contains("pause:50") })
        withContext(Dispatchers.IO) { Thread.sleep(150) }
        assertEquals(listOf("poll:42", "pause:50"), events.toList())

        // 8 threads fire 200 triggers together during the first pause: conflated into one trailing poll.
        val rounds = Collections.synchronizedList(mutableListOf<Int>())
        var concurrent = 0
        var maxConcurrent = 0
        val gateLock = Any()
        var pauseCalls = 0
        val secondDone = CompletableDeferred<Unit>()
        lateinit var parallel: PollCoalescer
        parallel = PollCoalescer(
            pauseMillis = 100L,
            pause = {
                pauseCalls++
                if (pauseCalls == 1) {
                    val workers = (1..8).map { t ->
                        Thread { repeat(25) { parallel.trigger(t * 1_000 + it) } }.apply { start() }
                    }
                    workers.forEach { it.join(2_000) }
                }
            },
            poll = { round ->
                synchronized(gateLock) {
                    concurrent++
                    maxConcurrent = maxOf(maxConcurrent, concurrent)
                }
                rounds += round
                withContext(Dispatchers.IO) { Thread.sleep(20) }
                synchronized(gateLock) { concurrent-- }
                if (rounds.size == 2) secondDone.complete(Unit)
            },
        )
        parallel.trigger(1)
        val job2 = launch(Dispatchers.Default) { parallel.run() }
        withTimeout(3_000) { secondDone.await() }
        withContext(Dispatchers.IO) { Thread.sleep(150) }
        assertEquals("one immediate and at most one trailing poll for the burst", 2, rounds.size)
        assertEquals(1, rounds.first())
        assertEquals(1, maxConcurrent)
        coalescer.close()
        job.cancelAndJoin()
        parallel.close()
        job2.cancelAndJoin()
    }

    @Test
    fun jobServiceReportsFailedPollAsRetryAndSuccessWithoutRetry() {
        NotificationJobService.testPoll = { false }
        val failing = Robolectric.buildService(NotificationJobService::class.java).create()
        try {
            assertTrue(failing.get().onStartJob(newJobParams()))
            val shadow = Shadow.extract<ShadowJobService>(failing.get())
            assertTrue(awaitTrue { shadow.isJobFinished })
            assertTrue("failed poll asks JobScheduler for retry", shadow.isRescheduleNeeded)
        } finally {
            failing.destroy()
        }

        NotificationJobService.testPoll = { true }
        val ok = Robolectric.buildService(NotificationJobService::class.java).create()
        try {
            assertTrue(ok.get().onStartJob(newJobParams()))
            val shadow = Shadow.extract<ShadowJobService>(ok.get())
            assertTrue(awaitTrue { shadow.isJobFinished })
            assertFalse("successful poll does not retry", shadow.isRescheduleNeeded)
        } finally {
            ok.destroy()
        }
    }

    @Test
    fun jobServiceOnStopJobCancelsWorkerAndNeverFinishesStaleParams() {
        val started = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        NotificationJobService.testPoll = {
            started.countDown()
            try {
                Thread.sleep(10_000L)
            } catch (_: InterruptedException) {
                interrupted.countDown()
            }
            false
        }
        val controller = Robolectric.buildService(NotificationJobService::class.java).create()
        try {
            val service = controller.get()
            val shadow = Shadow.extract<ShadowJobService>(service)
            val params = newJobParams()
            assertTrue(service.onStartJob(params))
            assertTrue(started.await(2, TimeUnit.SECONDS))
            assertTrue(service.onStopJob(params))
            assertTrue("worker was cancelled on onStopJob", interrupted.await(2, TimeUnit.SECONDS))
            Thread.sleep(150)
            assertFalse("jobFinished was not called on stopped params", shadow.isJobFinished)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun anotherNetworkRightAfterRegisteringIsNews() {
        val context = RuntimeEnvironment.getApplication()
        val shadow = shadowOf(context.getSystemService(ConnectivityManager::class.java))
        val before = shadow.networkCallbacks.toSet()
        val calls = AtomicInteger(0)
        val watch = NetworkWatch(context, onAvailable = { calls.incrementAndGet() })
        watch.start()
        val callback = (shadow.networkCallbacks.toSet() - before).single() as ConnectivityManager.NetworkCallback
        callback.onAvailable(
            Network::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType).apply { isAccessible = true }.newInstance(4242),
        )
        assertEquals(1, calls.get())
        watch.stop()
    }

    @Test
    fun aCheckComesAfterFiveQuietMinutesAndNotSooner() = runBlocking {
        var now = 0L
        var last = 0L
        val at = mutableListOf<Long>()
        val job = launch {
            pollWhenQuiet(300_000L, { now - last }, pause = { ms ->
                now += ms
                if (now in 300_000L..600_000L && last == 0L) last = 200_000L // something else asked in between
                if (now > 1_200_000L) throw kotlinx.coroutines.CancellationException("enough")
            }) {
                at += now
                last = now
            }
        }
        job.join()
        assertEquals(listOf(500_000L, 800_000L, 1_100_000L), at)
    }

    @Test
    fun networkWatchIgnoresFirstImmediateCallbackAndUnregistersOnStop() {
        val context = RuntimeEnvironment.getApplication()
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val shadow = shadowOf(cm)
        val before = shadow.networkCallbacks.toSet()
        val calls = AtomicInteger(0)
        val online = context.getSystemService(ConnectivityManager::class.java).activeNetworkInfo
        val watch = NetworkWatch(context, onAvailable = { calls.incrementAndGet() })

        watch.start()
        val added = shadow.networkCallbacks.toSet() - before
        assertEquals(1, added.size)
        val callback = added.single() as ConnectivityManager.NetworkCallback
        val net = Network::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.newInstance(42) as Network
        val current = cm.activeNetwork!!

        // Android delivers this first onAvailable right after registering.
        callback.onAvailable(current)
        assertEquals("first callback after registering is ignored", 0, calls.get())
        callback.onAvailable(net)
        assertEquals("next network appearance is delivered", 1, calls.get())

        watch.stop()
        assertEquals(before, shadow.networkCallbacks.toSet())
        callback.onAvailable(net)
        assertEquals(1, calls.get())

        // Started without a network, the first one that appears is news.
        shadow.setDefaultNetworkActive(false)
        shadow.setActiveNetworkInfo(null)
        if (context.getSystemService(ConnectivityManager::class.java).activeNetwork == null) {
            val offline = NetworkWatch(context, onAvailable = { calls.incrementAndGet() })
            offline.start()
            ((shadow.networkCallbacks.toSet() - before).single() as ConnectivityManager.NetworkCallback).onAvailable(net)
            assertEquals(2, calls.getAndSet(1))
            offline.stop()
        } else {
            org.junit.Assert.fail("the shadow still has a network")
        }
        shadow.setDefaultNetworkActive(true)
        shadow.setActiveNetworkInfo(online)

        // A second start ignores its own first callback again.
        watch.start()
        try {
            val again = (shadow.networkCallbacks.toSet() - before).single() as ConnectivityManager.NetworkCallback
            again.onAvailable(cm.activeNetwork!!)
            assertEquals(1, calls.get())
            again.onAvailable(net)
            assertEquals(2, calls.get())
        } finally {
            watch.stop()
        }
        assertEquals(before, shadow.networkCallbacks.toSet())
    }

    @Test
    fun notificationServiceRegistersNetworkCallbackAndUnregistersInOnDestroy() {
        val cm = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)
        val shadow = shadowOf(cm)
        val before = shadow.networkCallbacks.toSet()
        val controller = Robolectric.buildService(NotificationService::class.java).create()
        assertEquals(before.size + 1, shadow.networkCallbacks.size)
        controller.destroy()
        assertEquals(before, shadow.networkCallbacks.toSet())
    }

    @Test
    fun reconnectControlNetworkAppearanceEndsWaitNowResetsBackoffAndCallsTailscale() = runBlocking {
        val control = ReconnectControl()
        control.attempt.set(5)
        val tailscaleCalls = AtomicInteger(0)
        var finished = false
        val job = launch(Dispatchers.Default) {
            control.awaitBackoff(60_000L)
            finished = true
        }
        withContext(Dispatchers.IO) { Thread.sleep(120) }
        assertFalse(finished)
        control.networkAvailable(notifyTailscale = { tailscaleCalls.incrementAndGet() })
        withTimeout(2_000) { job.join() }
        assertTrue("network appearance ended the reconnect wait at once", finished)
        assertEquals(0, control.attempt.get())
        assertEquals(1, tailscaleCalls.get())
        Unit
    }
}
