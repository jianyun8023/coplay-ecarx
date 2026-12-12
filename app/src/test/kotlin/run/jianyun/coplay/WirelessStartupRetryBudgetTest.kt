package run.jianyun.coplay

import org.junit.Assert.*
import org.junit.Test

class WirelessStartupRetryBudgetTest {
    @Test fun mixedFailuresKeepSeparateBudgetsAcrossClockWrap() {
        val budget = WirelessStartupRetryBudget()
        assertEquals(60_000L, budget.stableSessionMillis)
        assertEquals(2_000L, budget.schedule(startup = true))
        assertEquals(15_000L, budget.schedule(startup = false, tunnel = true))
        assertEquals(8_000L, budget.schedule(startup = false))
        assertEquals(3, budget.attempts)
        assertEquals(1, budget.retries)
        assertEquals(4_000L, budget.schedule(startup = true))
        budget.sessionActive()
        assertEquals(0, budget.attempts)
        assertEquals(2, budget.retries)

        val session = Any()
        assertTrue(budget.firstFrame(session, Long.MAX_VALUE - 30_000))
        assertFalse(budget.resetIfStable(session, Long.MIN_VALUE + 29_998))
        assertTrue(budget.resetIfStable(session, Long.MIN_VALUE + 29_999))
        assertTrue(budget.resetIfStable(session, Long.MIN_VALUE + 30_000))
        assertEquals(0, budget.retries)
    }

    @Test fun stopsAfterFiveRetriesWithExistingBackoff() {
        val budget = WirelessStartupRetryBudget()
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L), List(5) { budget.schedule(startup = true) })
        assertNull(budget.schedule(startup = true))
        assertEquals(5, budget.retries)
        assertEquals(5, budget.attempts)
        budget.manualRetry()
        assertEquals(0, budget.retries)
        assertEquals(2_000L, budget.schedule(startup = true))
    }

    @Test fun onlyContinuousVideoSessionResetsBudget() {
        val budget = WirelessStartupRetryBudget()
        budget.schedule(startup = true)
        val one = Any()
        assertFalse(budget.resetIfStable(one, 120_000))
        assertTrue(budget.firstFrame(one, 100))
        assertFalse(budget.firstFrame(one, 200))
        assertFalse(budget.resetIfStable(one, 60_099))
        budget.disconnected()
        assertFalse(budget.resetIfStable(one, 60_100))
        val two = Any()
        assertTrue(budget.firstFrame(two, 70_000))
        assertFalse(budget.resetIfStable(one, 130_000))
        assertTrue(budget.resetIfStable(two, 130_000))
        assertEquals(0, budget.retries)
    }
}
