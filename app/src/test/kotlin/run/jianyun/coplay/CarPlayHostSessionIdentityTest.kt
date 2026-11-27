package run.jianyun.coplay

import android.os.Handler
import android.os.Looper
import run.jianyun.coplay.airplay.AirPlaySession
import run.jianyun.coplay.airplay.AirPlaySessionListener
import run.jianyun.coplay.bluetooth.CarBluetoothProfileGuard
import run.jianyun.coplay.media.AndroidMediaSink
import run.jianyun.coplay.media.CarPlayNowPlaying
import run.jianyun.coplay.orchestration.CarPlayController
import run.jianyun.coplay.orchestration.HostFailureState
import java.util.concurrent.ExecutorService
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
@Config(sdk = [28])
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

    @Test fun destroyedOwnerIgnoresOldCallbacksAndBackgroundListenerPerformsEndCleanup() {
        ReflectionHelpers.callInstanceMethod<Void>(host, "onDestroy")
        ReflectionHelpers.setField(host, "mDestroyed", true)
        assertTrue(host.isDestroyed)
        val revision = bluetoothRevision()
        listener.onSessionEnded(session)
        loop.idle()
        assertEquals(revision, bluetoothRevision())
        assertSame(session, mediaSession())
        assertFalse(CarPlayBackgroundSession.isOwner(host))
        val detached = org.mockito.Mockito.mockingDetails(controller).invocations
            .last { it.method.name == "attachUi" }.arguments[0] as AirPlaySessionListener
        detached.onSessionEnded(session)
        loop.idle()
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
