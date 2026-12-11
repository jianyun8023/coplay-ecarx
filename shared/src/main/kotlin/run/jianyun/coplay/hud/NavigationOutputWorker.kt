package run.jianyun.coplay.hud

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal class NavigationOutputWorker(name: String, private val clearOutput: () -> Unit) {
    private val executor = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue<Runnable>(128), { task -> Thread(task, name).apply { isDaemon = true } })
    private var accepting = false
    private var latestPending: PendingOutput? = null

    private inner class PendingOutput(private val release: (() -> Unit)?, private val action: () -> Unit) : Runnable {
        override fun run() {
            synchronized(this@NavigationOutputWorker) {
                if (latestPending === this) latestPending = null
            }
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

    @Synchronized fun submit(release: (() -> Unit)? = null, latestOnly: Boolean = false, action: () -> Unit) {
        if (!accepting) {
            release?.invoke()
            return
        }
        if (latestOnly) latestPending?.let { if (executor.remove(it)) it.discard() }
        val pending = PendingOutput(release, action)
        if (latestOnly) latestPending = pending
        try {
            executor.execute(pending)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            pending.discard()
            clear()
        }
    }

    fun handOffLatest(next: NavigationOutputWorker, release: (() -> Unit)?, prepare: () -> Unit, action: () -> Unit) {
        val owner = HandOff(release)
        submit(owner::releaseUnlessHandedOff, latestOnly = true) {
            if (!synchronized(next) { next.accepting }) return@submit
            prepare()
            owner.handedOff = true
            next.submit(owner::release, latestOnly = true, action)
        }
    }

    private class HandOff(private val onRelease: (() -> Unit)?) {
        private val released = AtomicBoolean(onRelease == null)
        @Volatile var handedOff = false

        fun releaseUnlessHandedOff() { if (!handedOff) release() }

        fun release() { if (released.compareAndSet(false, true)) onRelease?.invoke() }
    }

    @Synchronized fun clear(clear: () -> Unit = clearOutput) {
        accepting = false
        discardPending()
        executor.execute { runCatching(clear) }
    }

    private fun discardPending() {
        val pending = ArrayList<Runnable>()
        executor.queue.drainTo(pending)
        latestPending = null
        pending.forEach { (it as? PendingOutput)?.discard() }
    }
}
