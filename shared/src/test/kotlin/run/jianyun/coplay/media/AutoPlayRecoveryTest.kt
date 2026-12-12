package run.jianyun.coplay.media

import org.junit.Assert.*
import org.junit.Test

class AutoPlayRecoveryTest {
    private val present = OwnershipView.capture(null, MediaPresence())
    @Test fun bluetoothDefersFiveChecksAndResetRestoresTheBudget() {
        val actual = AutoPlayRecovery()
        assertEquals(3_000L, actual.initialDelayMillis)
        assertEquals(2_000L, actual.retryDelayMillis)
        assertEquals(5, actual.maxChecks)
        assertTrue(actual.duplicate(true))
        assertFalse(actual.duplicate(false))
        for (count in 1..5) {
            assertEquals("check=$count", AutoPlayRecovery.Action.WAIT, actual.check(true, present))
        }
        assertEquals(AutoPlayRecovery.Action.SEND, actual.check(false, present))
        assertEquals(5, actual.checks)
        assertEquals(AutoPlayRecovery.Action.GIVE_UP, actual.check(true, present))
        assertEquals(6, actual.checks)
        assertEquals(AutoPlayRecovery.Action.SEND, actual.check(false, present))
        actual.reset()
        assertEquals(0, actual.checks)
        assertEquals(AutoPlayRecovery.Action.WAIT, actual.check(true, present))
    }
}
