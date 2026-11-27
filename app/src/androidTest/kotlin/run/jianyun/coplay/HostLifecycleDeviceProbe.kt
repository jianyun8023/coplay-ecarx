package run.jianyun.coplay

import android.app.Instrumentation
import android.content.Intent
import android.os.Handler
import java.util.concurrent.ExecutorService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal object HostLifecycleDeviceProbe {
    fun run(instrumentation: Instrumentation, report: (String) -> Unit) {
        val hostClass = CarPlayHostActivity::class.java
        fun field(name: String) = hostClass.getDeclaredField(name).apply { isAccessible = true }
        repeat(10) { cycle ->
            val host = instrumentation.startActivitySync(Intent(instrumentation.targetContext, hostClass)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as CarPlayHostActivity
            val executors = listOf("preparationExecutor", "teardownExecutor", "airPlayCommandExecutor")
                .map { field(it).get(host) as ExecutorService }
            executors.forEach { it.submit {}.get(5, TimeUnit.SECONDS) }
            val handler = field("mainHandler").get(host) as Handler
            val fired = AtomicBoolean()
            val pending = Runnable { fired.set(true) }
            instrumentation.runOnMainSync {
                field("pendingReconnect").set(host, pending)
                field("reconnectScheduled").setBoolean(host, true)
                handler.postDelayed(pending, 30_000)
            }
            if (cycle % 2 == 0) {
                val monitor = instrumentation.addMonitor(hostClass.name, null, false)
                instrumentation.runOnMainSync { host.recreate() }
                val replacement = checkNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 10_000))
                instrumentation.removeMonitor(monitor)
                instrumentation.runOnMainSync { replacement.finish() }
            } else {
                instrumentation.runOnMainSync { host.finish() }
            }
            instrumentation.waitForIdleSync()
            check(host.isDestroyed) { "host did not reach onDestroy at cycle $cycle" }
            check(!handler.hasCallbacks(pending) && !fired.get()) { "retry survived destruction at cycle $cycle" }
            check(field("pendingReconnect").get(host) == null)
            check(!field("reconnectScheduled").getBoolean(host))
            executors.forEach { check(it.isShutdown && it.awaitTermination(10, TimeUnit.SECONDS)) }
            check(!CarPlayBackgroundSession.isOwner(host))
            report("cycle=$cycle mode=${if (cycle % 2 == 0) "recreate" else "finish"} executorsTerminated=3 retryRemoved=true ownerDetached=true")
        }
        for (adopt in listOf(false, true)) {
            val host = instrumentation.startActivitySync(Intent(instrumentation.targetContext, hostClass)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as CarPlayHostActivity
            lateinit var request: HostStartupRequest
            instrumentation.runOnMainSync {
                field("menuOpen").setBoolean(host, true)
                field("restartGeneration").setInt(host, field("restartGeneration").getInt(host) + 1)
                request = hostClass.getDeclaredMethod("createStartupRequest", CarPlayHostActivity.DisplaySize::class.java)
                    .apply { isAccessible = true }.invoke(host, CarPlayHostActivity.DisplaySize(1920, 1080)) as HostStartupRequest
            }
            val app = instrumentation.targetContext.applicationContext
            val factory = CarPlayHostSessionFactory()
            val prepared = factory.prepare(app, request.copy(useWirelessTransport = false,
                wirelessHotspotMode = run.jianyun.coplay.network.WirelessHotspotMode.LOCAL_ONLY_HOTSPOT), { _, _ -> }, {}).getOrThrow()
            val assembled = factory.assemble(app, prepared,
                { object : run.jianyun.coplay.airplay.AirPlaySessionListener {} }, {}, {}).getOrThrow()
            instrumentation.runOnMainSync {
                field("controller").set(host, assembled.controller)
                field("sink").set(host, assembled.sink)
                CarPlayBackgroundSession.store(assembled.controller, assembled.sink, 1920, 1080, host, assembled.display) {
                    error("destroyed host stop action was retained")
                }
                host.finish()
            }
            instrumentation.waitForIdleSync()
            check(host.isDestroyed && !CarPlayBackgroundSession.isOwner(host))
            check(CarPlayBackgroundSession.snapshot()?.controller === assembled.controller)
            if (adopt) {
                val replacement = instrumentation.startActivitySync(Intent(app, hostClass)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as CarPlayHostActivity
                check(CarPlayBackgroundSession.isOwner(replacement))
                check(CarPlayBackgroundSession.snapshot()?.controller === assembled.controller)
            }
            val stopped = CountDownLatch(1)
            instrumentation.runOnMainSync { CarPlayBackgroundSession.stop { stopped.countDown() } }
            check(stopped.await(15, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            check(assembled.controller.isClosed() && !CarPlayBackgroundSession.hasSession())
            report("background adopt=$adopt sameController=true stopCompleted=true")
        }
    }
}
