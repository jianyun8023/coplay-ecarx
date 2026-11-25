// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay

import android.content.Intent
import android.os.Looper
import android.os.Handler
import android.view.View
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter.from
import run.jianyun.coplay.connection.ConnectionPhase
import java.time.Duration
import java.util.concurrent.ExecutorService

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "en-w1920dp-h1080dp-land-mdpi", manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class ConnectionStateWiringTest {
    private lateinit var controller: org.robolectric.android.controller.ActivityController<CoPlayActivity>
    private lateinit var activity: CoPlayActivity
    private var pendingHost: CarPlayHostActivity? = null

    @Before fun setUp() {
        CarPlayBackgroundSession.active = false
        controller = Robolectric.buildActivity(
            CoPlayActivity::class.java,
            Intent(RuntimeEnvironment.getApplication(), CoPlayActivity::class.java).putExtra("page", "settings"),
        )
        activity = controller.get()
        activity.setTheme(android.R.style.Theme_Material_NoActionBar)
        controller.setup()
        ReflectionHelpers.setField(activity, "setupError", null)
        activity.connectionMachine.reset()
        activity.render()
    }

    @After fun tearDown() {
        CarPlayBackgroundSession.active = false
        runCatching { controller.pause().stop().destroy() }
        pendingHost?.let { host ->
            CarPlayScreen.destroyed(host)
            ReflectionHelpers.getField<Handler>(host, "mainHandler").removeCallbacksAndMessages(null)
            for (name in listOf("preparationExecutor", "teardownExecutor", "airPlayCommandExecutor"))
                ReflectionHelpers.getField<ExecutorService>(host, name).shutdownNow()
        }
    }

    @Test fun startsIdle() {
        assertEquals(ConnectionPhase.Idle, activity.connectionMachine.phase)
    }

    @Test fun renderObservesLiveSessionAsConnected() {
        CarPlayBackgroundSession.active = true
        activity.render()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        assertEquals(ConnectionPhase.Connected, activity.connectionMachine.phase)
    }

    @Test fun renderObservesRequestedProjectionAsWaiting() {
        ReflectionHelpers.setField(activity, "projectionRequested", true)
        activity.render()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        assertEquals(ConnectionPhase.Waiting, activity.connectionMachine.phase)
    }

    @Test fun beginThenWaitingAreBusyAndCancellable() {
        val machine = activity.connectionMachine
        machine.begin()
        assertEquals(ConnectionPhase.Preparing, machine.phase)
        assertTrue(machine.isBusy)
        machine.waiting()
        assertEquals(ConnectionPhase.Waiting, machine.phase)
        machine.cancel()
        assertEquals(ConnectionPhase.Cancelled, machine.phase)
        assertEquals(false, machine.isBusy)
    }

    @Test fun projectionFromTheStartingPageRendersHomeBeforeLaunchingTheHiddenHost() {
        activity.page = "carplay-starting"
        activity.render()
        activity.openProjection()
        val intent = shadowOf(activity).nextStartedActivity
        assertEquals(CarPlayHostActivity::class.java.name, intent.component!!.className)
        assertTrue(intent.getBooleanExtra(CarPlayScreen.WAIT_FOR_FIRST_FRAME, false))
        assertEquals("home", activity.page)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        val home = requireNotNull(activity.homeState.screen)
        assertTrue(home.isAttachedToWindow)
        assertTrue(home.isShown)
        assertEquals("home", activity.settingsState.renderedPage)
    }

    @Test fun homeShowsPendingProgressAndRoutesRetryWithoutOpeningTheWaitingPage() {
        activity.page = "home"
        activity.render()
        val host = pendingHost()
        val stage = ReflectionHelpers.getField<TextView>(host, "stageStatusView")
        stage.text = "Waiting for the first frame"
        activity.refreshStatus()
        assertEquals(stage.text, activity.homeState.homeConnectionHint!!.text)
        assertEquals(false, activity.sessionState.connectButton!!.isEnabled)
        val retry = ReflectionHelpers.getField<View>(host, "startupRetryButton")
        var retries = 0
        retry.setOnClickListener { retries++ }
        retry.visibility = View.VISIBLE
        activity.refreshStatus()
        assertTrue(activity.sessionState.connectButton!!.isEnabled)
        activity.sessionState.connectButton!!.performClick()
        assertEquals(1, retries)
        assertTrue(host.waitingForFirstFrame)
    }

    @Test fun visibleHomeKeepsPollingDuringConnectionAndStopsAfterTheReveal() {
        activity.page = "home"
        activity.render()
        val host = pendingHost()
        controller.pause()
        val stage = ReflectionHelpers.getField<TextView>(host, "stageStatusView")
        stage.text = "Connecting on the home page"
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(stage.text, activity.homeState.homeConnectionHint!!.text)
        assertTrue(ReflectionHelpers.getField(activity, "homeHostStarted"))
        ReflectionHelpers.callInstanceMethod<Void>(host, "onNewIntent", from(Intent::class.java, CarPlayScreen.intent(host)))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(false, ReflectionHelpers.getField<Boolean>(activity, "homeHostStarted"))
        controller.resume()
        assertTrue(ReflectionHelpers.getField(activity, "homeHostStarted"))
    }

    private fun pendingHost(): CarPlayHostActivity {
        val host = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        pendingHost = host
        ReflectionHelpers.callInstanceMethod<View>(host, "buildContentView")
        ReflectionHelpers.callInstanceMethod<Void>(host, "onNewIntent",
            from(Intent::class.java, CarPlayScreen.intent(host, waitForFirstFrame = true)))
        CarPlayScreen.opened(host)
        return host
    }
}
