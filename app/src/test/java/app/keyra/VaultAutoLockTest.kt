package app.keyra

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class VaultAutoLockTest {
    private class Clock {
        var time = 0L
        var timeout = 1_000L
        var scheduled: Long? = null
        var locks = 0
        val timer = VaultAutoLock(
            timeoutMillis = { timeout }, now = { time },
            schedule = { scheduled = it }, cancel = { scheduled = null }, lock = { locks++ }
        )
    }

    @Test fun interactionRestartsDeadlineAndStaleCallbacksCannotLockActiveWork() {
        val clock = Clock()
        clock.timer.activityStarted("editor")
        clock.timer.vaultOpened()
        clock.time = 700
        clock.timer.userInteraction()
        assertEquals(1_000L, clock.scheduled)
        clock.time = 1_000
        clock.timer.onTimeout()
        assertEquals(0, clock.locks)
        assertEquals(700L, clock.scheduled)
        clock.time = 1_700
        clock.timer.onTimeout()
        assertEquals(1, clock.locks)
        assertNull(clock.scheduled)
    }

    @Test fun openForegroundWindowStillLocksWhenThereIsNoInteraction() {
        val clock = Clock()
        clock.timer.activityStarted("editor")
        clock.timer.vaultOpened()
        clock.time = 1_000
        clock.timer.vaultOpened() // Publishing an updated database must not extend the session.
        clock.timer.onTimeout()
        assertEquals(1, clock.locks)
    }

    @Test fun leavingDoesNotRestartTheInactivityDeadlineAndReturningDoes() {
        val clock = Clock()
        clock.timer.activityStarted("main")
        clock.timer.vaultOpened()
        clock.time = 700
        clock.timer.activityStopped("main", changingConfigurations = false)
        assertEquals(300L, clock.scheduled)
        clock.time = 850
        clock.timer.activityStarted("main")
        assertEquals(1_000L, clock.scheduled)
        clock.time = 1_000
        clock.timer.onTimeout()
        assertEquals(0, clock.locks)
        assertEquals(850L, clock.scheduled)
    }

    @Test fun stoppingOneActivityCannotImmediatelyLockAnotherActiveActivity() {
        val clock = Clock().apply { timeout = 0 }
        clock.timer.activityStarted("main")
        clock.timer.vaultOpened()
        clock.timer.activityStarted("passkey")
        clock.timer.activityStopped("main", changingConfigurations = false)
        assertNull(clock.scheduled)
        clock.timer.onTimeout()
        assertEquals(0, clock.locks)
        clock.timer.activityStopped("passkey", changingConfigurations = false)
        assertEquals(0L, clock.scheduled)
        clock.timer.onTimeout()
        assertEquals(1, clock.locks)
    }

    @Test fun returningAfterTheDeadlineCannotReviveAnExpiredSession() {
        val clock = Clock()
        clock.timer.activityStarted("main")
        clock.timer.vaultOpened()
        clock.timer.activityStopped("main", changingConfigurations = false)
        clock.time = 2_000 // The background callback has not run yet.
        clock.timer.activityStarted("main")
        assertEquals(1, clock.locks)
        assertNull(clock.scheduled)
    }

    @Test fun configurationChangeDoesNotTriggerImmediateExitLock() {
        val clock = Clock().apply { timeout = 0 }
        clock.timer.activityStarted("old")
        clock.timer.vaultOpened()
        clock.timer.activityStopped("old", changingConfigurations = true)
        assertNull(clock.scheduled)
        clock.timer.activityStarted("new")
        assertNull(clock.scheduled)
        assertEquals(0, clock.locks)
    }

    @Test fun manualLockCancelsTheDeadlineAndUnlockStartsAFreshSession() {
        val clock = Clock()
        clock.timer.activityStarted("main")
        clock.timer.vaultOpened()
        clock.timer.vaultLocked()
        clock.time = 2_000
        clock.timer.onTimeout()
        assertEquals(0, clock.locks)
        assertNull(clock.scheduled)
        clock.timer.vaultOpened()
        assertEquals(1_000L, clock.scheduled)
    }

    @Test fun changedTimeoutIsAppliedWithoutAnotherLifecycleTransition() {
        val clock = Clock()
        clock.timer.activityStarted("settings")
        clock.timer.vaultOpened()
        clock.time = 700
        clock.timeout = 2_000
        clock.timer.timeoutChanged()
        assertEquals(1_300L, clock.scheduled)
        clock.timeout = 0
        clock.timer.timeoutChanged()
        assertNull(clock.scheduled)
    }
}
