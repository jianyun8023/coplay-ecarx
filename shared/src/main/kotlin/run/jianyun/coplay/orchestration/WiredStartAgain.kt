package run.jianyun.coplay.orchestration

import run.jianyun.coplay.transport.Iap2WiredControlClient.StartAgain

internal object WiredStartAgain {
    const val QUIET_MILLIS = 2_000L

    fun decide(
        nowNanos: Long,
        startSentAtNanos: Long,
        linkOpenedAtNanos: Long?,
        sessionActive: Boolean,
        connectionAttemptSinceLinkOpened: Boolean,
    ): StartAgain = StartAgain.entries[StartupWatchdogCore.startAgain(
        nowNanos, startSentAtNanos, linkOpenedAtNanos, sessionActive, connectionAttemptSinceLinkOpened,
    )]
}
