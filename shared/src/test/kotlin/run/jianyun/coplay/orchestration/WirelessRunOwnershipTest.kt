package run.jianyun.coplay.orchestration

import run.jianyun.coplay.airplay.*
import run.jianyun.coplay.network.CarPlayVpnService
import run.jianyun.coplay.network.CarPlayBonjour
import run.jianyun.coplay.network.CarPlayBonjourDiscoverySnapshot
import run.jianyun.coplay.network.CarPlayBonjourEndpoint
import run.jianyun.coplay.network.CarPlayBonjourEvent
import run.jianyun.coplay.network.WirelessHotspotInfo
import run.jianyun.coplay.network.WirelessHotspotManager
import run.jianyun.coplay.transport.BlockingDuplexByteStream
import run.jianyun.coplay.transport.Iap2IdentificationConfig
import run.jianyun.coplay.transport.BluetoothRfcommDuplexStream
import run.jianyun.coplay.transport.BluetoothRfcommSocketAccess
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.FutureTask
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow

import org.robolectric.Shadows.shadowOf
import android.os.Looper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE, shadows = [RecoveryBonjourDiagnosticShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)

class WirelessRunOwnershipTest {
    private var handlerClears = 0
    private var onHandlerClear: () -> Unit = {}
    private val statuses = mutableListOf<CarPlayStatus>()
    private val listenerEvents = mutableListOf<String>()
    private val controller = CarPlayController(
        RuntimeEnvironment.getApplication(),
        CarPlayRuntimeConfig(
            mfiTarget = MfiTarget.LOCAL, transport = CarPlayTransport.WIRELESS,
            identification = Iap2IdentificationConfig(name = "test", modelIdentifier = "test", manufacturer = "test",
                serialNumber = "test", firmwareVersion = "1", hardwareVersion = "1", carPlayUsbInterfaceNumber = 3),
        ),
        AirPlayConfig("test", "test", "", "1", AirPlayDisplayConfig(800, 480)),
        AirPlayIdentity.generate(), PairingStore(), object : AirPlaySessionListener {
            override val debugLogsEnabled = true
            override fun onDebugLog(message: String) { listenerEvents += message }
        },
        object : AirPlayMediaHandler {
            override fun setIapTunnelHandler(handler: ((BlockingDuplexByteStream) -> Boolean)?) {
                if (handler == null) { handlerClears++; onHandlerClear() }
            }
        }, { statuses += it },
    )
    private val runType = controller.javaClass.declaredClasses.single { it.simpleName == "WirelessRun" }

    @After fun close() {
        controller.close()
        assertTrue(controller.awaitClosed(2_000))
    }

    @Test fun retiredRunClosesOnlyItsOwnResourcesAndOnlyOnce() {
        val old = run(1)
        var oldCloses = 0
        var newCloses = 0
        field(old, "hotspot", hotspot { oldCloses++ })
        val current = run(2)
        field(current, "hotspot", hotspot { newCloses++ })
        closeRun(old)
        closeRun(old)
        assertEquals(1, oldCloses)
        assertEquals(0, newCloses)
        assertEquals("Old teardown must not remove the new tunnel handler", 0, handlerClears)
        closeRun(current)
        assertEquals(1, newCloses)
        assertEquals(1, handlerClears)
    }

