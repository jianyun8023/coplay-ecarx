package run.jianyun.coplay.media

internal object TouchLatencyProbe {
    @Volatile var maxSendNs = 0L

    fun onTouchSent(sentAtNs: Long, sendDurationNs: Long) {
        NativeVideoFlow.touchSent(sentAtNs)
        if (sendDurationNs > maxSendNs) maxSendNs = sendDurationNs
    }

    fun onFrame(nowNs: Long): Long = NativeVideoFlow.touchFrame(nowNs)
}
