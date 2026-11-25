// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.connection

internal sealed interface ConnectionPhase {
    data object Idle : ConnectionPhase

    data object Preparing : ConnectionPhase

    data object Waiting : ConnectionPhase

    data object Connected : ConnectionPhase

    data class Failed(val reason: FailureReason) : ConnectionPhase

    data object Cancelled : ConnectionPhase
}

internal enum class FailureReason { TIMEOUT, SETUP_ERROR, CONNECT_ERROR, USER_CANCELLED }

internal class ConnectionStateMachine(
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    private val scheduler: Scheduler = NoopScheduler,
    private val onPhase: (ConnectionPhase) -> Unit = {},
) {
    internal interface Scheduler {
        fun postDelayed(delayMillis: Long, action: () -> Unit): Any?
        fun cancel(token: Any?)
    }

    internal object NoopScheduler : Scheduler {
        override fun postDelayed(delayMillis: Long, action: () -> Unit): Any? = null
        override fun cancel(token: Any?) = Unit
    }

    var phase: ConnectionPhase = ConnectionPhase.Idle
        private set

    private var timeoutToken: Any? = null

    val isBusy: Boolean get() = phase is ConnectionPhase.Preparing || phase is ConnectionPhase.Waiting

    fun begin() {
        transition(ConnectionPhase.Preparing)
        armTimeout()
    }

    fun waiting() {
        if (phase is ConnectionPhase.Connected || phase is ConnectionPhase.Cancelled) return
        if (phase == ConnectionPhase.Idle) transition(ConnectionPhase.Preparing)
        transition(ConnectionPhase.Waiting)
        if (timeoutToken == null) armTimeout()
    }

    fun connected() {
        if (phase is ConnectionPhase.Connected) return
        transition(ConnectionPhase.Connected)
        cleanup()
    }

    fun fail(reason: FailureReason) {
        val current = phase
        if (current is ConnectionPhase.Failed && current.reason == reason) return
        transition(ConnectionPhase.Failed(reason))
        cleanup()
    }

    fun cancel(reason: FailureReason = FailureReason.USER_CANCELLED) {
        transition(ConnectionPhase.Cancelled)
        cleanup()
    }

    fun observe(active: Boolean, session: Boolean, projectionRequested: Boolean, setupError: Boolean) {
        when {
            active -> connected()
            setupError -> if (!isTerminal()) fail(FailureReason.SETUP_ERROR)
            session || projectionRequested -> waiting()
        }
    }

    fun reset() {
        cleanup()
        transition(ConnectionPhase.Idle)
    }

    fun cleanup() {
        scheduler.cancel(timeoutToken)
        timeoutToken = null
    }

    private fun armTimeout() {
        cleanup()
        timeoutToken = scheduler.postDelayed(timeoutMillis) {
            if (phase is ConnectionPhase.Preparing || phase is ConnectionPhase.Waiting) {
                fail(FailureReason.TIMEOUT)
            }
        }
    }

    private fun isTerminal(): Boolean =
        phase is ConnectionPhase.Connected || phase is ConnectionPhase.Failed || phase is ConnectionPhase.Cancelled

    private fun transition(next: ConnectionPhase) {
        if (phase == next) return
        phase = next
        onPhase(next)
    }

    companion object {
        const val DEFAULT_TIMEOUT_MILLIS: Long = 60_000
    }
}

internal fun ConnectionPhase.reportLabel(): String = when (this) {
    ConnectionPhase.Idle -> "idle"
    ConnectionPhase.Preparing -> "preparing"
    ConnectionPhase.Waiting -> "waiting"
    ConnectionPhase.Connected -> "connected"
    is ConnectionPhase.Failed -> "failed(" + reason.name.lowercase() + ")"
    ConnectionPhase.Cancelled -> "cancelled"
}
