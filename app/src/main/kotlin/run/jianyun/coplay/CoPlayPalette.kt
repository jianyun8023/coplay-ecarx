package run.jianyun.coplay

import android.graphics.Color
import androidx.core.graphics.ColorUtils

internal data class CoPlayPalette(
    val background: Int,
    val surface: Int,
    val button: Int,
    val outline: Int,
    val railSelected: Int,
    val railSelectedOutline: Int,
    val primaryText: Int,
    val secondaryText: Int,
    val accent: Int,
    val onAccent: Int,
    val accentTrack: Int,
    val trackOff: Int,
    val warning: Int,
    val success: Int,
    val danger: Int,
    val ripple: Int,
    val focusRing: Int,
    val systemBar: Int,
    val systemBarIconsAreDark: Boolean,
    val overlayBackground: Int,
    val overlayPrimaryText: Int,
    val overlaySecondaryText: Int,
    val overlayAccent: Int,
    val overlayOnAccent: Int,
    val overlayAccentTrack: Int,
    val overlayTrackOff: Int,
    val overlayDanger: Int,
    val railSurface: Int,
    val surfaceElevated: Int,
    val track: Int,
    val divider: Int,
    val segmentedActive: Int,
    val segmentedActiveOutline: Int,
    val accentSoft: Int,
    val warningSoft: Int,
    val successSoft: Int,
    val dangerSoft: Int,
    val backgroundTop: Int,
    val surfaceTop: Int,
    val panel: Int,
    val panelTop: Int,
    val border: Int,
    val subtle: Int,
    val accentEnd: Int,
    val blue: Int,
    val shadow: Int,
) {
    val automotiveSecondaryText: Int get() = secondaryText

    val automotiveOutline: Int
        get() = ColorUtils.blendARGB(border, primaryText, if (systemBarIconsAreDark) 0.5f else 0.35f)

    val automotiveDanger: Int get() = danger
    val automotiveDangerSurface: Int get() = dangerSoft

    companion object {
        fun of(night: Boolean): CoPlayPalette = if (night) DARK else LIGHT

        private const val darkBackground = 0xFF0D0E11.toInt()
        private const val darkHeader = 0xFF101115.toInt()
        private const val darkSurface = 0xFF17181C.toInt()
        private const val darkSurfaceTop = 0xFF212226.toInt()
        private const val darkButton = 0xFF292A2E.toInt()
        private const val darkBorder = 0xFF303136.toInt()
        private const val darkText = 0xFFF8F9FA.toInt()
        private const val darkSecondaryText = 0xFFA1A2A6.toInt()
        private const val darkAccent = 0xFFE0BF8E.toInt()
        private const val darkOnAccent = 0xFF100B06.toInt()
        private const val darkAccentSoft = 0xFF3A3228.toInt()
        private const val darkDanger = 0xFFCE9290.toInt()

        val DARK = CoPlayPalette(
            background = darkBackground,
            surface = darkSurface,
            button = darkButton,
            outline = darkBorder,
            railSelected = darkAccentSoft,
            railSelectedOutline = darkAccent,
            primaryText = darkText,
            secondaryText = darkSecondaryText,
            accent = darkAccent,
            onAccent = darkOnAccent,
            accentTrack = darkAccent,
            trackOff = 0xFF3B3C40.toInt(),
            warning = 0xFFE8BE7A.toInt(),
            success = 0xFF8AF35A.toInt(),
            danger = darkDanger,
            ripple = 0x22F8F9FA,
            focusRing = darkAccent,
            systemBar = 0xFF081321.toInt(),
            systemBarIconsAreDark = false,
            overlayBackground = darkSurface,
            overlayPrimaryText = darkText,
            overlaySecondaryText = darkSecondaryText,
            overlayAccent = darkAccent,
            overlayOnAccent = darkOnAccent,
            overlayAccentTrack = darkAccent,
            overlayTrackOff = darkBorder,
            overlayDanger = darkDanger,
            railSurface = darkHeader,
            surfaceElevated = darkSurfaceTop,
            track = darkHeader,
            divider = darkBorder,
            segmentedActive = darkAccentSoft,
            segmentedActiveOutline = darkAccent,
            accentSoft = darkAccentSoft,
            warningSoft = 0xFF3B3023.toInt(),
            successSoft = 0xFF23332A.toInt(),
            dangerSoft = 0xFF352629.toInt(),
            backgroundTop = darkHeader,
            surfaceTop = darkSurfaceTop,
            panel = 0xFF1C1D21.toInt(),
            panelTop = 0xFF2C2D31.toInt(),
            border = darkBorder,
            subtle = darkSecondaryText,
            accentEnd = 0xFFC09F70.toInt(),
            blue = darkAccent,
            shadow = Color.BLACK,
        )

        val LIGHT = CoPlayPalette(
            background = 0xFFEAF1F9.toInt(),
            surface = 0xFFF8FBFF.toInt(),
            button = 0xFFE4EDF7.toInt(),
            outline = 0xFFD4E0ED.toInt(),
            railSelected = Color.WHITE,
            railSelectedOutline = 0xFFB9CCE0.toInt(),
            primaryText = 0xFF17283B.toInt(),
            secondaryText = 0xFF52677F.toInt(),
            accent = 0xFF0068C9.toInt(),
            onAccent = Color.WHITE,
            accentTrack = 0xFF0068C9.toInt(),
            trackOff = 0xFFDCE6F2.toInt(),
            warning = 0xFF8A4E00.toInt(),
            warningSoft = 0xFFFFF0D9.toInt(),
            success = 0xFF007A4F.toInt(),
            danger = 0xFFB82E43.toInt(),
            ripple = ColorUtils.setAlphaComponent(0xFF7E9FBE.toInt(), 0x2E),
            focusRing = 0xFF005FB8.toInt(),
            systemBar = 0xFFEAF1F9.toInt(),
            systemBarIconsAreDark = true,
            overlayBackground = 0xFFF1F6FC.toInt(),
            overlayPrimaryText = 0xFF17283B.toInt(),
            overlaySecondaryText = 0xFF52677F.toInt(),
            overlayAccent = 0xFF0068C9.toInt(),
            overlayOnAccent = Color.WHITE,
            overlayAccentTrack = 0xFF0068C9.toInt(),
            overlayTrackOff = 0xFFDCE6F2.toInt(),
            overlayDanger = 0xFFB82E43.toInt(),
            railSurface = 0xFFF1F6FC.toInt(),
            surfaceElevated = Color.WHITE,
            track = 0xFFE3ECF6.toInt(),
            divider = 0xFFD8E3EF.toInt(),
            segmentedActive = Color.WHITE,
            segmentedActiveOutline = 0xFFB9CCE0.toInt(),
            accentSoft = 0xFFDCEBFA.toInt(),
            successSoft = 0xFFDDF4E9.toInt(),
            dangerSoft = 0xFFFBE5E9.toInt(),
            backgroundTop = 0xFFF1F6FC.toInt(),
            surfaceTop = Color.WHITE,
            panel = 0xFFEEF4FB.toInt(),
            panelTop = Color.WHITE,
            border = 0xFFD4E0ED.toInt(),
            subtle = 0xFF72859A.toInt(),
            accentEnd = 0xFF005FB8.toInt(),
            blue = 0xFF0068C9.toInt(),
            shadow = 0xFF6B85A3.toInt(),
        )
    }
}