    @Test fun blockingHotspotCloseUnpublishesOffLockAndCommitsOnlyAfterSdkReturns() {
        val old = run(1)
        val state = field(old, "state") as WirelessRunState
        val lock = requireNotNull(field(controller, "wirelessResourceLock"))
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = CopyOnWriteArrayList<String>()
        onHandlerClear = {
            assertFalse(Thread.holdsLock(lock))
            calls += "handler"
        }
        field(old, "hotspot", hotspot {
            assertFalse("SDK close must run outside the resource monitor", Thread.holdsLock(lock))
            assertNull(field(old, "hotspot"))
            assertEquals(WirelessRunState.Lifecycle.CLOSING, state.lifecycle)
            calls += "hotspot-enter"
            closeRun(old) // Synchronous reentrant close must neither wait nor release twice.
            reached.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            calls += "hotspot-return"
        })
        val cleanup = background { closeRun(old); calls += "committed" }
        try {
            assertTrue(reached.await(5, TimeUnit.SECONDS))
            background { synchronized(lock) { calls += "lock-acquired" } }.get(2, TimeUnit.SECONDS)
            closeRun(old)
            assertEquals(WirelessRunState.Lifecycle.CLOSING, state.lifecycle)
            assertEquals(1L, (field(old, "resourcesReleased") as CountDownLatch).count)
            assertEquals(listOf("handler", "hotspot-enter", "lock-acquired"), calls)
        } finally { release.countDown(); cleanup.get(5, TimeUnit.SECONDS) }
        assertEquals(WirelessRunState.Lifecycle.CLOSED, state.lifecycle)
        assertEquals(0L, (field(old, "resourcesReleased") as CountDownLatch).count)
        closeRun(old)
        assertEquals(listOf("handler", "hotspot-enter", "lock-acquired", "hotspot-return", "committed"), calls)
    }

    @Test fun replacementOfAWaitingRunStillWaitsForTheOriginalHotspotRelease() {
        val old = run(1)
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = RecordingExecutor()
        field(controller, "executor", executor)
        field(old, "hotspot", hotspot { reached.countDown(); check(release.await(5, TimeUnit.SECONDS)) })
        startWireless()
        assertTrue(reached.await(5, TimeUnit.SECONDS))
        val middle = requireNotNull(field(controller, "wirelessRun"))
        try {
            startWireless()
            val newest = requireNotNull(field(controller, "wirelessRun"))
            assertNotSame(middle, newest)
            assertFalse("Neither replacement can start before the old SDK close returns",
                executor.submitted.await(200, TimeUnit.MILLISECONDS))
            assertEquals(WirelessRunState.Lifecycle.CLOSING, (field(old, "state") as WirelessRunState).lifecycle)
            assertSame(newest, field(controller, "wirelessRun"))
        } finally { release.countDown() }
        assertTrue("The newest run can start after physical release", executor.submitted.await(5, TimeUnit.SECONDS))
        assertEquals(1, executor.count)
        assertEquals(WirelessRunState.Lifecycle.CLOSED, (field(old, "state") as WirelessRunState).lifecycle)
    }

