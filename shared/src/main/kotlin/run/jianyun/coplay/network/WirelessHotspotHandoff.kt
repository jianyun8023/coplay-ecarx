package run.jianyun.coplay.network

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** One physical hotspot, including replacement controllers after the host's bounded teardown wait. */
internal object WirelessHotspotHandoff {
    private var pending: Release? = null

    class Release internal constructor(
        private val completed: CountDownLatch,
        private var predecessor: Release?,
    ) {
        fun awaitPredecessor(current: () -> Boolean): Boolean {
            var previous = predecessor
            while (previous != null) {
                while (!previous.completed.await(100, TimeUnit.MILLISECONDS)) {
                    if (!current()) return false
                }
                previous = previous.predecessor
            }
            synchronized(WirelessHotspotHandoff) { predecessor = null }
            return current()
        }

        internal fun unfinishedPredecessor(): Release? {
            var previous: Release? = this
            while (previous != null && previous.completed.count == 0L) previous = previous.predecessor
            return previous
        }
    }

    /** Claim only a completion dependency; the original run owns and releases every platform object. */
    @Synchronized fun claim(completed: CountDownLatch): Release =
        Release(completed, pending?.unfinishedPredecessor()).also { pending = it }
}
