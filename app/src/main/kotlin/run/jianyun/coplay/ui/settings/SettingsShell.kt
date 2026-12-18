package run.jianyun.coplay.ui.settings

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.SettingsLayoutPolicy
import run.jianyun.coplay.ui.components.CoPlayArtwork
import run.jianyun.coplay.ui.tokens.CoPlayTokens
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.tokens.CoPlayUiTokens

@SuppressLint("ViewConstructor")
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

        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val body = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.TOP
            val edge = dp(CoPlayTokens.Space.pageH)
            setPaddingRelative(edge, dp(CoPlayTokens.Space.pageV), edge, dp(CoPlayTokens.Space.pageBottom))
        }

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
            background = CoPlayArtwork.cardSurface(context, palette)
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

        val rightColumn = MaxWidthSettingsContainer(context).apply {
            addView(
                reconnect,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(CoPlayTokens.Space.gapSmall)
                },
            )
            addView(pane, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        }
        val contentViewport = FrameLayout(context).apply {
            addView(rightColumn, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER_HORIZONTAL))
        }
        body.addView(contentViewport, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
            marginStart = dp(CoPlayTokens.Space.gap)
        })
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }
}

internal class MaxWidthSettingsContainer @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {
    private val maxWidthDp: Int = CoPlayUiTokens.SETTINGS_MAX_CONTENT_WIDTH_DP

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
