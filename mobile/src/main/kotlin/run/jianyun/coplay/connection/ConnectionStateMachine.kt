// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.connection

/**
 * Explicit connection lifecycle for the CoPlay projection link.
 *
 * This is the single source of truth for "what phase is the connection in" so the UI and diagnostics no
 * longer infer it from a scatter of booleans (session stored / projection requested / setup error). The
 * lifecycle and its timeout/cleanup live in ONE place ([ConnectionStateMachine]); callers only feed events.
 *
 * [Idle] -> [Preparing] -> [Waiting] -> [Connected]
 *                       \-> [Failed] (timeout / setup / connect error)
 *                       \-> [Cancelled] (user cancelled)
 */
internal sealed interface ConnectionPhase {
    /** Nothing has been requested yet. */
    data object Idle : ConnectionPhase

    /** Requested; hotspot/permissions/validation are being arranged before the phone is dialled. */
    data object Preparing : ConnectionPhase

    /** Projection was requested and we are waiting for the iPhone to attach (the timed phase). */
    data object Waiting : ConnectionPhase

    /** A CarPlay session is live. */
    data object Connected : ConnectionPhase

    /** Terminal failure; [reason] explains why so the UI can offer recovery. */
    data class Failed(val reason: FailureReason) : ConnectionPhase

    /** Terminal user cancellation. */
    data object Cancelled : ConnectionPhase
}

internal enum class FailureReason { TIMEOUT, SETUP_ERROR, CONNECT_ERROR, USER_CANCELLED }

/**
 * Centralised connection state machine: one timeout, one cleanup. Not thread-safe; drive it from the main
 * thread (it is owned by the Activity). Pure Kotlin so it is unit-testable with a fake [Scheduler].
 */
internal class ConnectionStateMachine(
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    private val scheduler: Scheduler = NoopScheduler,
    private val onPhase: (ConnectionPhase) -> Unit = {},
) {
    /** Injectable timer so tests need no Android Handler and the timeout is deterministic. */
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

    /** A connection attempt starts: enter Preparing and arm the single timeout. */
    fun begin() {
        transition(ConnectionPhase.Preparing)
        armTimeout()
    }

    /** The phone has not attached yet but we are actively waiting on it (hotspot up / projection asked). */
    fun waiting() {
        if (phase is ConnectionPhase.Connected || phase is ConnectionPhase.Cancelled) return
        if (phase == ConnectionPhase.Idle) transition(ConnectionPhase.Preparing)
        transition(ConnectionPhase.Waiting)
        if (timeoutToken == null) armTimeout()
    }

    /** The CarPlay session is live. Cancels the timeout (centralised cleanup). */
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

    /** Reflect authoritative runtime flags into the machine without adding control flow of its own. */
    fun observe(active: Boolean, session: Boolean, projectionRequested: Boolean, setupError: Boolean) {
        when {
            active -> connected()
            setupError -> if (!isTerminal()) fail(FailureReason.SETUP_ERROR)
            session || projectionRequested -> waiting()
            // Otherwise leave the current phase untouched (e.g. Idle before a request, or a terminal state).
        }
    }

    fun reset() {
        cleanup()
        transition(ConnectionPhase.Idle)
    }

    /** Cancel any pending timeout. Idempotent; the ONLY place timeout resources are released. */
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

/** Stable, locale-free label for diagnostics (do not localise: reports are compared/supported offline). */
internal fun ConnectionPhase.reportLabel(): String = when (this) {
    ConnectionPhase.Idle -> "idle"
    ConnectionPhase.Preparing -> "preparing"
    ConnectionPhase.Waiting -> "waiting"
    ConnectionPhase.Connected -> "connected"
    is ConnectionPhase.Failed -> "failed(" + reason.name.lowercase() + ")"
    ConnectionPhase.Cancelled -> "cancelled"
}
