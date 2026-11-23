// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay.ui.home

import run.jianyun.coplay.ui.tokens.CoPlayTokens
import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.ui.components.CoPlayArtwork
import run.jianyun.coplay.SettingsCategory
import run.jianyun.coplay.host.R
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens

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
        background = CoPlayArtwork.cardSurface(context, palette)
        val padH = HomeKit.dp(context, 10)
        val padV = HomeKit.dp(context, 6)
        setPadding(padH, padV, padH, padV)
        val entries = listOf(
            Triple(R.string.home_quick_carplay_settings, R.drawable.ic_cp_brand) {
                onSettings(SettingsCategory.CONNECTION)
            },
            Triple(R.string.home_quick_audio_output, R.drawable.ic_cp_audio) {
                onSettings(SettingsCategory.AUDIO)
            },
            Triple(R.string.home_quick_projection_mode, R.drawable.ic_cp_display) {
                onSettings(SettingsCategory.DISPLAY)
            },
            Triple(R.string.home_quick_shortcuts, R.drawable.ic_cp_star) { onShortcuts() },
        )
        val labelSize = if (resources.configuration.fontScale >= 1.25f) CoPlayTokens.Type.actionCompact else CoPlayTokens.Type.quickAction
        entries.forEachIndexed { index, (labelRes, iconRes, action) ->
            if (index > 0) {
                addView(
                    View(context).apply {
                        setBackgroundColor(palette.divider)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                    LinearLayout.LayoutParams(HomeKit.dp(context, 1), HomeKit.dp(context, 30)).apply {
                        marginStart = HomeKit.dp(context, 6)
                        marginEnd = HomeKit.dp(context, 6)
                    },
                )
            }
            val item = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER
                minimumHeight = HomeKit.dp(context, CoPlayTokens.Size.quickActionItem)
                isClickable = true
                isFocusable = true
                HomeKit.applyRipple(this, palette, android.graphics.Color.TRANSPARENT, null, CoPlayUiTokens.AUTOMOTIVE_CONTROL_RADIUS_DP)
                HomeKit.applyFocus(this, palette, CoPlayUiTokens.AUTOMOTIVE_CONTROL_RADIUS_DP)
                contentDescription = context.getString(labelRes)
                addView(HomeKit.icon(context, iconRes, CoPlayTokens.Icon.cardHeader, palette.primaryText))
                addView(
                    HomeKit.label(context, context.getString(labelRes), labelSize, palette.primaryText, medium = true, maxLines = 2)
                        .apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
                    LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, -2).apply {
                        marginStart = HomeKit.dp(context, 9)
                    },
                )
                setOnClickListener { action() }
            }
            addView(item, LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
    }
}
