package run.jianyun.coplay.ui.settings

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.SettingsLayoutPolicy
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens

/**
 * Full-height Lynk & Co OEM two-pane Settings shell:
 * - Anchored top bar (`palette.railSurface` + bottom hairline divider).
 * - Full-height left rail column (`palette.railSurface` + right hairline divider) containing the
 *   6-item [rail] ScrollView on top and an anchored [railFooter] below so no dead void appears.
 * - Right pane (`palette.background`) keeping the reconnect banner pinned above the scrollable
 *   content, constrained cleanly by [CoPlayUiTokens.SETTINGS_MAX_CONTENT_WIDTH_DP].
 */
internal class SettingsShell(
    context: Context,
    palette: CoPlayPalette,
    header: View,
    reconnect: View,
    destinations: View,
    pane: ScrollView,
    railHeightChanged: (Int) -> Unit,
    railFooter: View? = null,
) : LinearLayout(context) {
    val rail = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
    }

    init {
        fun dp(value: Int) = CoPlayUiTokens.dp(context, value)
        orientation = VERTICAL
        setBackgroundColor(palette.background)

        // Anchored top header chrome
        val headerBar = LinearLayout(context).apply {
            orientation = VERTICAL
            setBackgroundColor(palette.railSurface)
            setPaddingRelative(dp(CoPlayUiTokens.PAGE_EDGE_DP), dp(CoPlayUiTokens.CONTROL_GAP_DP),
                dp(CoPlayUiTokens.PAGE_EDGE_DP), dp(CoPlayUiTokens.CONTROL_GAP_DP))
            addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        addView(headerBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(CoPlaySurfaceViews.dividerView(context, palette))

        // Main two-pane split
        val body = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.TOP
        }

        // Left anchored navigation rail column (full height).
        // `rail` itself wraps its 6 destinations inside a weight-1 container so its height equals
        // its content height whenever all destinations fit without scrolling, while the column stays
        // full-height with the footer pinned to the bottom.
        val railColumnWidth = dp(SettingsLayoutPolicy.railWidthDp(resources.configuration.fontScale))
        rail.addView(LinearLayout(context).apply {
            orientation = VERTICAL
            setPaddingRelative(dp(CoPlayUiTokens.CONTROL_GAP_DP), dp(CoPlayUiTokens.AUTOMOTIVE_GAP_DP),
                dp(CoPlayUiTokens.CONTROL_GAP_DP), dp(CoPlayUiTokens.AUTOMOTIVE_GAP_DP))
            addView(destinations)
        })
        val railViewport = FrameLayout(context).apply {
            addOnLayoutChangeListener { view, _, top, _, bottom, _, oldTop, _, oldBottom ->
                val height = bottom - top
                if (height != oldBottom - oldTop && height > 0) {
                    view.post { railHeightChanged(height) }
                }
            }
            addView(
                rail,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP,
                ),
            )
        }
        val railColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            setBackgroundColor(palette.railSurface)
            addView(railViewport, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            if (railFooter != null) {
                addView(CoPlaySurfaceViews.dividerView(context, palette))
                addView(
                    railFooter,
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
                )
            }
        }
        body.addView(railColumn, LayoutParams(railColumnWidth, LayoutParams.MATCH_PARENT))

        // Vertical hairline divider between rail and content pane
        body.addView(
            View(context).apply {
                setBackgroundColor(palette.divider)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LayoutParams(dp(1).coerceAtLeast(1), LayoutParams.MATCH_PARENT),
        )

        // The right pane aligns with its leading edge; on extra-wide displays the
        // content stops at the maximum width instead of centering in the unused space.
        val maximum = pane.getChildAt(0) as? MaxWidthSettingsContainer
        (maximum?.layoutParams as? FrameLayout.LayoutParams)?.gravity = Gravity.TOP or Gravity.START
        maximum?.getChildAt(0)?.let { content ->
            val edge = dp(CoPlayUiTokens.PAGE_EDGE_DP)
            content.setPaddingRelative(edge, dp(CoPlayUiTokens.AUTOMOTIVE_INSET_DP), edge, edge)
        }

        // Right scrolling content column
        val rightColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            setBackgroundColor(palette.background)
            addView(
                reconnect,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(CoPlayUiTokens.PAGE_EDGE_DP)
                    marginEnd = dp(CoPlayUiTokens.PAGE_EDGE_DP)
                    topMargin = dp(CoPlayUiTokens.AUTOMOTIVE_GAP_DP)
                },
            )
            addView(pane, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        }
        body.addView(rightColumn, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }
}

/**
 * Caps inner content width so Settings cards and controls stay optically balanced on 1920px+ displays.
 * Extends [LinearLayout] so callers inspecting `settingsState.rootScroll.getChildAt(0) as LinearLayout` keep working.
 */
internal class MaxWidthSettingsContainer(
    context: Context,
    private val maxWidthDp: Int = CoPlayUiTokens.SETTINGS_MAX_CONTENT_WIDTH_DP,
) : LinearLayout(context) {
    init {
        orientation = VERTICAL
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxPx = CoPlayUiTokens.dp(context, maxWidthDp)
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val constrainedSpec = if (widthMode != MeasureSpec.UNSPECIFIED && widthSize > maxPx) {
            MeasureSpec.makeMeasureSpec(maxPx, widthMode)
        } else {
            widthMeasureSpec
        }
        super.onMeasure(constrainedSpec, heightMeasureSpec)
    }
}
