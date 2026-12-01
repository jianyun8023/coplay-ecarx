package run.jianyun.coplay.hud

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal class NavigationOutputWorker(name: String, private val clearOutput: () -> Unit) {
    private val executor = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue<Runnable>(128), { task -> Thread(task, name).apply { isDaemon = true } })
    private var accepting = false

    private inner class PendingOutput(private val release: (() -> Unit)?, private val action: () -> Unit) : Runnable {
        override fun run() {
            runCatching {
                try { action() } finally { discard() }
            }.onFailure { clear() }
        }

        fun discard() { release?.invoke() }
    }

    @Synchronized fun start(clear: () -> Unit = clearOutput, initialize: () -> Unit) {
        if (accepting) return
        accepting = true
        discardPending()
        executor.execute { runCatching { clear(); initialize() } }
    }

    @Synchronized fun submit(release: (() -> Unit)? = null, action: () -> Unit) {
        if (!accepting) {
            release?.invoke()
            return
        }
        val pending = PendingOutput(release, action)
        try {
            executor.execute(pending)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            pending.discard()
            clear()
        }
    }

    @Synchronized fun clear(clear: () -> Unit = clearOutput) {
        accepting = false
        discardPending()
        executor.execute { runCatching(clear) }
    }

    private fun discardPending() {
        val pending = ArrayList<Runnable>()
        executor.queue.drainTo(pending)
        pending.forEach { (it as? PendingOutput)?.discard() }
    }
}
