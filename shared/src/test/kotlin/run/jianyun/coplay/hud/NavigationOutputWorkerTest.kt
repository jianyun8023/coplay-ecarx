package run.jianyun.coplay.hud

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class NavigationOutputWorkerTest {
    private fun await(latch: CountDownLatch) = assertTrue(latch.await(3, TimeUnit.SECONDS))

    @Test fun `blocked HUD does not block caller or independent cluster`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val clusterReleased = CountDownLatch(1)
        val clusterRan = AtomicInteger()
        val hud = NavigationOutputWorker("test-hud") {}
        val cluster = NavigationOutputWorker("test-cluster") {}
        hud.start {}
        cluster.start {}
        try {
            hud.submit { entered.countDown(); release.await(3, TimeUnit.SECONDS) }
            await(entered)
            cluster.submit(release = { clusterReleased.countDown() }) { clusterRan.incrementAndGet() }
            await(clusterReleased)
            assertEquals(1, clusterRan.get())
        } finally { release.countDown(); hud.clear(); cluster.clear() }
    }

    @Test fun `clear discards pending guidance and rejects late frames until restart`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cleared = CountDownLatch(1)
        val starts = AtomicInteger()
        val frames = AtomicInteger()
        val released = AtomicInteger()
        val worker = NavigationOutputWorker("test-cleanup") { if (starts.get() > 0) cleared.countDown() }
        worker.start { starts.incrementAndGet() }
        try {
            worker.submit { entered.countDown(); release.await(3, TimeUnit.SECONDS) }
            await(entered)
            worker.submit(release = { released.incrementAndGet() }, latestOnly = true) { frames.incrementAndGet() }
            worker.clear()
            worker.submit(release = { released.incrementAndGet() }, latestOnly = true) { frames.incrementAndGet() }
            release.countDown()
            await(cleared)
            assertEquals(0, frames.get())
            assertEquals(2, released.get())
            val resumed = CountDownLatch(1)
            worker.start {}
            worker.submit { resumed.countDown() }
            await(resumed)
        } finally { release.countDown(); worker.clear() }
    }

    @Test fun `overflow clears incremental stream instead of replaying partial route`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cleared = CountDownLatch(1)
        val initialized = CountDownLatch(1)
        val frames = AtomicInteger()
        val released = AtomicInteger()
        val worker = NavigationOutputWorker("test-overflow") { if (initialized.count == 0L) cleared.countDown() }
        worker.start { initialized.countDown() }
        await(initialized)
        try {
            worker.submit { entered.countDown(); release.await(3, TimeUnit.SECONDS) }
            await(entered)
            repeat(140) { worker.submit(release = { released.incrementAndGet() }) { frames.incrementAndGet() } }
            release.countDown()
            await(cleared)
            assertEquals(0, frames.get())
            assertEquals(140, released.get())
        } finally { release.countDown(); worker.clear() }
    }

    @Test fun `unexpected output failure clears ownership and discards queued guidance`() {
        val initialized = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cleared = CountDownLatch(1)
        val frames = AtomicInteger()
        val released = AtomicInteger()
        val worker = NavigationOutputWorker("test-failure") { if (initialized.count == 0L) cleared.countDown() }
        worker.start { initialized.countDown() }
        await(initialized)
        try {
            worker.submit(release = { released.incrementAndGet() }) {
                entered.countDown(); release.await(3, TimeUnit.SECONDS); error("output failed")
            }
            await(entered)
            worker.submit(release = { released.incrementAndGet() }) { frames.incrementAndGet() }
            release.countDown()
            await(cleared)
            worker.submit { frames.incrementAndGet() }
            assertEquals(0, frames.get())
            assertEquals(2, released.get())
            val resumed = CountDownLatch(1)
            worker.start {}
            worker.submit { resumed.countDown() }
            await(resumed)
        } finally { release.countDown(); worker.clear() }
    }

    @Test fun `latest sample replaces only queued sample and follows intervening route updates`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = CountDownLatch(1)
        val released = List(3) { AtomicInteger() }
        val order = java.util.concurrent.CopyOnWriteArrayList<String>()
        val worker = NavigationOutputWorker("test-latest-order") {}
        worker.start {}
        try {
            worker.submit(release = { released[0].incrementAndGet() }, latestOnly = true) {
                order += "running"
                entered.countDown()
                release.await(3, TimeUnit.SECONDS)
            }
            await(entered)
            worker.submit(release = { released[1].incrementAndGet() }, latestOnly = true) { order += "superseded" }
            worker.submit { order += "route" }
            worker.submit(release = { released[2].incrementAndGet() }, latestOnly = true) { order += "latest" }
            assertEquals(listOf(0, 1, 0), released.map { it.get() })
            worker.submit { done.countDown() }
            release.countDown()
            await(done)
            assertEquals(listOf("running", "route", "latest"), order)
            assertEquals(listOf(1, 1, 1), released.map { it.get() })
        } finally { release.countDown(); worker.clear() }
    }

    @Test fun `sample backlog stays bounded without overflowing the navigation stream`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = CountDownLatch(1)
        val released = AtomicInteger()
        val samples = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val routes = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val worker = NavigationOutputWorker("test-latest-backlog") {}
        worker.start {}
        try {
            worker.submit { entered.countDown(); release.await(3, TimeUnit.SECONDS) }
            await(entered)
            repeat(140) { index ->
                worker.submit(release = { released.incrementAndGet() }, latestOnly = true) { samples += index }
                if (index % 20 == 0) worker.submit { routes += index }
            }
            assertEquals(139, released.get())
            worker.submit { done.countDown() }
            release.countDown()
            await(done)
            assertEquals(listOf(139), samples)
            assertEquals((0..120 step 20).toList(), routes)
            assertEquals(140, released.get())
        } finally { release.countDown(); worker.clear() }
    }

    @Test fun `sample already dequeued before replacement still runs and releases exactly once`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val dequeued = CountDownLatch(1)
        val done = CountDownLatch(1)
        val released = List(2) { AtomicInteger() }
        val order = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val worker = NavigationOutputWorker("test-latest-dequeued") {}
        val executor = worker.javaClass.getDeclaredField("executor").apply { isAccessible = true }
            .get(worker) as java.util.concurrent.ThreadPoolExecutor
        worker.start {}
        try {
            worker.submit { entered.countDown(); release.await(3, TimeUnit.SECONDS) }
            await(entered)
            worker.submit(release = { released[0].incrementAndGet() }, latestOnly = true) { order += 0 }
            val pending = checkNotNull(executor.queue.poll())
            executor.execute { dequeued.countDown(); pending.run() }
            synchronized(worker) {
                release.countDown()
                await(dequeued)
                worker.submit(release = { released[1].incrementAndGet() }, latestOnly = true) { order += 1 }
                assertEquals(listOf(0, 0), released.map { it.get() })
                assertTrue(order.isEmpty())
            }
            worker.submit { done.countDown() }
            await(done)
            assertEquals(listOf(0, 1), order)
            assertEquals(listOf(1, 1), released.map { it.get() })
        } finally { release.countDown(); worker.clear() }
    }

    @Test fun `hand-off prepares on the first worker and releases once after the next worker runs`() {
        val analysis = NavigationOutputWorker("test-analysis") {}
        val output = NavigationOutputWorker("test-output") {}
        analysis.start {}
        output.start {}
        try {
            val threads = java.util.concurrent.CopyOnWriteArrayList<String>()
            val released = AtomicInteger()
            val done = CountDownLatch(1)
            analysis.handOffLatest(output, { released.incrementAndGet(); done.countDown() },
                prepare = { threads += Thread.currentThread().name }) { threads += Thread.currentThread().name }
            await(done)
            assertEquals(listOf("test-analysis", "test-output"), threads)
            assertEquals(1, released.get())
        } finally { analysis.clear(); output.clear() }
    }

    @Test fun `hand-off releases replaced, refused and failed samples exactly once`() {
        val entered = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val refused = CountDownLatch(1)
        val failed = CountDownLatch(1)
        val released = AtomicInteger()
        val ran = AtomicInteger()
        val analysis = NavigationOutputWorker("test-analysis") {}
        val output = NavigationOutputWorker("test-output") {}
        analysis.start {}
        try {
            analysis.submit { entered.countDown(); proceed.await(3, TimeUnit.SECONDS) }
            await(entered)
            analysis.handOffLatest(output, { released.incrementAndGet() }, prepare = {}) { ran.incrementAndGet() }
            val prepared = AtomicInteger()
            analysis.handOffLatest(output, { released.incrementAndGet(); refused.countDown() },
                prepare = { prepared.incrementAndGet() }) { ran.incrementAndGet() }
            assertEquals(1, released.get())
            proceed.countDown()
            await(refused)
            assertEquals(2, released.get())
            assertEquals("a stopped next stage must not cost an analysis", 0, prepared.get())
            output.start {}
            analysis.handOffLatest(output, { released.incrementAndGet(); failed.countDown() },
                prepare = { error("analysis failed") }) { ran.incrementAndGet() }
            await(failed)
            assertEquals(3, released.get())
            assertEquals(0, ran.get())
        } finally { proceed.countDown(); analysis.clear(); output.clear() }
    }
}
