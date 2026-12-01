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
            worker.submit(release = { released.incrementAndGet() }) { frames.incrementAndGet() }
            worker.clear()
            worker.submit(release = { released.incrementAndGet() }) { frames.incrementAndGet() }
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
}
