package run.jianyun.coplay

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import run.jianyun.coplay.airplay.AirPlaySession
import run.jianyun.coplay.airplay.AirPlaySessionListener
import run.jianyun.coplay.media.AndroidMediaSink
import run.jianyun.coplay.media.CarPlayNowPlaying
import run.jianyun.coplay.media.LiveVideoCounters
import run.jianyun.coplay.orchestration.CarPlayController
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter.from
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 30])
@LooperMode(LooperMode.Mode.PAUSED)
class CarPlayProjectionRevealTest {
    private lateinit var host: CarPlayHostActivity
    private lateinit var controller: CarPlayController
    private lateinit var sink: AndroidMediaSink
    private lateinit var session: AirPlaySession
    private lateinit var listener: AirPlaySessionListener
    private lateinit var content: View

    @Before fun setup() {
        CarPlayBackgroundSession.clear()
        host = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        content = ReflectionHelpers.callInstanceMethod(host, "buildContentView")
        controller = mock(CarPlayController::class.java)
        sink = mock(AndroidMediaSink::class.java)
        session = mock(AirPlaySession::class.java)
        `when`(controller.nowPlayingSnapshot()).thenReturn(CarPlayNowPlaying())
        `when`(controller.activeAirPlaySession()).thenReturn(session)
        ReflectionHelpers.setField(host, "controller", controller)
        ReflectionHelpers.setField(host, "sink", sink)
        ReflectionHelpers.setField(host, "activeAirPlaySession", session)
        CarPlayBackgroundSession.store(controller, sink, 1280, 720, host,
            CarPlaySessionDisplay(1280, 720, 0, false, false, 1280, 720)) { it() }
        listener = ReflectionHelpers.callInstanceMethod(host, "createSessionListener", from(Int::class.javaPrimitiveType, 0))
        openHost()
    }

    @After fun cleanup() {
        ReflectionHelpers.getField<AtomicBoolean>(host, "shuttingDown").set(true)
        ReflectionHelpers.getField<Handler>(host, "mainHandler").removeCallbacksAndMessages(null)
        for (name in listOf("preparationExecutor", "teardownExecutor", "airPlayCommandExecutor"))
            ReflectionHelpers.getField<ExecutorService>(host, name).shutdownNow()
        CarPlayMediaSession.detach(controller)
        CarPlayScreen.destroyed(host)
        CarPlayBackgroundSession.clear()
    }

    @Test fun waitingKeepsTheVideoViewVisibleButTheWindowTransparentAndNoninteractive() {
        assertHidden()
        assertEquals(View.VISIBLE, content.visibility)
        assertEquals(View.VISIBLE, ReflectionHelpers.getField<View>(host, "videoView").visibility)
        assertEquals(0, host.window.attributes.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    }

    @Test fun streamSetupAndConnectingSessionDoNotRevealTheWindow() {
        ReflectionHelpers.callInstanceMethod<Void>(host, "onScreenStreamStateChanged",
            from(Int::class.javaPrimitiveType, 0), from(Int::class.javaPrimitiveType, 110),
            from(Boolean::class.javaPrimitiveType, true))
        listener.onSessionConnecting(session)
        assertHidden()
    }

    @Test fun onlyTheCurrentSessionsFirstRenderedFrameRevealsTheWindow() {
        listener.onVideoFrameRendered(mock(AirPlaySession::class.java))
        shadowOf(Looper.getMainLooper()).idle()
        assertHidden()
        listener.onVideoFrameRendered(session)
        shadowOf(Looper.getMainLooper()).idle()
        assertShown()
        assertEquals(View.GONE, ReflectionHelpers.getField<View>(host, "connectionPanel").visibility)
    }

    @Test fun anOldGenerationCannotRevealTheWindow() {
        ReflectionHelpers.setField(host, "restartGeneration", 1)
        listener.onVideoFrameRendered(session)
        shadowOf(Looper.getMainLooper()).idle()
        assertHidden()
    }

    @Test fun anotherOwnerOrShutdownCannotRevealTheWindow() {
        CarPlayBackgroundSession.store(controller, sink, 1280, 720, Any(),
            CarPlaySessionDisplay(1280, 720, 0, false, false, 1280, 720)) { it() }
        listener.onVideoFrameRendered(session)
        shadowOf(Looper.getMainLooper()).idle()
        assertHidden()
        ReflectionHelpers.getField<AtomicBoolean>(host, "shuttingDown").set(true)
        listener.onVideoFrameRendered(session)
        shadowOf(Looper.getMainLooper()).idle()
        assertHidden()
    }

    @Test fun openingAnAlreadyRenderedSessionDoesNotWaitForASecondFirstFrameCallback() {
        `when`(sink.liveVideoCounters()).thenReturn(LiveVideoCounters(1, 1, 0, 0))
        openHost()
        assertShown()
    }

    @Test fun adoptingAnAlreadyRenderedSessionDoesNotWaitForASecondFirstFrameCallback() {
        `when`(sink.liveVideoCounters()).thenReturn(LiveVideoCounters(1, 1, 0, 0))
        assertTrue(ReflectionHelpers.callInstanceMethod(host, "adoptBackgroundSession"))
        assertShown()
    }

    @Test fun anEndedSessionsCountersCannotRevealAReconnectingHost() {
        `when`(sink.liveVideoCounters()).thenReturn(LiveVideoCounters(1, 1, 0, 0))
        ReflectionHelpers.setField(host, "activeAirPlaySession", null)
        openHost()
        assertHidden()
    }

    @Test fun unrelatedIntentsDoNotUncoverTheWaitingPage() {
        openHost(Intent())
        assertHidden()
    }

    @Test fun homeCanReadThePendingStageAndInvokeTheExistingRetryAction() {
        val stage = ReflectionHelpers.getField<TextView>(host, "stageStatusView")
        stage.text = "Connection failed"
        assertEquals(stage.text, host.pendingConnectionStage)
        val retry = ReflectionHelpers.getField<View>(host, "startupRetryButton")
        var retries = 0
        retry.setOnClickListener { retries++ }
        assertFalse(host.canRetryPendingConnection)
        retry.visibility = View.VISIBLE
        assertTrue(host.canRetryPendingConnection)
        host.retryPendingConnection()
        assertEquals(1, retries)
        assertHidden()
        val wifi = ReflectionHelpers.getField<View>(host, "wifiRecoveryButton")
        var resets = 0
        wifi.setOnClickListener { resets++ }
        wifi.visibility = View.VISIBLE
        host.retryPendingConnection()
        assertEquals(1, resets)
        assertEquals(1, retries)
    }

    private fun openHost(intent: Intent = CarPlayScreen.intent(host, waitForFirstFrame = true)) =
        ReflectionHelpers.callInstanceMethod<Void>(host, "onNewIntent", from(Intent::class.java, intent))

    private fun assertHidden() {
        assertTrue(host.waitingForFirstFrame)
        assertEquals(0f, host.window.attributes.alpha)
        assertEquals(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            host.window.attributes.flags and (WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE))
    }

    private fun assertShown() {
        assertFalse(host.waitingForFirstFrame)
        assertEquals(1f, host.window.attributes.alpha)
        assertEquals(0, host.window.attributes.flags and
            (WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE))
        assertNull(host.pendingConnectionStage)
    }
}
