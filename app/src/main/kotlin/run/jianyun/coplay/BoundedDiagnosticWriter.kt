package run.jianyun.coplay

import java.io.Closeable
import java.util.ArrayDeque

internal class BoundedDiagnosticWriter<T : Any>(
    private val maxPending: Int = 64,
    private val write: (T) -> Unit,
) : Closeable {
    private val monitor = Object()
    private val pending = ArrayDeque<T>()
    private var closed = false
    private var active = false
    private var dropped = 0L

    init {
        require(maxPending > 0)
        Thread(::drain, "coplay-diagnostic-writer").apply {
            isDaemon = true
            start()
        }
    }

    fun enqueue(entry: T): Boolean = synchronized(monitor) {
        if (closed) return@synchronized false
        if (pending.size == maxPending) {
            pending.removeFirst()
            dropped++
        }
        pending.addLast(entry)
        monitor.notifyAll()
        true
    }

    internal val pendingCount: Int get() = synchronized(monitor) { pending.size }
    internal val droppedCount: Long get() = synchronized(monitor) { dropped }

    private fun drain() {
        while (true) {
            val next = synchronized(monitor) {
                while (pending.isEmpty() && !closed) monitor.wait()
                if (pending.isEmpty()) return
                active = true
                pending.removeFirst()
            }
            try {
                runCatching { write(next) }
            } finally {
                synchronized(monitor) {
                    active = false
                    monitor.notifyAll()
                }
            }
        }
    }

    fun awaitIdle(timeoutMillis: Long): Boolean = synchronized(monitor) {
        val deadline = System.nanoTime() + timeoutMillis.coerceAtLeast(0) * 1_000_000L
        while (active || pending.isNotEmpty()) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) return@synchronized false
            monitor.wait(remaining / 1_000_000L, (remaining % 1_000_000L).toInt())
        }
        true
    }

    override fun close() = synchronized(monitor) {
        closed = true
        monitor.notifyAll()
    }
}
