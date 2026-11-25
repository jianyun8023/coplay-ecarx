package run.jianyun.coplay

import android.graphics.Color
import androidx.core.graphics.ColorUtils

/**
 * Semantic colors for CoPlay-owned chrome.
 *
 * Values come from the CoPlay automotive HMI design kit (v1.0.0, `tokens/design-tokens.json`):
 * a deep navy dark theme with a cyan primary, and a cool mist light theme with a blue primary.
 * The kit's names are mapped onto the existing field names so every call site keeps compiling;
 * fields added by the kit (surface gradients, panel, border, subtle, accentEnd, blue, shadow)
 * are appended rather than renamed.
 */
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
    /** Gradient start of the page canvas (kit `backgroundTop`). */
    val backgroundTop: Int,
    /** Gradient start of a card (kit `surfaceTop`); the card fades to [surface] below. */
    val surfaceTop: Int,
    /** Secondary panel / metric-tile fill (kit `panel`). */
    val panel: Int,
    /** Gradient start of a metric tile (kit `panelTop`); the tile fades to [panel] below. */
    val panelTop: Int,
    /** Card and control boundary (kit `border`). */
    val border: Int,
    /** Tertiary text for captions and notes (kit `subtle`). */
    val subtle: Int,
    /** End color of the primary action gradient (kit `primaryEnd`). */
    val accentEnd: Int,
    /** Secondary information color for source tags and ranges (kit `blue`). */
    val blue: Int,
    /** Elevation shadow base color (kit `shadow`). */
    val shadow: Int,
) {
    // Stronger semantic foregrounds and control edges for the large-text surfaces.
    val automotiveSecondaryText: Int get() = secondaryText

    /** Control edge kept at >= 3:1 against the card fill; [border] alone is a hairline only. */
    val automotiveOutline: Int
        get() = ColorUtils.blendARGB(border, primaryText, if (systemBarIconsAreDark) 0.5f else 0.35f)

    val automotiveDanger: Int get() = danger
    val automotiveDangerSurface: Int get() = dangerSoft

    companion object {
        fun of(night: Boolean): CoPlayPalette = if (night) DARK else LIGHT

        val DARK = CoPlayPalette(
            background = 0xFF081321.toInt(),
            surface = 0xFF12243A.toInt(),
            button = 0xFF1A3048.toInt(),
            outline = 0xFF314A63.toInt(),
            railSelected = 0xFF203850.toInt(),
            railSelectedOutline = 0xFF3B5877.toInt(),
            primaryText = 0xFFF3F7FC.toInt(),
            secondaryText = 0xFFB0C0D2.toInt(),
            accent = 0xFF16D7C6.toInt(),
            onAccent = 0xFF062629.toInt(),
            accentTrack = 0xFF0E8E84.toInt(),
            trackOff = 0xFF24384C.toInt(),
            warning = 0xFFF3B34F.toInt(),
            success = 0xFF20D58B.toInt(),
            danger = 0xFFFF7B86.toInt(),
            ripple = ColorUtils.setAlphaComponent(0xFF5578A6.toInt(), 0x33),
            focusRing = 0xFF8BEDE4.toInt(),
            systemBar = 0xFF081321.toInt(),
            systemBarIconsAreDark = false,
            overlayBackground = 0xFF0D1B2B.toInt(),
            overlayPrimaryText = 0xFFF3F7FC.toInt(),
            overlaySecondaryText = 0xFFB0C0D2.toInt(),
            overlayAccent = 0xFF16D7C6.toInt(),
            overlayOnAccent = 0xFF062629.toInt(),
            overlayAccentTrack = 0xFF0E8E84.toInt(),
            overlayTrackOff = 0xFF24384C.toInt(),
            overlayDanger = 0xFFFF7B86.toInt(),
            railSurface = 0xFF0D1B2B.toInt(),
            surfaceElevated = 0xFF182B43.toInt(),
            track = 0xFF0F1D2E.toInt(),
            divider = 0xFF1E3048.toInt(),
            segmentedActive = 0xFF1A3048.toInt(),
            segmentedActiveOutline = 0xFF3B5877.toInt(),
            accentSoft = 0xFF0F4A4C.toInt(),
            warningSoft = 0xFF47341C.toInt(),
            successSoft = 0xFF123D34.toInt(),
            dangerSoft = 0xFF49242D.toInt(),
            backgroundTop = 0xFF0D1B2B.toInt(),
            surfaceTop = 0xFF182B43.toInt(),
            panel = 0xFF1A3048.toInt(),
            panelTop = 0xFF1F3350.toInt(),
            border = 0xFF314A63.toInt(),
            subtle = 0xFF8FA4BA.toInt(),
            accentEnd = 0xFF0EB8AA.toInt(),
            blue = 0xFF43A7F7.toInt(),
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
