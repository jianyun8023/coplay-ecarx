package run.jianyun.coplay.settings

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import run.jianyun.coplay.CoPlayPalette
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class SettingsWidgetsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val card = SettingsTheme.card(CoPlayPalette.DARK)
    private val overlay = SettingsTheme.overlay(CoPlayPalette.DARK)

    @Test fun constructingAndChangingASwitchDoesNotSaveTheInitialValue() {
        for (theme in listOf(card, overlay)) {
            val saved = mutableListOf<Boolean>()
            val row = SettingsWidgets.createSwitchRow(context, "Title", "Details", true, theme,
                onChanged = saved::add)
            assertTrue(saved.isEmpty())
            row.switch.isChecked = false
            row.switch.isChecked = false
            assertEquals(listOf(false), saved)
        }
    }

    @Test fun switchesUseTheLargeTrackAndMarkTheDisabledState() {
        for (theme in listOf(card, overlay)) {
            val switch = SettingsWidgets.createSwitchRow(context, "Title", "Details", false, theme, onChanged = {}).switch
            switch.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            assertTrue(switch.measuredWidth >= theme.dp(context, 60))
            assertTrue(switch.measuredHeight >= theme.dp(context, 34))
            val enabledOff = switch.trackTintList!!.getColorForState(intArrayOf(android.R.attr.state_enabled), 0)
            val disabled = switch.trackTintList!!.getColorForState(intArrayOf(), 0)
            assertEquals(theme.trackOff, enabledOff)
            assertNotEquals(enabledOff, disabled)
        }
    }

    @Test fun cardDescriptionsKeepMultilineSpacingAndTheirAccessibleTitle() {
        val row = SettingsWidgets.createSwitchRow(context, "Title", "First line\nSecond line", false,
            card, onChanged = {})
        val texts = views(row.rowView).filterIsInstance<TextView>().filter { it !== row.switch }.toList()
        assertEquals(listOf("Title", "First line\nSecond line"), texts.map { it.text.toString() })
        assertTrue(texts.all { it.lineSpacingExtra == card.dp(context, 3).toFloat() })
        assertEquals("Title", row.switch.contentDescription)
    }

    @Test fun lightCardUsesTheResolvedSemanticPalette() {
        val theme = SettingsTheme.card(CoPlayPalette.LIGHT)
        val row = SettingsWidgets.createSwitchRow(context, "Title", "Details", false,
            theme, onChanged = {})
        val texts = views(row.rowView).filterIsInstance<TextView>().filter { it !== row.switch }.toList()
        assertEquals(CoPlayPalette.LIGHT.primaryText, texts[0].currentTextColor)
        assertEquals(CoPlayPalette.LIGHT.secondaryText, texts[1].currentTextColor)
        assertEquals(CoPlayPalette.LIGHT.trackOff, row.switch.trackTintList!!.getColorForState(intArrayOf(android.R.attr.state_enabled), 0))
        assertEquals(
            CoPlayPalette.LIGHT.accent,
            row.switch.thumbTintList!!.getColorForState(intArrayOf(android.R.attr.state_enabled, android.R.attr.state_checked), 0),
        )
        assertEquals(CoPlayPalette.LIGHT.ripple, theme.ripple)
        assertEquals(CoPlayPalette.LIGHT.focusRing, theme.focusRing)
    }

    @Test fun lightOverlayUsesSemanticTextAndControlColors() {
        val theme = SettingsTheme.overlay(CoPlayPalette.LIGHT)
        val row = SettingsWidgets.createSwitchRow(
            context,
            "Title",
            "Details",
            true,
            theme,
            onChanged = {},
        )
        val label = (row.rowView as ViewGroup).getChildAt(0) as TextView

        assertEquals(CoPlayPalette.LIGHT.overlaySecondaryText, label.currentTextColor)
        assertEquals(
            CoPlayPalette.LIGHT.overlayAccent,
            row.switch.thumbTintList!!.getColorForState(intArrayOf(android.R.attr.state_enabled, android.R.attr.state_checked), 0),
        )
        assertEquals(
            CoPlayPalette.LIGHT.overlayAccentTrack,
            row.switch.trackTintList!!.getColorForState(intArrayOf(android.R.attr.state_enabled, android.R.attr.state_checked), 0),
        )
        assertEquals(
            CoPlayPalette.LIGHT.overlayTrackOff,
            row.switch.trackTintList!!.getColorForState(intArrayOf(android.R.attr.state_enabled), 0),
        )
    }

    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(views(view.getChildAt(i)))
    }
}
