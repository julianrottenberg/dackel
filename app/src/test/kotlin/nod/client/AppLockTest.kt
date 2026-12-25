package nod.client

import nod.client.data.AppSettings
import nod.client.data.LockAfter
import nod.client.logic.AppLock
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AppLockTest {
    private var now = 0L
    private val lock = AppLock { now }
    private val settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")

    private fun configured(after: LockAfter = LockAfter.FIVE_MINUTES, unlocked: Boolean = true) {
        lock.configure(settings.copy(lockAfter = after), deviceSecure = true, sampleMode = false)
        lock.activityStarted()
        if (unlocked) lock.unlock()
    }

    @Test
    fun aSetUpProcessStartsLocked() {
        configured(unlocked = false)
        assertTrue(lock.locked)
    }

    @Test
    fun theScreenGoingOffLocksAtOnce() {
        for (after in LockAfter.entries.filterNot { it == LockAfter.NEVER }) {
            now = 0L
            lock.reset()
            configured(after)
            lock.screenOff()
            assertTrue(after.name, lock.locked)
        }
    }

    @Test
    fun immediatelyLocksWhenTheLastActivityStops() {
        configured(LockAfter.AT_ONCE)
        lock.activityStopped(changingConfigurations = false)
        assertTrue(lock.locked)
    }

    @Test
    fun turningThePhoneIsNotLeaving() {
        configured(LockAfter.AT_ONCE)
        lock.activityStopped(changingConfigurations = true)
        now += 10_000L
        lock.check()
        lock.activityStarted()
        assertFalse(lock.locked)
    }

    @Test
    fun backgroundChoicesLockAtTheirOwnTime() {
        for (after in listOf(LockAfter.ONE_MINUTE, LockAfter.FIVE_MINUTES, LockAfter.FIFTEEN_MINUTES)) {
            now = 0L
            lock.reset()
            configured(after)
            lock.activityStopped(changingConfigurations = false)
            now = after.millis - 1L
            lock.check()
            assertFalse(after.name, lock.locked)
            now = after.millis
            lock.check()
            assertTrue(after.name, lock.locked)
        }
    }

    @Test
    fun comingBackChecksTheBackgroundClockAgain() {
        configured(LockAfter.FIVE_MINUTES)
        lock.activityStopped(changingConfigurations = false)
        now = LockAfter.FIVE_MINUTES.millis
        lock.activityStarted()
        assertTrue(lock.locked)
    }

    @Test
    fun comingBackInTimeCountsAsUse() {
        configured(LockAfter.ONE_MINUTE)
        now = 50_000L
        lock.activityStopped(changingConfigurations = false)
        now = 70_000L
        lock.activityStarted()
        assertFalse(lock.locked)
        now = 129_999L
        lock.check()
        assertFalse(lock.locked)
        now = 130_000L
        lock.check()
        assertTrue(lock.locked)
    }

    @Test
    fun foregroundChoicesLockWithoutATouchOrAKey() {
        for (after in listOf(LockAfter.AT_ONCE, LockAfter.ONE_MINUTE, LockAfter.FIVE_MINUTES, LockAfter.FIFTEEN_MINUTES)) {
            now = 0L
            lock.reset()
            configured(after)
            val idle = if (after == LockAfter.AT_ONCE) 60_000L else after.millis
            now = idle - 1L
            lock.check()
            assertFalse(after.name, lock.locked)
            now = idle
            lock.check()
            assertTrue(after.name, lock.locked)
        }
    }

    @Test
    fun useMovesTheForegroundDeadline() {
        configured(LockAfter.ONE_MINUTE)
        now = 50_000L
        lock.touch()
        now = 109_999L
        lock.check()
        assertFalse(lock.locked)
        now = 110_000L
        lock.check()
        assertTrue(lock.locked)
    }

    @Test
    fun aNewChoiceAppliesAtOnce() {
        configured(LockAfter.FIFTEEN_MINUTES)
        now = 61_000L
        lock.configure(settings.copy(lockAfter = LockAfter.ONE_MINUTE), deviceSecure = true, sampleMode = false)
        assertTrue(lock.locked)

        now = 0L
        lock.reset()
        configured(LockAfter.ONE_MINUTE)
        now = 61_000L
        lock.configure(settings.copy(lockAfter = LockAfter.FIFTEEN_MINUTES), deviceSecure = true, sampleMode = false)
        assertFalse(lock.locked)
    }

    @Test
    fun neverAndSampleModeDoNotLock() {
        configured(LockAfter.NEVER, unlocked = false)
        assertFalse(lock.locked)
        lock.screenOff()
        assertFalse(lock.locked)

        lock.reset()
        lock.configure(settings, deviceSecure = true, sampleMode = true)
        assertFalse(lock.locked)
        lock.screenOff()
        assertFalse(lock.locked)
    }

    @Test
    fun aPhoneWithoutAScreenLockDoesNotLock() {
        lock.configure(settings, deviceSecure = false, sampleMode = false)
        assertFalse(lock.locked)
        lock.activityStarted()
        lock.activityStopped(changingConfigurations = false)
        lock.screenOff()
        assertFalse(lock.locked)
    }

    @Test
    fun anUnsetUpAppAndItsFirstSetupDoNotLock() {
        lock.configure(AppSettings(), deviceSecure = true, sampleMode = false)
        assertFalse(lock.locked)
        lock.activityStarted()
        lock.configure(settings, deviceSecure = true, sampleMode = false)
        assertFalse(lock.locked)
        lock.activityStopped(changingConfigurations = false)
        assertFalse(lock.locked)
    }

    @Test
    fun theWayBackFromThePhonesOwnPageDoesNotLockAgain() {
        configured(LockAfter.AT_ONCE, unlocked = false)
        lock.activityStopped(changingConfigurations = false)
        now = 20_000L
        lock.unlock()
        lock.check()
        assertFalse(lock.locked)
        now = 21_000L
        lock.activityStarted()
        assertFalse(lock.locked)
        lock.activityStopped(changingConfigurations = false)
        assertTrue(lock.locked)
    }

    @Test
    fun anUnlockedAppThatNeverComesBackLocks() {
        configured(LockAfter.AT_ONCE, unlocked = false)
        lock.activityStopped(changingConfigurations = false)
        lock.unlock()
        now = 9_999L
        lock.check()
        assertFalse(lock.locked)
        now = 10_000L
        lock.check()
        assertTrue(lock.locked)
    }

    @Test
    fun everyReturnToTheLockedAppMayAskOnce() {
        configured(unlocked = false)
        lock.markUnlockAsked()
        now = 5_000L
        lock.activityStopped(changingConfigurations = true)
        lock.activityStarted()
        assertTrue("turning the phone", lock.unlockAsked)
        lock.activityStopped(changingConfigurations = false)
        now = 6_000L
        lock.activityStarted()
        assertFalse("coming back", lock.unlockAsked)
    }

    @Test
    fun closingThePhonesOwnPageDoesNotAskAgain() {
        configured(unlocked = false)
        lock.markUnlockAsked()
        assertTrue(lock.promptStarted())
        lock.activityStopped(changingConfigurations = false)
        now = 30_000L
        lock.promptFinished()
        now = 30_100L
        lock.activityStarted()
        assertTrue("answer first", lock.unlockAsked)

        assertTrue(lock.promptStarted())
        lock.activityStopped(changingConfigurations = false)
        now = 60_000L
        lock.activityStarted()
        assertTrue("app first", lock.unlockAsked)
    }
}
