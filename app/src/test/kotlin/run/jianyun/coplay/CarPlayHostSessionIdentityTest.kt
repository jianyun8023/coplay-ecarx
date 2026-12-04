package run.jianyun.coplay

import android.os.Handler
import android.os.Looper
import run.jianyun.coplay.airplay.AirPlayConfig
import run.jianyun.coplay.airplay.AirPlayDisplayConfig
import run.jianyun.coplay.airplay.AirPlayIdentity
import run.jianyun.coplay.airplay.AirPlayMediaHandler
import run.jianyun.coplay.airplay.AirPlaySession
import run.jianyun.coplay.airplay.AirPlaySessionListener
import run.jianyun.coplay.airplay.PairingStore
import run.jianyun.coplay.bluetooth.CarBluetoothProfileGuard
import run.jianyun.coplay.media.AndroidMediaSink
import run.jianyun.coplay.media.CarPlayNowPlaying
import run.jianyun.coplay.orchestration.CarPlayController
import run.jianyun.coplay.orchestration.CarPlayRuntimeConfig
import run.jianyun.coplay.orchestration.CarPlayStatus
import run.jianyun.coplay.orchestration.CarPlayTransport
import run.jianyun.coplay.orchestration.HostFailureState
import run.jianyun.coplay.orchestration.MfiTarget
import run.jianyun.coplay.transport.Iap2IdentificationConfig
import java.util.concurrent.ExecutorService
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.util.concurrent.PausedExecutorService
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter.from

@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
class CarPlayHostSessionIdentityTest {
    private lateinit var host: CarPlayHostActivity
    private lateinit var controller: CarPlayController
    private lateinit var sink: AndroidMediaSink
    private lateinit var session: AirPlaySession
    private lateinit var listener: AirPlaySessionListener
    private lateinit var pending: Runnable
    private var played = 0
    private val loop get() = shadowOf(Looper.getMainLooper())
    private val display = CarPlaySessionDisplay(800, 480, 0, true, true, 800, 480)

    @Before fun setup() {
        CarPlayBackgroundSession.clear()
        host = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        controller = mock(CarPlayController::class.java)
        sink = mock(AndroidMediaSink::class.java)
        session = mock(AirPlaySession::class.java)
        `when`(controller.nowPlayingSnapshot()).thenReturn(CarPlayNowPlaying())
        `when`(controller.awaitClosed(anyLong())).thenReturn(true)
        `when`(sink.awaitVideoReleased(anyLong())).thenReturn(true)
        `when`(sink.diagnosticReport()).thenReturn("test sink")
        set("controller", controller)
        set("sink", sink)
        set("activeAirPlaySession", session)
        set("menuOpen", true)
        store(controller, host)
        CarPlayBackgroundSession.active = true
        ReflectionHelpers.setField(CarPlayMediaSession, "controller", controller)
        ReflectionHelpers.setField(CarPlayMediaSession, "activePhoneSession", session)
        listener = ReflectionHelpers.callInstanceMethod(host, "createSessionListener", from(Int::class.javaPrimitiveType, 0))
        pending = Runnable { played++ }
        set("pendingPlay", pending)
        ReflectionHelpers.getField<Handler>(host, "mainHandler").postDelayed(pending, 1_000)
    }

    @After fun cleanup() {
        ReflectionHelpers.getField<Handler>(host, "mainHandler").removeCallbacksAndMessages(null)
        for (name in listOf("teardownExecutor", "airPlayCommandExecutor"))
            ReflectionHelpers.getField<ExecutorService>(host, name).shutdownNow()
        ReflectionHelpers.setField(CarPlayMediaSession, "activePhoneSession", null)
        ReflectionHelpers.setField(CarPlayMediaSession, "controller", null)
        CarPlayBackgroundSession.clear()
    }

    @Test fun staleGenerationWithNoActiveSessionCannotTouchSharedEffects() {
        set("restartGeneration", 1)
        set("activeAirPlaySession", null)
        assertRejected()
    }

