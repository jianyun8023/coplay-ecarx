package run.jianyun.coplay.settings

import android.content.Context
import run.jianyun.coplay.CoPlayPalette

class SettingsTheme private constructor(
    val isOverlay: Boolean,
    val textPrimary: Int,
    val textSecondary: Int,
    val accent: Int,
    val accentTrack: Int,
    val trackOff: Int,
    val ripple: Int,
    val focusRing: Int,
) {

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    companion object {
        internal fun card(palette: CoPlayPalette) = SettingsTheme(
            isOverlay = false,
            textPrimary = palette.primaryText,
            textSecondary = palette.secondaryText,
            accent = palette.accent,
            accentTrack = palette.accentTrack,
            trackOff = palette.trackOff,
            ripple = palette.ripple,
            focusRing = palette.focusRing,
        )

        internal fun overlay(palette: CoPlayPalette) = SettingsTheme(
            isOverlay = true,
            textPrimary = palette.overlayPrimaryText,
            textSecondary = palette.overlaySecondaryText,
            accent = palette.overlayAccent,
            accentTrack = palette.overlayAccentTrack,
            trackOff = palette.overlayTrackOff,
            ripple = palette.ripple,
            focusRing = palette.focusRing,
        )
    }
}
