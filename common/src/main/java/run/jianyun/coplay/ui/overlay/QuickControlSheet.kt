package run.jianyun.coplay.ui.overlay

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.host.R
import run.jianyun.coplay.hud.EcarxOutputSettings
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens

/**
 * Lynk & Co OEM-styled 3x2 quick control overlay for active CarPlay sessions.
 * Preserves the [FrameLayout] root + centered panel at child 0 contract for gesture tests.
 */
internal class QuickControlSheet(
    context: Context,
    private val palette: CoPlayPalette,
    toggleNight: () -> Unit,
    picture: () -> Unit,
    toggleClusterMap: () -> Unit,
    settings: () -> Unit,
    launcher: () -> Unit,
    disconnect: () -> Unit,
    close: () -> Unit,
    nightActive: Boolean = true,
    clusterMapMode: EcarxOutputSettings.MapMode = EcarxOutputSettings.MapMode.OFF,
    wirelessTransport: Boolean = true,
) : FrameLayout(context) {

    private data class TileSpec(
        val iconRes: Int,
        val titleRes: Int,
        val subtitle: String,
        val active: Boolean = false,
        val danger: Boolean = false,
        val action: () -> Unit,
    )

    init {
        fun dp(value: Int) = CoPlayUiTokens.dp(context, value)
        setBackgroundColor(0x99000000.toInt())
        isClickable = true
        setOnClickListener { close() }

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setPadding(dp(24), dp(20), dp(24), dp(22))
            background = CoPlaySurfaceViews.surfaceDrawable(
                context,
                fill = palette.surface,
                stroke = palette.outline,
                radiusDp = CoPlayUiTokens.SHEET_RADIUS_DP,
            )
            elevation = dp(12).toFloat()
        }

        // Top header bar
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            ImageView(context).apply {
                setImageResource(R.drawable.ic_coplay)
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(10) },
        )
        header.addView(
            TextView(context).apply {
                text = context.getString(R.string.quick_control_header_title)
                textSize = 18f
                setTextColor(palette.primaryText)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setSingleLine(true)
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        header.addView(
            CoPlaySurfaceViews.createStatusBadge(
                context = context,
                label = context.getString(if (wirelessTransport) R.string.wireless_carplay else R.string.home_usb_carplay),
                dotColor = palette.success,
                textColor = palette.success,
                fillColor = palette.successSoft,
            ),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(10) },
        )
        header.addView(
            CoPlaySurfaceViews.createTagChip(
                context = context,
                palette = palette,
                label = context.getString(R.string.close),
                textColor = palette.primaryText,
                fillColor = palette.button,
                strokeColor = palette.outline,
                onClick = close,
            ),
        )
        panel.addView(header)
        panel.addView(CoPlaySurfaceViews.dividerView(context, palette, verticalMarginDp = 16))

        val clusterSubtitle = context.getString(
            when (clusterMapMode) {
                EcarxOutputSettings.MapMode.OFF -> R.string.settings_cluster_map_off
                EcarxOutputSettings.MapMode.GUIDANCE -> R.string.settings_cluster_map_guidance
                EcarxOutputSettings.MapMode.ALWAYS -> R.string.settings_cluster_map_always
            },
        )
        val tiles = listOf(
            TileSpec(
                iconRes = if (nightActive) R.drawable.ic_dp_night else R.drawable.ic_dp_day,
                titleRes = R.string.quick_control_night,
                subtitle = context.getString(
                    if (nightActive) R.string.quick_control_subtitle_night else R.string.quick_control_subtitle_day,
                ),
                active = nightActive,
                action = toggleNight,
            ),
            TileSpec(
                iconRes = R.drawable.ic_dp_display,
                titleRes = R.string.quick_control_picture,
                subtitle = context.getString(R.string.quick_control_subtitle_picture),
                action = picture,
            ),
            TileSpec(
                iconRes = R.drawable.ic_dp_dashboard,
                titleRes = R.string.quick_control_cluster,
                subtitle = clusterSubtitle,
                active = clusterMapMode != EcarxOutputSettings.MapMode.OFF,
                action = toggleClusterMap,
            ),
            TileSpec(
                iconRes = R.drawable.ic_dp_controls,
                titleRes = R.string.quick_control_settings,
                subtitle = context.getString(R.string.quick_control_subtitle_settings),
                action = settings,
            ),
            TileSpec(
                iconRes = R.drawable.ic_dp_car,
                titleRes = R.string.quick_control_launcher,
                subtitle = context.getString(R.string.quick_control_subtitle_launcher),
                action = launcher,
            ),
            TileSpec(
                iconRes = R.drawable.ic_dp_connection,
                titleRes = R.string.quick_control_disconnect,
                subtitle = context.getString(R.string.quick_control_subtitle_disconnect),
                danger = true,
                action = disconnect,
            ),
        )

        val columns = if (resources.displayMetrics.widthPixels >= dp(760)) 3 else 2
        tiles.chunked(columns).forEachIndexed { rowIndex, rowTiles ->
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            rowTiles.forEachIndexed { colIndex, spec ->
                row.addView(
                    buildTile(spec, close),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (colIndex != 0) marginStart = dp(14)
                    },
                )
            }
            panel.addView(
                row,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { if (rowIndex != 0) topMargin = dp(14) },
            )
        }

        val maxPanelWidth = dp(if (columns == 3) 880 else 660)
        val width = (resources.displayMetrics.widthPixels - dp(48)).coerceIn(1, maxPanelWidth)
        addView(panel, LayoutParams(width, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    private fun buildTile(spec: TileSpec, close: () -> Unit): LinearLayout {
        fun dp(value: Int) = CoPlayUiTokens.dp(context, value)
        val isDark = ColorUtils.calculateLuminance(palette.surface) < 0.5
        val fill = when {
            spec.danger -> ColorUtils.blendARGB(palette.surface, palette.danger, 0.14f)
            spec.active -> ColorUtils.blendARGB(palette.surface, palette.accent, if (isDark) 0.15f else 0.09f)
            else -> palette.button
        }
        val stroke = when {
            spec.danger -> ColorUtils.blendARGB(palette.surface, palette.danger, 0.44f)
            spec.active -> ColorUtils.blendARGB(palette.surface, palette.accent, 0.44f)
            else -> palette.outline
        }
        val iconBadgeFill = when {
            spec.danger -> ColorUtils.blendARGB(palette.surface, palette.danger, 0.24f)
            spec.active -> palette.accentSoft
            else -> palette.surfaceElevated
        }
        val iconTint = when {
            spec.danger -> if (isDark) ColorUtils.blendARGB(palette.danger, Color.WHITE, 0.25f) else palette.danger
            spec.active -> palette.accent
            else -> palette.primaryText
        }
        val titleColor = when {
            spec.danger -> if (isDark) ColorUtils.blendARGB(palette.danger, Color.WHITE, 0.35f) else palette.danger
            else -> palette.primaryText
        }
        val subtitleColor = when {
            spec.danger -> titleColor
            spec.active -> palette.accent
            else -> palette.secondaryText
        }

        val shape = CoPlaySurfaceViews.surfaceDrawable(context, fill, stroke, radiusDp = 14)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            minimumHeight = dp(116)
            setPadding(dp(18), dp(16), dp(18), dp(16))
            contentDescription = context.getString(spec.titleRes)
            background = RippleDrawable(
                ColorStateList.valueOf(palette.ripple),
                shape,
                GradientDrawable().apply {
                    setColor(Color.WHITE)
                    cornerRadius = dp(14).toFloat()
                },
            )
            foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette, radiusDp = 14)
            setOnClickListener {
                close()
                spec.action()
            }

            val iconBox = LinearLayout(context).apply {
                gravity = Gravity.CENTER
                background = CoPlaySurfaceViews.surfaceDrawable(context, iconBadgeFill, null, radiusDp = 12)
                addView(
                    ImageView(context).apply {
                        setImageResource(spec.iconRes)
                        imageTintList = ColorStateList.valueOf(iconTint)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                    LinearLayout.LayoutParams(dp(24), dp(24)),
                )
            }
            addView(iconBox, LinearLayout.LayoutParams(dp(42), dp(42)))
            addView(
                TextView(context).apply {
                    text = context.getString(spec.titleRes)
                    textSize = 18f
                    setTextColor(titleColor)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(12) },
            )
            addView(
                TextView(context).apply {
                    text = spec.subtitle
                    textSize = 14f
                    setTextColor(subtitleColor)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(4) },
            )
        }
    }
}