    @Test fun staleGenerationWithSameSessionCannotTouchSharedEffects() {
        set("restartGeneration", 1)
        assertRejected()
    }

    @Test fun replacementControllerWithSameGenerationCannotReceiveOldEnd() {
        val replacement = mock(CarPlayController::class.java)
        set("controller", replacement)
        store(replacement, host)
        assertRejected()
    }

    @Test fun aDifferentActiveSessionRejectsOldEnd() {
        set("activeAirPlaySession", mock(AirPlaySession::class.java))
        assertRejected()
    }

    @Test fun queuedEndRechecksOwnerAfterSameControllerAdoption() {
        val revision = bluetoothRevision()
        Thread { listener.onSessionEnded(session) }.apply { start(); join() }
        val newOwner = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        val newHandler = ReflectionHelpers.getField<Handler>(newOwner, "mainHandler")
        var newPlayed = 0
        val newPending = Runnable { newPlayed++ }
        try {
            `when`(controller.activeAirPlaySession()).thenReturn(session)
            assertTrue(ReflectionHelpers.callInstanceMethod<Boolean>(newOwner, "adoptBackgroundSession"))
            ReflectionHelpers.setField(newOwner, "pendingPlay", newPending)
            newHandler.postDelayed(newPending, 1_000)
            loop.idle()
            assertEquals(revision, bluetoothRevision())
            assertTrue(CarPlayBackgroundSession.isOwner(newOwner, controller))
            assertSame(session, mediaSession())
            assertSame(pending, ReflectionHelpers.getField<Runnable>(host, "pendingPlay"))
            assertSame(newPending, ReflectionHelpers.getField<Runnable>(newOwner, "pendingPlay"))
            loop.idleFor(1, TimeUnit.SECONDS)
            assertEquals(1, played)
            assertEquals(1, newPlayed)
        } finally {
            newHandler.removeCallbacksAndMessages(null)
            for (name in listOf("teardownExecutor", "airPlayCommandExecutor"))
                ReflectionHelpers.getField<ExecutorService>(newOwner, name).shutdownNow()
        }
    }

    @Test fun terminalFailureStillRestoresBluetoothAndReleasesMediaAndPendingPlay() {
        ReflectionHelpers.getField<HostFailureState>(host, "failureState").stop()
        val revision = bluetoothRevision()
        listener.onSessionEnded(session)
        loop.idle()
        assertEquals(revision + 1, bluetoothRevision())
        assertNull(mediaSession())
        assertNull(ReflectionHelpers.getField<Runnable?>(host, "pendingPlay"))
        loop.idleFor(1, TimeUnit.SECONDS)
        assertEquals(0, played)
        assertTrue(CarPlayBackgroundSession.active)
    }

    @Test fun singleEndQueuedBeforeDestroyReconnectsThroughTheNewHost() =
        assertEndThroughAdoption(detachFirst = false)

    @Test fun singleEndQueuedWhileDetachedReconnectsThroughTheNewHost() =
        assertEndThroughAdoption(detachFirst = true)

    @Test fun queuedEndDoesNotDisconnectAReplacementPhoneOnTheSameController() =
        assertEndThroughAdoption(detachFirst = true, nextPhone = mock(AirPlaySession::class.java))

    @Test fun singleEndStopsTheDetachedSessionWithoutAdoptingItsTearingDownResources() = withRealWirelessController {
        endFromWorker()
        destroyHost()
        val newHost = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        var adopted: Boolean? = null
        Handler(Looper.getMainLooper()).post { adopted = adopt(newHost) }
        try {
            loop.idle()
            assertEquals(false, adopted)
            assertFalse(CarPlayBackgroundSession.active)
            assertFalse(CarPlayBackgroundSession.callPopupReady)
            assertNull(CarPlayBackgroundSession.snapshot())
            assertNull(mediaSession())
            assertNull(ReflectionHelpers.getField<Runnable?>(host, "pendingPlay"))
            var completed = false
            CarPlayBackgroundSession.stop { completed = true }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (!completed && System.nanoTime() < deadline) {
                loop.idle()
                Thread.sleep(5)
            }
            assertTrue(completed)
            verify(sink, times(1)).close()
        } finally {
            releaseTestHost(newHost)
        }
    }

