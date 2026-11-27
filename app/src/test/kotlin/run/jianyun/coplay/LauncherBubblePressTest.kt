package run.jianyun.coplay

import android.app.ActivityManager
import android.content.Context
import android.os.Looper
import android.os.Process
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowToast
import org.robolectric.shadows.ShadowWindowManagerImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w1920dp-h1080dp-land-mdpi")
class LauncherBubblePressTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences("coplay_settings", Context.MODE_PRIVATE)
    private val windows get() = context.getSystemService(WindowManager::class.java)

    private var time = 0L

    @Before fun showBubbleOverABackgroundApp() {
        ShadowSettings.setCanDrawOverlays(true)
        prefs.edit().clear().commit()
        AirPlayPersistence.saveLauncherBubble(context, true)
        shadowOf(context.getSystemService(ActivityManager::class.java)).setProcesses(
            listOf(ActivityManager.RunningAppProcessInfo("coplay", Process.myPid(), arrayOf(context.packageName)).apply {
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND + 1
            }),
        )
        LauncherBubble.attach(context)
        assertTrue(LauncherBubble.show())
    }

    @After fun dropBubble() {
        LauncherBubble.hide()
        ShadowSettings.setCanDrawOverlays(false)
    }

    @Test fun hidingDuringTheLongPressRemovesTheLabelWindow() {
        val view = rootView()
        press(view)
        assertEquals(2, overlayViews().size)
        LauncherBubble.hide()
        LauncherBubble.hide()
        assertTrue(overlayViews().isEmpty())
        assertFalse(LauncherBubble.shown)
    }

    @Test fun hidingDuringTheLongPressSuppressesTheLockToggleAndTheToast() {
        val view = rootView()
        press(view)
        LauncherBubble.hide()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(900))
        assertFalse(prefs.getBoolean("bubble_locked", false))
        assertNull(ShadowToast.getTextOfLatestToast())
        assertTrue(overlayViews().isEmpty())
    }

    @Test fun aHeldPressStillTogglesTheLockAndDropsTheLabel() {
        val view = rootView()
        press(view)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(900))
        assertEquals(1, overlayViews().size)
        assertTrue(prefs.getBoolean("bubble_locked", false))
        assertEquals(context.getString(R.string.settings_launcher_bubble_locked), ShadowToast.getTextOfLatestToast())
        assertTrue(LauncherBubble.shown)
    }

    @Test fun aCancelledPressDropsTheLabelWithoutTogglingTheLock() {
        val view = rootView()
        press(view)
        send(view, MotionEvent.ACTION_CANCEL)
        assertEquals(1, overlayViews().size)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(900))
        assertEquals(1, overlayViews().size)
        assertFalse(prefs.getBoolean("bubble_locked", false))
        assertNull(ShadowToast.getTextOfLatestToast())
    }

    private fun rootView(): View =
        LauncherBubble.javaClass.getDeclaredField("root").apply { isAccessible = true }.get(LauncherBubble) as View

    private fun overlayViews(): List<View> = Shadow.extract<ShadowWindowManagerImpl>(windows).getViews()

    private fun press(view: View) = send(view, MotionEvent.ACTION_DOWN)

    private fun send(view: View, action: Int) {
        val event = MotionEvent.obtain(0, time, action, 10f, 10f, 0)
        time += 16
        try {
            assertTrue(view.dispatchTouchEvent(event))
        } finally {
            event.recycle()
        }
    }
}
