package run.jianyun.coplay.hud

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal class NavigationOutputWorker(name: String, private val clearOutput: () -> Unit) {
    private val executor = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue<Runnable>(128), { task -> Thread(task, name).apply { isDaemon = true } })
    private var accepting = false

    @Synchronized fun start(clear: () -> Unit = clearOutput, initialize: () -> Unit) {
        if (accepting) return
        accepting = true
        executor.queue.clear()
        executor.execute { runCatching { clear(); initialize() } }
    }

    @Synchronized fun submit(action: () -> Unit) {
        if (!accepting) return
        try {
            executor.execute { runCatching(action).onFailure { clear() } }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            clear()
        }
    }

    @Synchronized fun clear(clear: () -> Unit = clearOutput) {
        accepting = false
        executor.queue.clear()
        executor.execute { runCatching(clear) }
    }
}
