package run.jianyun.coplay

import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.hardware.usb.UsbManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class CarPlayScreenTest {
    @Test fun theSingleHostOwnsACarPlayTaskAndAcceptsUsbAttachments() {
        val app = RuntimeEnvironment.getApplication()
        val host = ComponentName(app, CarPlayHostActivity::class.java)
        val activity = app.packageManager.getActivityInfo(host, android.content.pm.PackageManager.GET_META_DATA)
        assertEquals(host, CarPlayScreen.intent(app).component)
        assertEquals("${app.packageName}.carplay", activity.taskAffinity)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TASK, activity.launchMode)
        assertTrue(activity.exported)
        assertTrue(activity.metaData.getInt(UsbManager.ACTION_USB_DEVICE_ATTACHED) != 0)
        val theme = app.resources.newTheme().apply { applyStyle(activity.theme, true) }
        val attributes = theme.obtainStyledAttributes(intArrayOf(android.R.attr.windowIsTranslucent, android.R.attr.windowDisablePreview))
        try {
            assertTrue(attributes.getBoolean(0, false))
            assertTrue(attributes.getBoolean(1, false))
        } finally {
            attributes.recycle()
        }
    }

    @Test fun destroyingAnOlderHostKeepsTheCurrentHost() {
        val earlier = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        val current = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        CarPlayScreen.opened(earlier)
        CarPlayScreen.opened(current)
        try {
            CarPlayScreen.destroyed(earlier)
            assertSame(current, CarPlayScreen.current())
        } finally {
            CarPlayScreen.destroyed(current)
        }
        assertNull(CarPlayScreen.current())
    }
}