    @Test fun shutdownRestoresBluetoothAndRetiresResourcesWithoutCancellingPendingPlay() {
        ReflectionHelpers.getField<ExecutorService>(host, "teardownExecutor").shutdownNow()
        val teardown = PausedExecutorService()
        set("teardownExecutor", teardown)
        val revision = bluetoothRevision()
        ReflectionHelpers.callInstanceMethod<Void>(host, "shutdown", from(Boolean::class.javaPrimitiveType, false),
            from(String::class.java, "test"), from(kotlin.jvm.functions.Function0::class.java, {}))
        assertEquals(revision + 1, bluetoothRevision())
        assertNull(mediaSession())
        assertSame(pending, ReflectionHelpers.getField<Runnable>(host, "pendingPlay"))
        val replacement = mock(CarPlayController::class.java)
        store(replacement, Any())
        listener.onSessionEnded(session)
        assertEquals(revision + 1, bluetoothRevision())
        teardown.runAll()
        verify(controller).close()
        verify(sink).close()
        assertSame(replacement, CarPlayBackgroundSession.snapshot()!!.controller)
        loop.idleFor(1, TimeUnit.SECONDS)
        assertEquals(1, played)
    }

    @Test fun restartCleansOldEffectsAndRetiresResourcesWithoutUsingLateEnd() {
        ReflectionHelpers.getField<ExecutorService>(host, "teardownExecutor").shutdownNow()
        val teardown = PausedExecutorService()
        set("teardownExecutor", teardown)
        set("menuOpen", false)
        set("activeDisplaySize", CarPlayHostActivity.DisplaySize(800, 480))
        val revision = bluetoothRevision()
        ReflectionHelpers.callInstanceMethod<Void>(host, "restartCarPlay", from(String::class.java, "test"))
        assertEquals(revision + 1, bluetoothRevision())
        assertNull(mediaSession())
        assertNull(ReflectionHelpers.getField<Runnable?>(host, "pendingPlay"))
        listener.onSessionEnded(session)
        assertEquals(revision + 1, bluetoothRevision())
        teardown.runAll()
        verify(controller).close()
        verify(sink).close()
    }

    private fun assertEndThroughAdoption(detachFirst: Boolean, nextPhone: AirPlaySession? = null) = withRealWirelessController {
        if (detachFirst) destroyHost()
        endFromWorker()
        if (!detachFirst) destroyHost()
        val newHost = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        ReflectionHelpers.setField(newHost, "wirelessEnabled", true)
        ReflectionHelpers.setField(controller, "activeSession", nextPhone)
        try {
            assertTrue(adopt(newHost))
            loop.idle()
            assertFalse(CarPlayBackgroundSession.isOwner(host))
            assertTrue(CarPlayBackgroundSession.isOwner(newHost, controller))
            assertSame(nextPhone, controller.activeAirPlaySession())
            assertSame(nextPhone, mediaSession())
            assertEquals(nextPhone != null, CarPlayBackgroundSession.active)
            assertEquals(nextPhone != null, CarPlayBackgroundSession.callPopupReady)
            assertEquals(nextPhone == null, ReflectionHelpers.getField<Boolean>(newHost, "reconnectScheduled"))
            assertFalse(ReflectionHelpers.getField<Boolean>(host, "reconnectScheduled"))
            assertNull(ReflectionHelpers.getField<Runnable?>(host, "pendingPlay"))
            if (nextPhone == null) {
                ReflectionHelpers.getField<ExecutorService>(newHost, "teardownExecutor").shutdownNow()
                ReflectionHelpers.setField(newHost, "teardownExecutor", PausedExecutorService())
                ReflectionHelpers.getField<Runnable>(newHost, "pendingReconnect").run()
                assertTrue(ReflectionHelpers.getField<Boolean>(newHost, "handshakeResetInProgress"))
                assertNull(CarPlayBackgroundSession.snapshot())
            }
        } finally {
            releaseTestHost(newHost)
        }
    }

