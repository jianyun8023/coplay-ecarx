package run.jianyun.coplay.network

object HotspotHeadStart {
    private val lock = Object()
    private var running = false

    fun begin(): Boolean = synchronized(lock) {
        if (running) false else { running = true; true }
    }

    fun finish() = synchronized(lock) {
        running = false
        lock.notifyAll()
    }

    fun isRunning(): Boolean = synchronized(lock) { running }

    fun await(timeoutMillis: Long, isCancelled: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        synchronized(lock) {
            while (running) {
                val remaining = (deadline - System.nanoTime()) / 1_000_000L
                if (remaining <= 0 || isCancelled()) return false
                lock.wait(minOf(remaining, 100L))
            }
            return true
        }
    }
}
