package run.jianyun.coplay

import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import run.jianyun.coplay.network.WirelessStartupFailure
import run.jianyun.coplay.orchestration.CarPlayStatus
import run.jianyun.coplay.transport.ConnectionFailureCause
import run.jianyun.coplay.network.WirelessHotspotMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-w1920dp-h1080dp-land-mdpi", shadows = [CarHotspotOffConnectTest.HotspotState::class])
@LooperMode(LooperMode.Mode.PAUSED)
class HomeLastConnectionProblemTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val opened = mutableListOf<ActivityController<CoPlayActivity>>()
    private var previouslyPaused = false

    @Before fun setUp() {
        previouslyPaused = ShadowChoreographer.isPaused()
        ShadowChoreographer.setPaused(true)
        clearSettings()
        CarPlayBackgroundSession.clear()
        CarHotspotOffConnectTest.HotspotState.on = true
        AirPlayPersistence.saveWirelessHotspotMode(context, WirelessHotspotMode.MANUAL)
        AirPlayPersistence.saveManualHotspotSsid(context, "Car 5G")
        AirPlayPersistence.saveManualHotspotPassphrase(context, "12345678")
    }

    @After fun tearDown() {
        try {
            opened.asReversed().forEach { it.pause().stop().destroy() }
        } finally {
            ShadowChoreographer.setPaused(previouslyPaused)
            AppAppearanceRuntime.resetForTest()
            CarPlayBackgroundSession.clear()
            CarHotspotOffConnectTest.HotspotState.on = true
            clearSettings()
        }
    }

    private fun clearSettings() {
        for (name in listOf("coplay_settings", "coplay_diagnostics")) {
            context.getSharedPreferences(name, 0).edit().clear().commit()
        }
    }

    private fun fail(cause: ConnectionFailureCause) = LastConnectionProblem.follow(context,
        CarPlayStatus.Failed("failed", startupFailure = WirelessStartupFailure.HOTSPOT_CONFIGURATION, knownCause = cause))

    private fun openHome(): CoPlayActivity = Robolectric.buildActivity(CoPlayActivity::class.java,
        Intent(context, CoPlayActivity::class.java).putExtra("page", "home")).setup().also { opened += it }.get()

    private fun shown(screen: CoPlayActivity): List<String> =
        descendants(screen.window.decorView).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun reportLines(): List<String> = java.util.concurrent.CompletableFuture.supplyAsync {
        diagnosticReportText(context, setupReady = true)
    }.get().lines()

    private val time = "[^()（）]*\\d{1,2}:\\d{2}[^()（）]*"

    @Test @Config(qualifiers = "zh-rTW-w1920dp-h1080dp-land-mdpi") fun homeSaysItInTraditionalChinese() {
        fail(ConnectionFailureCause.CHOSEN_IPHONE_NOT_PAIRED)
        val shown = shown(openHome())
        val line = Regex("上次連線嘗試（$time）：在 CoPlay 選擇的 iPhone 已不再與車機配對")
        assertEquals(shown.toString(), 1, shown.count(line::matches))
    }

    @Test fun homeShowsTheLastFailureOnlyWhileDisconnectedAndUntilCleared() {
        val home = openHome()
        val line = Regex("Last connection attempt \\($time\\): The iPhone chosen in CoPlay is no longer paired with the car")
        fun checkProblem(expected: Boolean) {
            home.refreshStatus()
            val messages = shown(home).filter { it.startsWith("Last connection attempt") }
            assertEquals(messages.toString(), if (expected) 1 else 0, messages.size)
            if (expected) assertTrue(messages.toString(), line.matches(messages.single()))
        }

        checkProblem(false)
        fail(ConnectionFailureCause.CHOSEN_IPHONE_NOT_PAIRED)
        checkProblem(true)
        CarPlayBackgroundSession.active = true
        checkProblem(false)
        CarPlayBackgroundSession.active = false
        checkProblem(true)
        LastConnectionProblem.clear(context)
        checkProblem(false)
    }

    @Test fun withTheCarHotspotOffHomeKeepsItsOneHotspotWarning() {
        run.jianyun.coplay.network.CarHotspotSettings.setEnabled(context, false)
        CarHotspotOffConnectTest.HotspotState.on = false
        fail(ConnectionFailureCause.CAR_HOTSPOT_OFF)
        val home = openHome()
        val shown = shown(home)
        assertTrue(shown.toString(), home.getString(R.string.msg_car_hotspot_off, "Car 5G") in shown)
        assertTrue(shown.toString(), shown.none { it.startsWith("Last connection attempt") })
    }

    @Test @Config(qualifiers = "zh-rTW-w1920dp-h1080dp-land-mdpi") fun theReportSaysTheLastProblemInEnglishOnItsSecondLine() {
        fail(ConnectionFailureCause.CAR_HOTSPOT_OFF)
        val lines = reportLines()
        assertTrue(lines[0], lines[0].startsWith("CoPlay ") && lines[0].endsWith(" · private beta diagnostic report"))
        assertTrue(lines[1], lines[1].matches(Regex(
            """Last problem: Car hotspot is off \(cause:CAR_HOTSPOT_OFF\) at \d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d{3}Z""")))
        assertTrue(lines[2], lines[2].startsWith("Report createdAt="))
        assertTrue(lines[3], lines[3].startsWith("Android "))
        LastConnectionProblem.clear(context)
        assertEquals("Last problem: none recorded", reportLines()[1])
    }
}