    private fun withRealWirelessController(check: () -> Unit) {
        controller = CarPlayController(host.applicationContext,
            CarPlayRuntimeConfig(mfiTarget = MfiTarget.LOCAL, transport = CarPlayTransport.WIRELESS, manualHotspotSsid = "Test car", manualHotspotPassphrase = "test-password",
                identification = Iap2IdentificationConfig(name = "test", modelIdentifier = "test", manufacturer = "test",
                    serialNumber = "test", firmwareVersion = "1", hardwareVersion = "1", carPlayUsbInterfaceNumber = 3)),
            AirPlayConfig("test", "test", "", "1", AirPlayDisplayConfig(800, 480)),
            AirPlayIdentity.generate(), PairingStore(), object : AirPlaySessionListener {}, object : AirPlayMediaHandler {}, {})
        set("controller", controller)
        listener = ReflectionHelpers.callInstanceMethod(host, "createSessionListener", from(Int::class.javaPrimitiveType, 0))
        controller.attachUi(listener) {}
        ReflectionHelpers.setField(controller, "lastReportedStatus", CarPlayStatus.RunningWireless)
        ReflectionHelpers.setField(controller, "activeSession", session)
        CarPlayMediaSession.attach(host, controller)
        CarPlayMediaSession.onSessionActive(controller, session)
        store(controller, host)
        CarPlayBackgroundSession.callPopupReady = true
        try {
            assertSame(session, mediaSession())
            check()
        } finally {
            CarPlayMediaSession.detach(controller)
            controller.close()
            assertTrue(controller.awaitClosed(2_000))
            loop.idle()
        }
    }

    private fun endFromWorker() {
        val producer = ReflectionHelpers.getField<AirPlaySessionListener>(controller, "sessionListener")
        val readClosed = FutureTask { producer.onSessionEnded(session) }
        Thread(readClosed).start()
        readClosed.get(2, TimeUnit.SECONDS)
        assertNull(controller.activeAirPlaySession())
    }

    private fun destroyHost() {
        ReflectionHelpers.callInstanceMethod<Void>(host, "onDestroy")
        ReflectionHelpers.setField(host, "mDestroyed", true)
        assertTrue(host.isDestroyed)
    }

    private fun adopt(candidate: CarPlayHostActivity): Boolean =
        ReflectionHelpers.callInstanceMethod(candidate, "adoptBackgroundSession")

    private fun releaseTestHost(candidate: CarPlayHostActivity) {
        ReflectionHelpers.getField<Handler>(candidate, "mainHandler").removeCallbacksAndMessages(null)
        for (name in listOf("preparationExecutor", "teardownExecutor", "airPlayCommandExecutor"))
            ReflectionHelpers.getField<ExecutorService>(candidate, name).shutdownNow()
    }

    private fun assertRejected() {
        val revision = bluetoothRevision()
        listener.onSessionEnded(session)
        loop.idle()
        assertEquals(revision, bluetoothRevision())
        assertSame(session, mediaSession())
        assertSame(pending, ReflectionHelpers.getField<Runnable>(host, "pendingPlay"))
        loop.idleFor(1, TimeUnit.SECONDS)
        assertEquals(1, played)
    }

    private fun store(current: CarPlayController, owner: Any) =
        CarPlayBackgroundSession.store(current, sink, 800, 480, owner, display) { it() }
    private fun set(name: String, value: Any?) = ReflectionHelpers.setField(host, name, value)
    private fun bluetoothRevision(): Long = ReflectionHelpers.getField(CarBluetoothProfileGuard, "ownershipRevision")
    private fun mediaSession(): AirPlaySession? = ReflectionHelpers.getField(CarPlayMediaSession, "activePhoneSession")
}
