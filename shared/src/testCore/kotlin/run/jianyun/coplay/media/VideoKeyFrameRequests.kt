package run.jianyun.coplay.media

internal class VideoKeyFrameRequests {
    private var last = 0L
    fun record(nowNanos: Long) { last = nowNanos }
    fun requestIfDue(nowNanos: Long): Boolean {
        if (last != 0L && nowNanos - last < 1_000_000_000L) return false
        last = nowNanos
        return true
    }
}
