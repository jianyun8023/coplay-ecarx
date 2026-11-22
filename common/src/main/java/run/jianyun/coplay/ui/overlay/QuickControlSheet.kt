package run.jianyun.coplay.ui.overlay

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.host.R
import run.jianyun.coplay.host.databinding.OverlayQuickControlSheetBinding
import run.jianyun.coplay.host.databinding.OverlayQuickControlSheetCompactBinding
import run.jianyun.coplay.host.databinding.OverlayQuickControlTileBinding
import run.jianyun.coplay.ui.components.CockpitAmbientGlowView
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens

/**
 * Lynk & Co OEM-styled 3x2 quick control overlay for active CarPlay sessions.
 * Backed by standard Android XML + ConstraintLayout + MaterialCardView + ViewBinding.
 * Preserves the [FrameLayout] root + centered panel at child 0 contract for gesture tests.
 */
internal class QuickControlSheet(
    context: Context,
    private val palette: CoPlayPalette,
    toggleNight: () -> Unit,
    picture: () -> Unit,
    settings: () -> Unit,
    openHome: () -> Unit,
    launcher: () -> Unit,
    disconnect: () -> Unit,
    close: () -> Unit,
    nightActive: Boolean = true,
    wirelessTransport: Boolean = true,
) : FrameLayout(context) {

    private data class TileSpec(
        val iconRes: Int,
        val titleRes: Int,
        val subtitle: String,
        val active: Boolean = false,
        val accentIcon: Boolean = false,
        val warmIcon: Boolean = false,
        val danger: Boolean = false,
        val showChevron: Boolean = false,
        val action: () -> Unit,
    )

    init {
        fun dp(value: Int) = CoPlayUiTokens.dp(context, value)
        val isDark = ColorUtils.calculateLuminance(palette.surface) < 0.5
        val themedContext = ContextThemeWrapper(
            context,
            if (isDark) R.style.Theme_CoPlay_Home_Dark else R.style.Theme_CoPlay_Home_Light,
        )

        setBackgroundColor(if (isDark) 0xB806080B.toInt() else 0x6E101824)
        isClickable = true
        setOnClickListener { close() }

        val wideLayout = resources.displayMetrics.widthPixels >= dp(760)
        val inflater = LayoutInflater.from(themedContext)

        val sheetCard: MaterialCardView
        val glowView: CockpitAmbientGlowView
        val logoPod: FrameLayout
        val transportBadge: LinearLayout
        val transportDot: View
        val transportText: TextView
        val closeButton: MaterialButton
        val tileBindings: List<OverlayQuickControlTileBinding>

        if (wideLayout) {
            val b = OverlayQuickControlSheetBinding.inflate(inflater, this, false)
            sheetCard = b.quickSheetCard
            glowView = b.quickSheetGlow
            logoPod = b.quickHeaderLogoPod
            transportBadge = b.quickTransportBadge
            transportDot = b.quickTransportDot
            transportText = b.quickTransportText
            closeButton = b.quickCloseButton
            tileBindings = listOf(b.quickTile0, b.quickTile1, b.quickTile2, b.quickTile3, b.quickTile4, b.quickTile5)
        } else {
            val b = OverlayQuickControlSheetCompactBinding.inflate(inflater, this, false)
            sheetCard = b.quickSheetCard
            glowView = b.quickSheetGlow
            logoPod = b.quickHeaderLogoPod
            transportBadge = b.quickTransportBadge
            transportDot = b.quickTransportDot
            transportText = b.quickTransportText
            closeButton = b.quickCloseButton
            tileBindings = listOf(b.quickTile0, b.quickTile1, b.quickTile2, b.quickTile3, b.quickTile4, b.quickTile5)
        }

        if (Build.VERSION.SDK_INT >= 28) {
            sheetCard.outlineSpotShadowColor = if (isDark) 0xDD000000.toInt() else 0x38101C2A
            sheetCard.outlineAmbientShadowColor = if (isDark) 0x88000000.toInt() else 0x20101C2A
        }

        glowView.configure(
            palette = palette,
            color = palette.accent,
            anchorX = 0.16f,
            anchorY = 0.14f,
            radiusFraction = 0.72f,
            peakAlphaDark = 44,
            peakAlphaLight = 22,
            active = true,
        )

        logoPod.background = CoPlaySurfaceViews.glassTileDrawable(
            themedContext,
            palette,
            active = false,
            radiusDp = 12,
        )

        transportDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(palette.success)
        }
        transportText.text = themedContext.getString(
            if (wirelessTransport) R.string.wireless_carplay else R.string.home_usb_carplay,
        )
        transportText.setTextColor(palette.success)
        transportBadge.background = CoPlaySurfaceViews.surfaceDrawable(
            themedContext,
            fill = palette.successSoft,
            stroke = ColorUtils.setAlphaComponent(palette.success, if (isDark) 0x52 else 0x40),
            radiusDp = CoPlayUiTokens.PILL_RADIUS_DP,
        )

        closeButton.setOnClickListener { close() }
        closeButton.foreground = CoPlaySurfaceViews.focusRingDrawable(themedContext, palette, CoPlayUiTokens.PILL_RADIUS_DP)

        // Exact 3x2 order:
        // Row 1: Day/Night | Picture Adjustments | CoPlay Settings
        // Row 2: Return to CoPlay Home | Return to Car Home | Disconnect & Exit
        val specs = listOf(
            TileSpec(
                iconRes = if (nightActive) R.drawable.ic_dp_night else R.drawable.ic_dp_day,
                titleRes = R.string.quick_control_night,
                subtitle = themedContext.getString(
                    if (nightActive) R.string.quick_control_subtitle_night else R.string.quick_control_subtitle_day,
                ),
                active = nightActive,
                warmIcon = !nightActive,
                action = toggleNight,
            ),
            TileSpec(
                iconRes = R.drawable.ic_dp_display,
                titleRes = R.string.quick_control_picture,
                subtitle = themedContext.getString(R.string.quick_control_subtitle_picture),
                showChevron = true,
                action = picture,
            ),
            TileSpec(
                iconRes = R.drawable.ic_dp_controls,
                titleRes = R.string.quick_control_settings,
                subtitle = themedContext.getString(R.string.quick_control_subtitle_settings),
                showChevron = true,
                action = settings,
            ),
            TileSpec(
                iconRes = R.drawable.ic_dp_home,
                titleRes = R.string.quick_control_home,
                subtitle = themedContext.getString(R.string.quick_control_subtitle_home),
                accentIcon = true,
                showChevron = true,
                action = openHome,
            ),
            TileSpec(
                iconRes = R.drawable.ic_dp_car,
                titleRes = R.string.quick_control_launcher,
                subtitle = themedContext.getString(R.string.quick_control_subtitle_launcher),
                showChevron = true,
                action = launcher,
            ),
            TileSpec(
                iconRes = R.drawable.ic_dp_connection,
                titleRes = R.string.quick_control_disconnect,
                subtitle = themedContext.getString(R.string.quick_control_subtitle_disconnect),
                danger = true,
                action = disconnect,
            ),
        )

        tileBindings.forEachIndexed { index, tile ->
            bindTile(themedContext, tile, specs[index], isDark, close)
        }

        val maxPanelWidth = dp(if (wideLayout) 920 else 660)
        val width = (resources.displayMetrics.widthPixels - dp(48)).coerceIn(1, maxPanelWidth)
        addView(sheetCard, LayoutParams(width, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    private fun bindTile(
        themedContext: Context,
        tile: OverlayQuickControlTileBinding,
        spec: TileSpec,
        isDark: Boolean,
        close: () -> Unit,
    ) {
        val iconBadgeFill = when {
            spec.danger -> ColorUtils.setAlphaComponent(palette.danger, if (isDark) 0x38 else 0x22)
            spec.active || spec.accentIcon -> palette.accentSoft
            spec.warmIcon -> palette.warningSoft
            isDark -> 0x18FFFFFF
            else -> 0x10102030
        }
        val iconBadgeStroke = when {
            spec.danger -> ColorUtils.setAlphaComponent(palette.danger, if (isDark) 0x55 else 0x3C)
            spec.active || spec.accentIcon -> ColorUtils.setAlphaComponent(palette.accent, if (isDark) 0x55 else 0x3C)
            spec.warmIcon -> ColorUtils.setAlphaComponent(palette.warning, if (isDark) 0x55 else 0x3C)
            isDark -> 0x1FFFFFFF
            else -> 0x16102030
        }
        val iconTint = when {
            spec.danger -> if (isDark) ColorUtils.blendARGB(palette.danger, Color.WHITE, 0.24f) else palette.danger
            spec.active || spec.accentIcon -> palette.accent
            spec.warmIcon -> palette.warning
            else -> palette.primaryText
        }
        val titleColor = when {
            spec.danger -> if (isDark) ColorUtils.blendARGB(palette.danger, Color.WHITE, 0.30f) else palette.danger
            else -> palette.primaryText
        }
        val subtitleColor = when {
            spec.danger -> ColorUtils.setAlphaComponent(titleColor, 0xCC)
            spec.active -> palette.accent
            else -> palette.secondaryText
        }

        val tileShape = CoPlaySurfaceViews.overlayTileDrawable(
            themedContext,
            palette,
            active = spec.active,
            danger = spec.danger,
            radiusDp = 18,
        )
        tile.quickTileSurface.background = RippleDrawable(
            ColorStateList.valueOf(if (spec.danger) ColorUtils.setAlphaComponent(palette.danger, 0x33) else palette.ripple),
            tileShape,
            GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = CoPlayUiTokens.dpf(themedContext, 18f)
            },
        )
        if (Build.VERSION.SDK_INT >= 28) {
            tile.quickTileCard.outlineSpotShadowColor = if (isDark) 0x99000000.toInt() else 0x1E142030
            tile.quickTileCard.outlineAmbientShadowColor = if (isDark) 0x55000000.toInt() else 0x12142030
        }

        tile.quickTileIconPod.background = CoPlaySurfaceViews.surfaceDrawable(
            themedContext,
            fill = iconBadgeFill,
            stroke = iconBadgeStroke,
            radiusDp = 13,
        )
        tile.quickTileIcon.setImageResource(spec.iconRes)
        tile.quickTileIcon.imageTintList = ColorStateList.valueOf(iconTint)

        if (spec.active) {
            tile.quickTileStatusDot.visibility = View.VISIBLE
            tile.quickTileStatusDot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette.accent)
            }
            tile.quickTileChevron.visibility = View.GONE
        } else if (spec.showChevron) {
            tile.quickTileStatusDot.visibility = View.GONE
            tile.quickTileChevron.visibility = View.VISIBLE
            tile.quickTileChevron.imageTintList = ColorStateList.valueOf(
                ColorUtils.setAlphaComponent(palette.secondaryText, if (isDark) 0xB8 else 0xA0),
            )
        } else {
            tile.quickTileStatusDot.visibility = View.GONE
            tile.quickTileChevron.visibility = View.GONE
        }

        val title = themedContext.getString(spec.titleRes)
        tile.quickTileTitle.text = title
        tile.quickTileTitle.setTextColor(titleColor)
        tile.quickTileSubtitle.text = spec.subtitle
        tile.quickTileSubtitle.setTextColor(subtitleColor)

        tile.quickTileCard.contentDescription = if (spec.subtitle.isNotBlank()) "$title，${spec.subtitle}" else title
        tile.quickTileCard.foreground = CoPlaySurfaceViews.focusRingDrawable(themedContext, palette, 18)
        tile.quickTileCard.setOnClickListener {
            close()
            spec.action()
        }
    }
}
