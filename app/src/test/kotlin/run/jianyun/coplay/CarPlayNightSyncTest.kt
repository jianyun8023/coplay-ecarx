package run.jianyun.coplay

import android.app.Application
import android.os.Looper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import run.jianyun.coplay.airplay.AirPlaySession
import run.jianyun.coplay.hud.VehicleNightSource
import run.jianyun.coplay.orchestration.CarPlayController
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
class CarPlayNightSyncTest {
    private class Vehicle : VehicleNightSource {
        override val available = true
        var receiver: ((Boolean) -> Unit)? = null
        var starts = 0
        override fun start(onNight: (Boolean) -> Unit): Boolean {
            starts++
            receiver = onNight
            return true
        }
        override fun stop() { receiver = null }
        fun emit(night: Boolean) { receiver?.invoke(night) }
    }

    private object NoLight : CarPlayNightModeController.LightSource {
        override val available = false
        override fun start(onLux: (Float) -> Unit) = false
        override fun stop() = Unit
    }

    private object NoTimer : CarPlayNightModeController.Scheduler {
        override fun postDelayed(task: Runnable, delayMillis: Long) = Unit
        override fun remove(task: Runnable) = Unit
    }

    private object Noon : NightTimeSource {
        override fun snapshot() = NightTimeSnapshot(12 * 60, 60_000L)
    }

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val vehicle = Vehicle()
    private val log = mutableListOf<String>()
    private val host = Any()
    private lateinit var sync: CarPlayNightSync

    @Before fun setUp() {
        AirPlayPersistence.saveCarPlayNightMode(app, CarPlayNightMode.VEHICLE)
        sync = CarPlayNightSync(app, Executor(Runnable::run)) { CarPlayNightSync.Sources(NoLight, NoTimer, vehicle, null, Noon) }
        sync.attachLog(host) { log += it }
        CarPlayNightSync.installForTest(sync)
    }

    @After fun tearDown() {
        CarPlayNightSync.installForTest(null)
        AppAppearanceRuntime.resetForTest()
    }

    @Test fun aVehicleChangeReachesTheIphoneAfterTheHostGoesToTheBackground() {
        val (controller, session) = connected()
        sync.hold(host)
        sync.follow(controller)
        sync.release(host)

        vehicle.emit(true)
        idle()

        verify(session).setNightMode(true)
        assertTrue(log.toString(), log.contains("CarPlay switched to night mode setting=vehicle reason=vehicle"))
        assertTrue(log.toString(), log.contains("THEME_DIAGNOSTIC send source=carplay-mode applied=dark commandWritten=false"))
        assertEquals(true, AppAppearanceRuntime.hostNight())
    }

    @Test fun theLastReleaseStopsTheVehicleSourceAndClearsTheSharedAppearance() {
        val (controller, session) = connected()
        sync.follow(controller)
        assertEquals(false, AppAppearanceRuntime.hostNight())

        sync.unfollow(controller)
        vehicle.emit(true)
        idle()

        assertNull(vehicle.receiver)
        assertNull(AppAppearanceRuntime.hostNight())
        assertFalse(sync.night)
        verify(session, never()).setNightMode(true)
    }

    @Test fun anActiveSessionReceivesTheCurrentValue() {
        val controller = mock(CarPlayController::class.java)
        sync.follow(controller)
        vehicle.emit(true)
        val session = mock(AirPlaySession::class.java)

        sync.sessionActive(session)
        idle()

        verify(session).setNightMode(true)
        assertTrue(log.toString(), log.contains("THEME_DIAGNOSTIC send source=session-active applied=dark commandWritten=false"))
    }

    @Test fun aSettingSavedWhileOnlyTheSessionHoldsTheSyncReachesTheIphone() {
        val (controller, session) = connected()
        sync.follow(controller)

        AirPlayPersistence.saveCarPlayNightMode(app, CarPlayNightMode.NIGHT)
        idle()

        verify(session, times(1)).setNightMode(true)
        assertTrue(log.toString(), log.contains("Night mode settings applied setting=night"))
        assertTrue(log.toString(), log.contains("CarPlay switched to night mode setting=night reason=fixed"))
    }

    @Test fun replacingTheFollowedSessionKeepsListeningAndSendsOnlyToTheNewSession() {
        val (first, firstSession) = connected()
        val (second, secondSession) = connected()
        sync.follow(first)
        sync.follow(second)
        sync.unfollow(first)

        vehicle.emit(true)
        idle()

        assertEquals(1, vehicle.starts)
        verify(firstSession, never()).setNightMode(true)
        verify(secondSession).setNightMode(true)
    }

    @Test fun observersHearChangesUntilTheyStop() {
        val seen = mutableListOf<Boolean>()
        val stop = sync.observe { seen += it }
        sync.hold(host)
        vehicle.emit(true)
        stop()
        vehicle.emit(false)

        assertEquals(listOf(true), seen)
    }

    @Test fun theSharedInstanceFollowsTheApplication() {
        assertTrue(CarPlayNightSync.of(app) === sync)
        CarPlayNightSync.installForTest(null)
        val created = CarPlayNightSync.of(app)
        assertTrue(created !== sync)
        assertTrue(CarPlayNightSync.of(app) === created)
    }

    private fun connected(): Pair<CarPlayController, AirPlaySession> {
        val controller = mock(CarPlayController::class.java)
        val session = mock(AirPlaySession::class.java)
        `when`(controller.activeAirPlaySession()).thenReturn(session)
        return controller to session
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
}
