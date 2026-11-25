package run.jianyun.coplay

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DevicePickerScreenshotsTest {
    @Test fun devicePickerKeepsActionsVisibleAcrossThemesLocalesAndFontScales() {
        val app = RuntimeEnvironment.getApplication()
        val oldQualifiers = RuntimeEnvironment.getQualifiers()
        val oldScale = RuntimeEnvironment.getFontScale()
        val output = File("build/reports/device-picker-ui").apply { mkdirs() }
        for (locale in listOf("zh-rCN", "zh-rTW", "en")) {
            for (appearance in listOf(AppAppearance.DARK, AppAppearance.LIGHT)) {
                for ((width, height, scale) in listOf(Triple(1920, 944, 1f), Triple(1280, 720, 1.3f))) {
                    RuntimeEnvironment.setQualifiers("$locale-w${width}dp-h${height}dp-land-mdpi")
                    RuntimeEnvironment.setFontScale(scale)
                    AirPlayPersistence.saveAppAppearance(app, appearance)
                    AppAppearanceRuntime.resetForTest()
                    val ctl = Robolectric.buildActivity(CoPlayActivity::class.java,
                        Intent(app, CoPlayActivity::class.java).putExtra("page", "settings")).setup()
                    try {
                        val activity = ctl.get()
                        val labels = listOf("Demo iPhone", "iPhone 15 Pro", "家庭 iPhone / Family iPhone")
                        val dialog = activity.showDevicePicker(labels, 1, true, {}, {}) {}
                        val root = dialog.window!!.decorView
                        repeat(2) {
                            root.measure(View.MeasureSpec.makeMeasureSpec(activity.appDialogWidth(), View.MeasureSpec.EXACTLY),
                                View.MeasureSpec.makeMeasureSpec((height * 0.88f).toInt(), View.MeasureSpec.AT_MOST))
                            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
                            if (it == 0) shadowOf(Looper.getMainLooper()).idle()
                        }
                        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                        root.draw(Canvas(bitmap))
                        File(output, "$locale-${appearance.key}-${width}x$height.png").outputStream().use {
                            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                        }
                        bitmap.recycle()
                        val action = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                        val bounds = Rect()
                        assertTrue(action.getGlobalVisibleRect(bounds))
                        assertTrue("Visible confirm target: $bounds", bounds.height() >= 64)
                        val localBounds = Rect(0, 0, action.width, action.height)
                        (root as android.view.ViewGroup).offsetDescendantRectToMyCoords(action, localBounds)
                        assertTrue("Action $localBounds outside ${root.width} x ${root.height}",
                            localBounds.top >= 0 && localBounds.bottom <= root.height)
                        assertTrue(action.layout.height <= action.height - action.totalPaddingTop - action.totalPaddingBottom)
                        assertEquals(action.text.length, action.layout.getLineEnd(action.layout.lineCount - 1))
                        assertTrue(root.height <= height)
                        assertEquals(1, dialog.listView.checkedItemPosition)
                        dialog.dismiss()
                    } finally {
                        ctl.pause().stop().destroy()
                        RuntimeEnvironment.setQualifiers(oldQualifiers)
                        RuntimeEnvironment.setFontScale(oldScale)
                    }
                }
            }
        }
    }
}
