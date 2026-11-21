package run.jianyun.coplay

import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class CoPlayPaletteTest {
    @Test fun darkPaletteUsesTheCockpitColors() {
        val palette = CoPlayPalette.DARK
        assertEquals(Color.rgb(9, 11, 14), palette.background)
        assertEquals(Color.rgb(20, 24, 31), palette.surface)
        assertEquals(Color.rgb(29, 36, 45), palette.button)
        assertEquals(Color.rgb(36, 43, 54), palette.outline)
        assertEquals(Color.rgb(25, 43, 64), palette.railSelected)
        assertEquals(Color.rgb(50, 87, 127), palette.railSelectedOutline)
        assertEquals(Color.rgb(244, 247, 250), palette.primaryText)
        assertEquals(Color.rgb(142, 155, 170), palette.secondaryText)
        assertEquals(Color.rgb(77, 163, 255), palette.accent)
        assertEquals(Color.rgb(245, 166, 35), palette.warning)
        assertEquals(Color.rgb(52, 199, 89), palette.success)
        assertEquals(Color.rgb(190, 45, 45), palette.danger)
        assertEquals(0x336F9FD9, palette.ripple)
        assertFalse(palette.systemBarIconsAreDark)
    }

    @Test fun waitingScreenDelegationKeepsItsExactLightAndDarkColors() {
        assertEquals(
            WaitingScreenColors(Color.rgb(9, 11, 14), Color.rgb(244, 247, 250), Color.rgb(142, 155, 170)),
            WaitingScreenColors.of(night = true),
        )
        assertEquals(
            WaitingScreenColors(Color.rgb(238, 241, 245), Color.rgb(20, 24, 31), Color.rgb(90, 100, 116)),
            WaitingScreenColors.of(night = false),
        )
    }

    @Test fun semanticRolesMeetTheirWcagContrastTargets() {
        for (palette in listOf(CoPlayPalette.DARK, CoPlayPalette.LIGHT)) {
            assertContrastAtLeast(palette.primaryText, palette.background, 4.5)
            assertContrastAtLeast(palette.secondaryText, palette.background, 4.5)
            assertContrastAtLeast(palette.accent, palette.background, 4.5)
            assertContrastAtLeast(palette.onAccent, palette.accent, 4.5)
            assertContrastAtLeast(palette.warning, palette.background, 4.5)
            assertContrastAtLeast(palette.success, palette.background, 4.5)
            // The legacy dark danger role is used for graphical/status emphasis, not body text.
            assertContrastAtLeast(palette.danger, palette.background, 3.0)
            assertContrastAtLeast(palette.overlayPrimaryText, palette.overlayBackground, 4.5)
            assertContrastAtLeast(palette.overlaySecondaryText, palette.overlayBackground, 4.5)
            assertContrastAtLeast(palette.overlayAccent, palette.overlayBackground, 4.5)
            assertContrastAtLeast(palette.overlayOnAccent, palette.overlayAccent, 4.5)
            assertContrastAtLeast(palette.overlayDanger, palette.overlayBackground, 3.0)
        }
        assertContrastAtLeast(CoPlayPalette.LIGHT.accentTrack, CoPlayPalette.LIGHT.trackOff, 3.0)
        assertContrastAtLeast(
            CoPlayPalette.LIGHT.overlayAccentTrack,
            CoPlayPalette.LIGHT.overlayTrackOff,
            3.0,
        )
        assertTrue(CoPlayPalette.LIGHT.systemBarIconsAreDark)
    }

    private fun assertContrastAtLeast(foreground: Int, background: Int, minimum: Double) {
        val foregroundLuminance = luminance(foreground)
        val backgroundLuminance = luminance(background)
        val ratio = (max(foregroundLuminance, backgroundLuminance) + 0.05) /
            (min(foregroundLuminance, backgroundLuminance) + 0.05)
        assertTrue("Expected contrast >= $minimum, was $ratio", ratio >= minimum)
    }

    private fun luminance(color: Int): Double {
        fun channel(value: Int): Double {
            val normalized = value / 255.0
            return if (normalized <= 0.04045) normalized / 12.92
            else ((normalized + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(Color.red(color)) +
            0.7152 * channel(Color.green(color)) +
            0.0722 * channel(Color.blue(color))
    }
}
