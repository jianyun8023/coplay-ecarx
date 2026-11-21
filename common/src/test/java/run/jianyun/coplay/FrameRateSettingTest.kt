package run.jianyun.coplay

import android.widget.Button
import android.widget.LinearLayout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "en-w1920dp-h1080dp-land-mdpi", manifest = Config.NONE)
class FrameRateSettingTest {
    private val activity = Robolectric.buildActivity(CoPlayActivity::class.java).get()

    @Test fun thirtyAndSixtyAreInlineChoices() {
        AirPlayPersistence.saveFps(activity, 60)
        val parent = LinearLayout(activity)
        CoPlayActivity::class.java.getDeclaredMethod("frameRateControl", LinearLayout::class.java)
            .apply { isAccessible = true }.invoke(activity, parent)
        val segments = parent.getChildAt(1) as LinearLayout
        val buttons = (0 until segments.childCount).map { segments.getChildAt(it) as Button }
        assertEquals(listOf("30 fps", "60 fps"), buttons.map { it.text.toString() })
        assertEquals(listOf(false, true), buttons.map { it.isSelected })
        buttons.first().performClick()
        assertEquals(30, AirPlayPersistence.loadFps(activity))
        assertEquals(listOf(true, false), buttons.map { it.isSelected })
    }
}
