package run.jianyun.coplay.media

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal class SurfaceDetachRequest(val surface: Any) {
    private val done = CountDownLatch(1)
    @Volatile var outcome: DetachOutcome? = null
        private set

    fun complete(result: DetachOutcome) {
        if (outcome == null) outcome = result
        done.countDown()
    }

    fun await(timeoutNanos: Long, workerAlive: () -> Boolean, nanoTime: () -> Long = System::nanoTime): Boolean {
        val deadline = nanoTime() + timeoutNanos
        var interrupted = false
        try {
            while (true) {
                if (done.count == 0L || !workerAlive()) return true
                val left = deadline - nanoTime()
                if (left <= 0) return false
                try {
                    if (done.await(minOf(left, POLL_NANOS), TimeUnit.NANOSECONDS)) return true
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    private companion object {
        const val POLL_NANOS = 50_000_000L
    }
}

internal enum class DetachOutcome { NOT_RENDERING, RELEASED }
