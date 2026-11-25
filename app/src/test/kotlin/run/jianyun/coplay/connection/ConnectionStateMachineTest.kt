// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionStateMachineTest {
    private class FakeScheduler : ConnectionStateMachine.Scheduler {
        var action: (() -> Unit)? = null
        private var token: Any? = null
        var scheduledDelay: Long = -1
        override fun postDelayed(delayMillis: Long, action: () -> Unit): Any {
            scheduledDelay = delayMillis
            this.action = action
            return Any().also { token = it }
        }
        override fun cancel(token: Any?) {
            if (token != null && token === this.token) action = null
        }
        fun fireTimeout() {
            val a = action
            action = null
            a?.invoke()
        }
    }

    private fun machine(s: FakeScheduler, log: MutableList<ConnectionPhase> = mutableListOf()) =
        ConnectionStateMachine(timeoutMillis = 1000, scheduler = s) { log += it }

    @Test fun beginEntersPreparingAndArmsSingleTimeout() {
        val s = FakeScheduler(); val m = machine(s)
        m.begin()
        assertEquals(ConnectionPhase.Preparing, m.phase)
        assertTrue(m.isBusy)
        assertEquals(1000L, s.scheduledDelay)
    }

    @Test fun timeoutWhileWaitingFailsAndCleansUp() {
        val s = FakeScheduler(); val m = machine(s)
        m.begin(); m.waiting()
        assertEquals(ConnectionPhase.Waiting, m.phase)
        s.fireTimeout()
        assertEquals(ConnectionPhase.Failed(FailureReason.TIMEOUT), m.phase)
        assertFalse(m.isBusy)
        assertEquals(null, s.action)
    }

    @Test fun connectedIsTerminalCancelsTimerAndIgnoresLateTimeout() {
        val s = FakeScheduler(); val m = machine(s)
        m.begin(); m.waiting()
        m.connected()
        assertEquals(ConnectionPhase.Connected, m.phase)
        assertEquals(null, s.action) // cleaned up
        s.fireTimeout()             // late: no-op
        assertEquals(ConnectionPhase.Connected, m.phase)
    }

    @Test fun cancelIsTerminalAndCleansUp() {
        val s = FakeScheduler(); val m = machine(s)
        m.begin()
        m.cancel()
        assertEquals(ConnectionPhase.Cancelled, m.phase)
        assertEquals(null, s.action)
    }

    @Test fun observeReflectsAuthoritativeFlags() {
        val m = machine(FakeScheduler())
        m.begin()
        m.observe(active = false, session = false, projectionRequested = true, setupError = false)
        assertEquals(ConnectionPhase.Waiting, m.phase)
        m.observe(active = true, session = true, projectionRequested = true, setupError = false)
        assertEquals(ConnectionPhase.Connected, m.phase)
    }

    @Test fun observeSetupErrorFailsUnlessTerminal() {
        val idle = machine(FakeScheduler())
        idle.observe(active = false, session = false, projectionRequested = false, setupError = true)
        assertEquals(ConnectionPhase.Failed(FailureReason.SETUP_ERROR), idle.phase)

        val live = machine(FakeScheduler())
        live.begin(); live.connected()
        live.observe(active = true, session = true, projectionRequested = true, setupError = true)
        assertEquals(ConnectionPhase.Connected, live.phase)
    }

    @Test fun phasesAreReportedInOrderWithoutDuplicates() {
        val log = mutableListOf<ConnectionPhase>()
        val m = machine(FakeScheduler(), log)
        m.begin(); m.begin(); m.waiting(); m.waiting(); m.connected(); m.connected()
        assertEquals(
            listOf(ConnectionPhase.Preparing, ConnectionPhase.Waiting, ConnectionPhase.Connected),
            log,
        )
    }

    @Test fun resetReturnsToIdle() {
        val s = FakeScheduler(); val m = machine(s)
        m.begin(); m.waiting()
        m.reset()
        assertEquals(ConnectionPhase.Idle, m.phase)
        assertEquals(null, s.action)
    }

    @Test fun reportLabelsAreStable() {
        assertEquals("idle", ConnectionPhase.Idle.reportLabel())
        assertEquals("preparing", ConnectionPhase.Preparing.reportLabel())
        assertEquals("waiting", ConnectionPhase.Waiting.reportLabel())
        assertEquals("connected", ConnectionPhase.Connected.reportLabel())
        assertEquals("failed(timeout)", ConnectionPhase.Failed(FailureReason.TIMEOUT).reportLabel())
        assertEquals("cancelled", ConnectionPhase.Cancelled.reportLabel())
    }
}
