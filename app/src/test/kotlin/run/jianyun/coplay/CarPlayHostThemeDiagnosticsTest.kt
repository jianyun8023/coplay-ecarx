package run.jianyun.coplay

import android.content.res.Configuration
import android.os.Looper
import run.jianyun.coplay.airplay.AirPlaySession
import run.jianyun.coplay.orchestration.CarPlayController
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "night")
class CarPlayHostThemeDiagnosticsTest {
    private object NoLight : CarPlayNightModeController.LightSource {
        override val available = false
        override fun start(onLux: (Float) -> Unit) = false
        override fun stop() = Unit
    }

    private object NoTimer : CarPlayNightModeController.Scheduler {
        override fun postDelayed(task: Runnable, delayMillis: Long) = Unit
        override fun remove(task: Runnable) = Unit
    }

    @get:Rule val folder = TemporaryFolder()
    private lateinit var activity: CarPlayHostActivity
    private lateinit var logFile: File
    private lateinit var sync: CarPlayNightSync

    @Before fun setUp() {
        sync = CarPlayNightSync(RuntimeEnvironment.getApplication(), Executor(Runnable::run)) {
            CarPlayNightSync.Sources(NoLight, NoTimer, null, null)
        }
        CarPlayNightSync.installForTest(sync)
        activity = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        logFile = folder.newFile("coplay.log")
        setField("sessionLog", SessionLogFile(logFile))
        setField("lastConfiguration", configuration(Configuration.UI_MODE_NIGHT_YES))
        sync.attachLog(activity) { line ->
            activity.javaClass.getDeclaredMethod("appendLog", String::class.java)
                .apply { isAccessible = true }.invoke(activity, line)
        }
        sync.reloadSettings()
    }

    @After fun tearDown() {
        CarPlayNightSync.installForTest(null)
        AppAppearanceRuntime.resetForTest()
        (getField("teardownExecutor") as ExecutorService).shutdownNow()
        (getField("sessionLog") as SessionLogFile).close()
    }

    @Test fun undefinedSignalKeepsThePreviousModeAndIsRecordedWithoutASend() {
        refresh(Configuration.UI_MODE_TYPE_CAR, ThemeModeDiagnostics.Source.POLL)

        assertEquals(true, sync.night)
        assertTrue(savedLog().contains("reported=undefined applied=dark sessionActive=false"))
        assertTrue(!savedLog().contains("THEME_DIAGNOSTIC send"))
    }

    @Test fun changedThemeIsSentOnceAndTheUnavailableEventChannelIsInTheSavedReport() {
        val session = connect()
        refresh(Configuration.UI_MODE_NIGHT_NO, ThemeModeDiagnostics.Source.CALLBACK)
        refresh(Configuration.UI_MODE_NIGHT_NO, ThemeModeDiagnostics.Source.POLL)

        assertEquals(false, sync.night)
        verify(session, times(1)).setNightMode(false)
        val log = savedLog()
        assertTrue(log, log.contains("source=configuration-callback"))
        assertTrue(log, log.contains("reported=light applied=light sessionActive=true"))
        assertTrue(log, log.contains("THEME_DIAGNOSTIC send source=configuration-callback applied=light commandWritten=false"))
    }

    @Test fun fixedDayIsNotOverriddenBySystemNightAndDiagnosticsKeepBothStates() {
        val session = connect()
        AirPlayPersistence.saveCarPlayNightMode(activity, CarPlayNightMode.DAY)
        sync.reloadSettings()
        refresh(Configuration.UI_MODE_NIGHT_NO, ThemeModeDiagnostics.Source.CALLBACK)
        refresh(Configuration.UI_MODE_NIGHT_YES, ThemeModeDiagnostics.Source.CALLBACK)

        assertEquals(false, sync.night)
        verify(session, times(1)).setNightMode(false)
        verify(session, times(0)).setNightMode(true)
        assertTrue(savedLog().contains("reported=dark applied=light sessionActive=true"))
    }

    private fun connect(): AirPlaySession {
        val session = mock(AirPlaySession::class.java)
        val controller = mock(CarPlayController::class.java)
        `when`(controller.activeAirPlaySession()).thenReturn(session)
        setField("activeAirPlaySession", session)
        sync.follow(controller)
        return session
    }

    private fun savedLog(): String {
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue((getField("sessionLog") as SessionLogFile).awaitIdle(2_000))
        return logFile.readText()
    }

    private fun refresh(mode: Int, source: ThemeModeDiagnostics.Source) {
        activity.javaClass.getDeclaredMethod("refreshConfiguration", Configuration::class.java, ThemeModeDiagnostics.Source::class.java)
            .apply { isAccessible = true }.invoke(activity, configuration(mode), source)
    }

    private fun configuration(mode: Int) = Configuration().apply { uiMode = mode }

    private fun getField(name: String): Any? = activity.javaClass.getDeclaredField(name)
        .apply { isAccessible = true }.get(activity)

    private fun setField(name: String, value: Any) {
        activity.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(activity, value)
    }
}