    @Test fun bluetoothHandoffCloseDoesNotHoldTheLockOrReleaseTheNextRunsBarrierEarly() {
        val old = run(1)
        val lock = requireNotNull(field(controller, "wirelessResourceLock"))
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val readDone = CountDownLatch(1)
        var closes = 0
        val stream = BluetoothRfcommDuplexStream(object : BluetoothRfcommSocketAccess {
            override fun inputStream() = object : java.io.InputStream() {
                override fun read(): Int { readDone.await(); return -1 }
            }
            override fun outputStream() = java.io.ByteArrayOutputStream()
            override fun close() {
                assertFalse(Thread.holdsLock(lock))
                closes++
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                readDone.countDown()
            }
        })
        field(old, "bluetoothStream", stream)
        val state = field(old, "state") as WirelessRunState
        assertTrue(state.requestHandoff())
        assertTrue(state.markTunnelReady())
        runType.getDeclaredMethod("maybeCompleteWirelessHandoff").apply { isAccessible = true }.invoke(old)
        val executor = RecordingExecutor()
        field(controller, "executor", executor)
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            background { synchronized(lock) { assertNull(field(old, "bluetoothStream")) } }.get(2, TimeUnit.SECONDS)
            closeRun(old)
            assertEquals(WirelessRunState.Lifecycle.CLOSING, state.lifecycle)
            startWireless()
            assertFalse(executor.submitted.await(200, TimeUnit.MILLISECONDS))
        } finally { release.countDown(); readDone.countDown() }
        assertTrue(executor.submitted.await(5, TimeUnit.SECONDS))
        assertEquals(1, closes)
        assertEquals(WirelessRunState.Lifecycle.CLOSED, state.lifecycle)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("The old handoff must not publish active for the new run", statuses.none { it is CarPlayStatus.WirelessActive })
    }

    @Test fun aNewControllerWaitsForTheOldHotspotEvenAfterTheHostsTeardownWaitTimesOut() {
        val old = run(1)
        val awaitPredecessor = runType.getDeclaredMethod("awaitHotspotPredecessor").apply { isAccessible = true }
        awaitPredecessor.invoke(old)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        field(old, "hotspot", hotspot { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) })
        val next = CarPlayController(
            RuntimeEnvironment.getApplication(), field(controller, "config") as CarPlayRuntimeConfig,
            field(controller, "airPlayConfig") as AirPlayConfig,
            AirPlayIdentity.generate(), PairingStore(), object : AirPlaySessionListener {},
            object : AirPlayMediaHandler {}, {},
        )
        val nextLifecycle = field(next, "lifecycle") as ControllerLifecycleCore
        val nextRun = runType.getDeclaredConstructor(CarPlayController::class.java, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.newInstance(next, nextLifecycle.beginWireless())
        field(next, "wirelessRun", nextRun)
        val started = CountDownLatch(1)
        var startup: FutureTask<Unit>? = null
        try {
            controller.close()
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertFalse("Host timeout is not physical release", controller.awaitClosed(1))
            startup = background { awaitPredecessor.invoke(nextRun); started.countDown() }
            assertFalse("The new controller must not touch hotspot hardware yet", started.await(200, TimeUnit.MILLISECONDS))
            release.countDown()
            assertTrue(controller.awaitClosed(2_000))
            startup.get(2, TimeUnit.SECONDS)
            assertEquals(0L, started.count)
        } finally {
            release.countDown()
            startup?.get(5, TimeUnit.SECONDS)
            next.close()
            assertTrue(next.awaitClosed(2_000))
        }
    }

    private fun startWireless() = controller.javaClass.getDeclaredMethod("startWireless", Int::class.javaObjectType)
        .apply { isAccessible = true }.invoke(controller, null)

    private fun background(action: () -> Unit): FutureTask<Unit> = FutureTask(action).also {
        Thread(it, "wireless-resource-test").apply { isDaemon = true; start() }
    }

    private class RecordingExecutor : AbstractExecutorService() {
        val submitted = CountDownLatch(1)
        @Volatile var count = 0
        private var stopped = false
        override fun execute(task: Runnable) { count++; submitted.countDown() }
        override fun shutdown() { stopped = true }
        override fun shutdownNow(): MutableList<Runnable> { stopped = true; return mutableListOf() }
        override fun isShutdown() = stopped
        override fun isTerminated() = stopped
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    }

    @Test fun retiredTunnelReadyCannotMarkTheNewAddressReachableOrReportStatus() {
        val old = run(1)
        val current = run(2)
        runType.getDeclaredMethod("onWirelessTunnelReady", Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(old, 1)
        assertFalse((field(old, "state") as WirelessRunState).addressFamilyReachable)
        assertFalse((field(current, "state") as WirelessRunState).addressFamilyReachable)
        runType.getDeclaredMethod("onStatus", CarPlayStatus::class.java, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(old, CarPlayStatus.WirelessActive, 1)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(statuses.isEmpty())
    }

    @Test fun retiredHandlerRejectsTunnelBeforeReadingOrOpeningIt() {
        val old = run(1)
        run(2)
        val stream = object : BlockingDuplexByteStream {
            override fun send(data: ByteArray) { fail("stale stream must not be written") }
            override fun recv(maxBytes: Int, timeoutMillis: Long): ByteArray? = error("stale stream must not be read")
            override fun close() { fail("Rejected stream remains owned by the caller") }
        }
        assertEquals(false, runType.getDeclaredMethod("startWirelessTunnelControl", BlockingDuplexByteStream::class.java)
            .apply { isAccessible = true }.invoke(old, stream))
    }

    @Test fun retiredListenerDropsCallbacksAndCannotReactivateAnOldSession() {
        val old = run(1)
        val watchdog = FirstTcpWatchdog(AirPlayListenerIdentity(1), { _, _ -> {} }, {})
        val listener = runType.getDeclaredMethod("wirelessSessionListener",
            Int::class.javaPrimitiveType, FirstTcpWatchdog::class.java)
            .apply { isAccessible = true }.invoke(old, 1, watchdog) as AirPlaySessionListener
        assertTrue(listener.wantsTrace)
        assertTrue(listener.debugLogsEnabled)
        run(2)
        listenerEvents.clear()
        val session = AirPlaySession(java.net.Socket(),
            AirPlayConfig("test", "test", "", "1", AirPlayDisplayConfig(800, 480)),
            AirPlayIdentity.generate(), PairingStore(), null,
            object : AirPlaySessionListener {}, object : AirPlayMediaHandler {})
        try {
            listener.onSessionConnecting(session)
            listener.onSessionActive(session)
            listener.onCommand(session, "disableBluetooth", emptyMap())
            listener.onVideoFrameRendered(session)
            listener.onCornerMask(session, byteArrayOf(1), 1)
            listener.onTransportError("old transport closed")
            listener.onDebugLog("old debug log")
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(controller.activeAirPlaySession())
            assertNull(controller.activeIphoneCornerMask())
            assertTrue(statuses.isEmpty())
            assertTrue(listenerEvents.isEmpty())
            assertFalse(listener.wantsTrace)
            assertFalse(listener.debugLogsEnabled)
        } finally { session.close() }
    }

    @Test fun failureDropsQueuedProgressAndPreventsLateTunnelReadinessInTheSameGeneration() {
        val run = run(1)
        runType.getDeclaredMethod("onStatus", CarPlayStatus::class.java, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(run, CarPlayStatus.ConnectingBluetooth, 1)
        controller.javaClass.getDeclaredMethod("fail", Throwable::class.java, Int::class.javaObjectType)
            .apply { isAccessible = true }.invoke(controller, java.io.IOException("radio lost"), 1)
        runType.getDeclaredMethod("onWirelessTunnelReady", Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(run, 1)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, statuses.size)
        assertTrue(statuses.single() is CarPlayStatus.Failed)
        assertFalse((field(run, "state") as WirelessRunState).addressFamilyReachable)
        assertEquals(WirelessRunState.Lifecycle.RETIRED, (field(run, "state") as WirelessRunState).lifecycle)
    }

    @Test fun closedRunCannotPublishProgressOrReactivateItsTunnel() {
        val run = run(1)
        closeRun(run)
        runType.getDeclaredMethod("onStatus", CarPlayStatus::class.java, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(run, CarPlayStatus.RunningWireless, 1)
        runType.getDeclaredMethod("onWirelessTunnelReady", Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(run, 1)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(statuses.isEmpty())
        assertFalse((field(run, "state") as WirelessRunState).addressFamilyReachable)
        assertEquals(WirelessRunState.Lifecycle.CLOSED, (field(run, "state") as WirelessRunState).lifecycle)
    }

    @Test fun prerequisiteFailuresBeforeTheFirstRunStillReportOnlyOnce() {
        val fail = controller.javaClass.getDeclaredMethod("fail", Throwable::class.java, Int::class.javaObjectType)
            .apply { isAccessible = true }
        fail.invoke(controller, java.io.IOException("MFi unavailable"), 0)
        fail.invoke(controller, java.io.IOException("late cleanup failure"), 0)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("MFi unavailable", (statuses.single() as CarPlayStatus.Failed).message)
    }

    @Test fun vpnDisconnectAfterRetirementStopsTheQueuedRestart() = assertVpnDisconnectDuringRestart("retired")
    @Test fun vpnDisconnectDuringCloseStopsTheQueuedRestart() = assertVpnDisconnectDuringRestart("closing")
    @Test fun vpnDisconnectAfterCloseStopsTheQueuedRestart() = assertVpnDisconnectDuringRestart("closed")

    private fun assertVpnDisconnectDuringRestart(lifecycle: String) {
        val connection = field(controller, "serviceConnection") as android.content.ServiceConnection
        val old = run(1)
        val state = field(old, "state") as WirelessRunState
        runType.getDeclaredMethod("retire").apply { isAccessible = true }.invoke(old)
        val restartGeneration = lifecycle().beginWireless()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var cleanup: FutureTask<Unit>? = null
        if (lifecycle == "closing") {
            field(old, "hotspot", hotspot { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) })
            cleanup = background { closeRun(old) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
        } else if (lifecycle == "closed") closeRun(old)
        try {
            connection.onServiceDisconnected(android.content.ComponentName("test", "VPN"))
            connection.onServiceDisconnected(android.content.ComponentName("test", "VPN"))
            controller.javaClass.getDeclaredMethod("startWireless", Int::class.javaObjectType)
                .apply { isAccessible = true }.invoke(controller, restartGeneration)
            shadowOf(Looper.getMainLooper()).idle()

            assertSame("A controller failure must stop the queued restart", old, field(controller, "wirelessRun"))
            assertEquals("CarPlay VPN service disconnected", (statuses.single() as CarPlayStatus.Failed).message)
        } finally { release.countDown(); cleanup?.get(5, TimeUnit.SECONDS) }
    }

    @Test fun vpnDisconnectAfterAnAlreadyReportedFailureDoesNotReportAgain() {
        val run = run(1)
        controller.javaClass.getDeclaredMethod("fail", Throwable::class.java, Int::class.javaObjectType)
            .apply { isAccessible = true }.invoke(controller, java.io.IOException("radio lost"), 1)
        closeRun(run)
        (field(controller, "serviceConnection") as android.content.ServiceConnection)
            .onServiceDisconnected(android.content.ComponentName("test", "VPN"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("radio lost", (statuses.single() as CarPlayStatus.Failed).message)
    }

    @Test fun reconnectMfiRetiresTheLiveWirelessRunBeforeDiscoveryCompletes() {
        val executor = field(controller, "executor") as java.util.concurrent.ExecutorService
        val release = java.util.concurrent.CountDownLatch(1)
        // Hold the single worker: retirement must not depend on MFi discovery succeeding or failing.
        executor.execute { release.await(5, java.util.concurrent.TimeUnit.SECONDS) }
        val old = run(1)
        val state = field(old, "state") as WirelessRunState
        try {
            controller.reconnectMfi()
            assertEquals(WirelessRunState.Lifecycle.RETIRED, state.lifecycle)
            assertFalse(state.failedOnce)
            runType.getDeclaredMethod("onStatus", CarPlayStatus::class.java, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(old, CarPlayStatus.WirelessActive, 1)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(statuses.none { it is CarPlayStatus.WirelessActive })
            assertTrue(statuses.any { it is CarPlayStatus.DiscoveringMfi })
        } finally { release.countDown() }
    }

    @Test fun addedPhonePermitsFamilyRecoveryRegardlessOfDiagnosticWording() = assertBonjourRecovery(
        CarPlayBonjourEvent.Discovery(CarPlayBonjourEvent.Discovery.Stage.ADDED),
        CarPlayBonjourDiscoverySnapshot(1, 0),
    )

    @Test fun resolvedPhonePermitsFamilyRecoveryWithoutAnAddedNotification() = assertBonjourRecovery(
        CarPlayBonjourEvent.Resolved(CarPlayBonjourEndpoint("phone", "192.168.49.2", 7000, null)),
        CarPlayBonjourDiscoverySnapshot(0, 1),
    )

    @Test fun noPhoneDoesNotPermitFamilyRecoveryEvenWhenDiagnosticsClaimOtherwise() = assertBonjourRecovery(
        CarPlayBonjourEvent.Discovery(CarPlayBonjourEvent.Discovery.Stage.NO_MATCHING_ADDRESS),
        CarPlayBonjourDiscoverySnapshot(0, 0),
    )

    private fun assertBonjourRecovery(event: CarPlayBonjourEvent, expected: CarPlayBonjourDiscoverySnapshot) {
        val run = run(1)
        val state = field(run, "state") as WirelessRunState
        val shouldFlip = runType.getDeclaredMethod("shouldFlipAddressFamily").apply { isAccessible = true }
        assertEquals(false, shouldFlip.invoke(run))
        val bonjour = CarPlayBonjour(RuntimeEnvironment.getApplication(),
            AirPlayConfig("test", "test", "", "1", AirPlayDisplayConfig(800, 480)),
            AirPlayIdentity(ByteArray(32), ByteArray(32), "test"))
        field(run, "bonjour", bonjour)
        val initial = bonjour.discoverySnapshot()
        assertEquals(CarPlayBonjourDiscoverySnapshot(0, 0), initial)
        CarPlayBonjour::class.java.getDeclaredMethod("emit", CarPlayBonjourEvent::class.java)
            .apply { isAccessible = true }.invoke(bonjour, event)
        assertEquals(expected, bonjour.discoverySnapshot())
        assertEquals("The snapshot is an immutable value", CarPlayBonjourDiscoverySnapshot(0, 0), initial)
        val diagnostic = Shadow.extract<RecoveryBonjourDiagnosticShadow>(bonjour)
        for (reachable in listOf(false, true)) {
            if (reachable) state.markAddressFamilyReachable()
            for (text in listOf("bonjourAdded=99 bonjourResolved=99", "发现手机的诊断格式已更换", "",
                "bonjourAdded=0 bonjourResolved=0")) {
                diagnostic.text = text
                assertEquals(text, bonjour.diagnosticSnapshot())
                val reads = diagnostic.reads
                assertEquals(expected.sawPhone && reachable, shouldFlip.invoke(run))
                assertEquals("Recovery must not read diagnostic text", reads, diagnostic.reads)
            }
        }
        runType.getDeclaredMethod("retire").apply { isAccessible = true }.invoke(run)
        assertEquals("Discovery in a retired run cannot authorize recovery", false, shouldFlip.invoke(run))
    }

    private fun run(generation: Int): Any {
        field(controller, "wirelessRun")?.let {
            runType.getDeclaredMethod("retire").apply { isAccessible = true }.invoke(it)
        }
        assertEquals(generation, lifecycle().beginWireless())
        val run = runType.getDeclaredConstructor(CarPlayController::class.java, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.newInstance(controller, generation)
        field(controller, "wirelessRun", run)
        return run
    }

    private fun lifecycle(): ControllerLifecycleCore = field(controller, "lifecycle") as ControllerLifecycleCore

    private fun closeRun(run: Any) = runType.getDeclaredMethod(
        "closeWirelessStack", CarPlayVpnService::class.java, Int::class.javaObjectType,
    ).apply { isAccessible = true }.invoke(run, null, null)

    private fun field(owner: Any, name: String): Any? =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)

    private fun field(owner: Any, name: String, value: Any) =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(owner, value)

    private fun hotspot(onClose: () -> Unit) = object : WirelessHotspotManager {
        override fun start(timeoutMillis: Long): WirelessHotspotInfo = error("not started by this test")
        override fun close() = onClose()
    }
}

/** Changes only human-readable output; discovery counters and callbacks remain real. */
@Implements(CarPlayBonjour::class, isInAndroidSdk = false)
class RecoveryBonjourDiagnosticShadow {
    var text = ""
    var reads = 0
    @Implementation fun diagnosticSnapshot(): String { reads++; return text }
}
