package run.jianyun.coplay

import android.app.AlertDialog
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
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
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-w1920dp-h1080dp-land-mdpi", manifest = Config.NONE)
class CarPlaySizeSettingsTest {
    private lateinit var activity: CoPlayActivity
    private val prefs get() = RuntimeEnvironment.getApplication()
        .getSharedPreferences("coplay_settings", Context.MODE_PRIVATE)

    @Before fun setup() {
        prefs.edit().clear().commit()
        activity = Robolectric.buildActivity(CoPlayActivity::class.java).get()
        activity.setTheme(android.R.style.Theme_Material_NoActionBar)
    }

    @Test fun savedCustomLengthOpensAtItsCurrentValueAndSlidesToTheMaximum() {
        AirPlayPersistence.saveWidthPhysicalMm(activity, 275)
        val control = sizeControl()
        assertEquals("CarPlay size · Custom · 275 mm", control.text.toString())
        control.performClick()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertEquals(listOf("Large · 250 mm", "Medium · 300 mm", "Small · 350 mm", "Custom · 275 mm"), items(dialog))
        assertEquals(3, dialog.listView.checkedItemPosition)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        val slider = lengthSlider()
        assertEquals(275, AirPlayPersistence.loadWidthPhysicalMm(activity))
        assertEquals((275 - 100) / 5, slider.progress)
        assertTrue(texts(ShadowAlertDialog.getLatestAlertDialog()).contains("275 mm"))
        drag(slider, slider.max)
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(400, AirPlayPersistence.loadWidthPhysicalMm(activity))
        assertEquals("CarPlay size · Custom · 400 mm", control.text.toString())
    }

    @Test fun choosingAPresetReplacesTheDefaultLength() {
        val control = sizeControl()
        assertEquals("CarPlay size · Medium · 300 mm", control.text.toString())
        control.performClick()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertEquals(listOf("Large · 250 mm", "Medium · 300 mm", "Small · 350 mm", "Custom…"), items(dialog))
        assertEquals(1, dialog.listView.checkedItemPosition)
        dialog.listView.performItemClick(null, 0, 0L)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(250, AirPlayPersistence.loadWidthPhysicalMm(activity))
        assertEquals("CarPlay size · Large · 250 mm", control.text.toString())
    }

    @Test fun savedPhysicalWidthsAreShownByTheSizeControl() {
        for (mm in listOf(100, 145, 230, 325, 400)) {
            prefs.edit().putInt("display_width_physical_mm", mm).commit()
            assertEquals(mm, AirPlayPersistence.loadWidthPhysicalMm(activity))
            assertTrue(sizeControl().text.toString().endsWith("$mm mm"))
            assertEquals(mm, prefs.getInt("display_width_physical_mm", -1))
        }
    }

    @Test fun customLengthCanBeAdjustedInFiveMillimetreStepsAndReplacedWithAPreset() {
        val control = sizeControl()
        control.performClick()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        dialog.listView.performItemClick(null, 3, 3L)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        val slider = lengthSlider()
        assertEquals(60, slider.max)
        assertEquals((300 - 100) / 5, slider.progress)
        assertTrue(texts(ShadowAlertDialog.getLatestAlertDialog()).contains("300 mm"))
        drag(slider, (285 - 100) / 5)
        assertTrue(texts(ShadowAlertDialog.getLatestAlertDialog()).contains("285 mm"))
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(285, AirPlayPersistence.loadWidthPhysicalMm(activity))
        assertEquals("CarPlay size · Custom · 285 mm", control.text.toString())
        control.performClick()
        val reopened = ShadowAlertDialog.getLatestAlertDialog()
        assertEquals("Custom · 285 mm", items(reopened)[3])
        assertEquals(3, reopened.listView.checkedItemPosition)
        reopened.listView.performItemClick(null, 1, 1L)
        reopened.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(300, AirPlayPersistence.loadWidthPhysicalMm(activity))
        assertEquals("CarPlay size · Medium · 300 mm", control.text.toString())
    }

    @Test fun cancellingTheLengthSliderKeepsTheSavedLength() {
        val control = sizeControl()
        control.performClick()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        dialog.listView.performItemClick(null, 3, 3L)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        drag(lengthSlider(), 0)
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(300, AirPlayPersistence.loadWidthPhysicalMm(activity))
        assertEquals("CarPlay size · Medium · 300 mm", control.text.toString())
    }

    private fun lengthSlider(): SeekBar {
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        return views(dialog.window!!.decorView).filterIsInstance<SeekBar>().single()
    }

    private fun texts(dialog: AlertDialog) = views(dialog.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }

    private fun drag(slider: SeekBar, progress: Int) {
        val listener = SeekBar::class.java.getDeclaredField("mOnSeekBarChangeListener")
            .apply { isAccessible = true }.get(slider) as SeekBar.OnSeekBarChangeListener
        slider.progress = progress
        listener.onProgressChanged(slider, progress, true)
    }

    private fun views(view: View): List<View> =
        listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()

    private fun items(dialog: AlertDialog) =
        (0 until dialog.listView.adapter.count).map { dialog.listView.adapter.getItem(it).toString() }

    private fun sizeControl(): Button {
        val parent = LinearLayout(activity)
        activity.carPlaySizeControl(parent)
        return views(parent).filterIsInstance<Button>().single { it.text.startsWith("CarPlay size") }
    }
}
