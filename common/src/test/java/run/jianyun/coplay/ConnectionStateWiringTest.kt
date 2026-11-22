// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay

import android.content.Intent
import android.os.Looper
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
import run.jianyun.coplay.connection.ConnectionPhase
import java.time.Duration

/**
 * Activity-level wiring proof for the P5 explicit connection lifecycle: the pure [ConnectionStateMachine]
 * is actually driven by the real Activity (render observes the runtime session flags; connect/hotspot
 * begin the attempt). Starts on the settings page so setup() never renders the animated home page.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "en-w1920dp-h1080dp-land-mdpi", manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class ConnectionStateWiringTest {
    private lateinit var controller: org.robolectric.android.controller.ActivityController<CoPlayActivity>
    private lateinit var activity: CoPlayActivity

    @Before fun setUp() {
        CarPlayBackgroundSession.active = false
        controller = Robolectric.buildActivity(
            CoPlayActivity::class.java,
            Intent(RuntimeEnvironment.getApplication(), CoPlayActivity::class.java).putExtra("page", "settings"),
        )
        activity = controller.get()
        activity.setTheme(android.R.style.Theme_Material_NoActionBar)
        controller.setup()
        // Source-only unit builds have no CarPlay auth assets; keep observe() from recording a setup failure.
        ReflectionHelpers.setField(activity, "setupError", null)
        activity.connectionMachine.reset() // clear any Failed(SETUP_ERROR) recorded during onCreate
        activity.render()
    }

    @After fun tearDown() {
        CarPlayBackgroundSession.active = false
        runCatching { controller.pause().stop().destroy() }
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
}
