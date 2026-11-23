// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay.ui.home

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.SettingsCategory
import run.jianyun.coplay.host.R
import run.jianyun.coplay.ui.components.CoPlayArtwork
import run.jianyun.coplay.ui.components.CoPlayUiTokens
import run.jianyun.coplay.ui.tokens.CoPlayTokens

/**
 * The kit's Quick Actions strip: four one-tap destinations between the guidance/media row and the
 * vehicle card. Every entry opens a real surface — no demo toasts.
 */
internal class QuickActionBar(
    context: Context,
    private val palette: CoPlayPalette,
    private val onSettings: (SettingsCategory) -> Unit,
    private val onShortcuts: () -> Unit,
) : LinearLayout(context) {
    init {
        id = R.id.homeQuickActions
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isBaselineAligned = false
        minimumHeight = HomeKit.dp(context, CoPlayTokens.Size.quickActionBand)
        background = CoPlayArtwork.cardSurface(context, palette)
        val padH = HomeKit.dp(context, CoPlayTokens.Space.gapTiny)
        val padV = HomeKit.dp(context, CoPlayTokens.Space.gapHairline)
        setPadding(padH, padV, padH, padV)
        val entries = listOf(
            Triple(R.string.home_quick_carplay_settings, R.drawable.ic_dp_car) {
                onSettings(SettingsCategory.CONNECTION)
            },
            Triple(R.string.home_quick_audio_output, R.drawable.ic_dp_audio) {
                onSettings(SettingsCategory.AUDIO)
            },
            Triple(R.string.home_quick_projection_mode, R.drawable.ic_home_quick_projection) {
                onSettings(SettingsCategory.DISPLAY)
            },
            Triple(R.string.home_quick_shortcuts, R.drawable.ic_cp_star) { onShortcuts() },
        )
        val ink = CoPlayTokens.Color.instrumentText(palette)
        entries.forEachIndexed { index, (labelRes, iconRes, action) ->
            if (index > 0) {
                addView(
                    View(context).apply {
                        setBackgroundColor(palette.border)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                    LinearLayout.LayoutParams(HomeKit.dp(context, CoPlayTokens.Border.width), HomeKit.dp(context, CoPlayTokens.Size.quickActionDivider)).apply {
                        marginStart = padV
                        marginEnd = padV
                    },
                )
            }
            val item = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER
                minimumHeight = HomeKit.dp(context, CoPlayTokens.Size.quickActionItem)
                isClickable = true
                isFocusable = true
                HomeKit.applyRipple(this, palette, Color.TRANSPARENT, null, CoPlayUiTokens.AUTOMOTIVE_CONTROL_RADIUS_DP)
                HomeKit.applyFocus(this, palette, CoPlayUiTokens.AUTOMOTIVE_CONTROL_RADIUS_DP)
                contentDescription = context.getString(labelRes)
                addView(
                    HomeKit.icon(context, iconRes, CoPlayUiTokens.ACTION_ICON_DP, ink).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    },
                )
                addView(
                    HomeKit.label(context, context.getString(labelRes), CoPlayTokens.Type.quickAction, ink, maxLines = 2, ellipsize = null).apply {
                        typeface = HomeKit.semibold
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = padH
                    },
                )
                setOnClickListener { action() }
            }
            // Let the tallest label set the strip height after the four widths are resolved.
            addView(item, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }
}
