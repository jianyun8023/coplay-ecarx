@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package run.jianyun.coplay.media

internal object NativeVideoTiming {
    init { run.jianyun.coplay.airplay.NativeMedia.requireAvailable() }
    @JvmStatic external fun backlogCreate(): LongArray
    @JvmStatic external fun backlogEvent(owner: LongArray, event: Int, nowNanos: Long, receivedNanos: Long, pending: Int, newestNanos: Long, hasNewest: Boolean): Boolean
}
