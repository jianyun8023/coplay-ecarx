package run.jianyun.coplay.media

/** One session's actual request timestamps, including forced refreshes and native-pipe events. */
internal class VideoKeyFrameRequests {
    private var last = 0L
    fun record(nowNanos: Long) { last = nowNanos }
    fun requestIfDue(nowNanos: Long): Boolean {
        // The Rust rule: a forced refresh always records; otherwise one request per second.
        if (last != 0L && nowNanos - last < 1_000_000_000L) return false
        last = nowNanos
        return true
    }
}
