package run.jianyun.coplay

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.time.Duration
import run.jianyun.coplay.host.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [29], qualifiers = "en-w1920dp-h1080dp-land-mdpi")
class HomeLayoutTest {
    @Test fun currentHeadUnitKeepsWirelessAndUsbVisible() {
        val previousChoreographerPaused = ShadowChoreographer.isPaused()
        val previousFrameDelay = ShadowChoreographer.getFrameDelay()
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        var controller: ActivityController<CoPlayActivity>? = null
        try {
            val owner = Robolectric.buildActivity(CoPlayActivity::class.java)
            controller = owner
            val activity = owner.setup().get()
            // Allow the attached window to process its initial traversals, without draining animations.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
            val root = activity.window.decorView
            root.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 1920, 1080)
            val labels = descendants(root).filterIsInstance<TextView>().toList()
            for (id in listOf(R.string.connect_phone, R.string.connect_with_usb, R.string.car_home)) {
                val label = labels.single { it.text == activity.getString(id) }
                val bounds = android.graphics.Rect()
                assertTrue("${label.text} has no visible area (size=${label.width}x${label.height}, " +
                    "isShown=${label.isShown}, attached=${label.isAttachedToWindow})",
                    label.getGlobalVisibleRect(bounds))
                assertTrue(bounds.left >= 0 && bounds.top >= 0 && bounds.right <= 1920 && bounds.bottom <= 1080)
            }
            assertTrue(labels.none { it.text == activity.getString(R.string.a_familiar_drive) })
        } finally {
            try {
                controller?.pause()?.stop()?.destroy()
            } finally {
                ShadowChoreographer.setFrameDelay(previousFrameDelay)
                ShadowChoreographer.setPaused(previousChoreographerPaused)
            }
        }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }
}
