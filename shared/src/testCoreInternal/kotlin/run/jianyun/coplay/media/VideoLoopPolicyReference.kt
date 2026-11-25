package run.jianyun.coplay.media

internal object VideoRecoveryFrameAge {
    fun isObsolete(nowNs: Long, receivedNs: Long, pendingFrames: Int, newestPendingReceivedNs: Long?): Boolean =
        nowNs >= receivedNs && nowNs - receivedNs >= 1_500_000_000 && pendingFrames > 0 &&
            newestPendingReceivedNs != null && newestPendingReceivedNs <= nowNs &&
            newestPendingReceivedNs - receivedNs >= 100_000_000
}

internal const val VIDEO_DRAIN_POLL_MS = 5L
internal const val VIDEO_IDLE_POLL_MS = 50L
internal const val VIDEO_STILL_GAP_NS = 500_000_000L

internal fun videoWorkerWaitMillis(drainsOutput: Boolean, lastQueuedNanos: Long, nowNanos: Long): Long =
    NativeVideoPolicy.workerWait(drainsOutput, lastQueuedNanos, nowNanos)
