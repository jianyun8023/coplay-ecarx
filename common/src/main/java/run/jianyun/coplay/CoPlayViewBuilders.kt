// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens
import kotlin.math.roundToInt

/**
 * Generic CoPlay view-building helpers (palette tokens, dp, cards, rows, labels, buttons' shape/ring).
 * Extracted verbatim from [CoPlayActivity] (C2 refactor) into a base class so the monolith shrinks
 * while every existing unqualified call site keeps resolving — no call-site churn.
 * Concrete screens provide [palette]; page renderers added later can reuse the same kit via a Host.
 */
abstract class CoPlayViewBuilders : ComponentActivity() {
    internal abstract val palette: CoPlayPalette

    protected fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    protected fun card() = column().apply {
        background = CoPlaySurfaceViews.cockpitCardDrawable(this@CoPlayViewBuilders, palette)
        setPadding(
            dp(CoPlayUiTokens.CARD_PADDING_H_DP), dp(CoPlayUiTokens.CARD_PADDING_V_DP),
            dp(CoPlayUiTokens.CARD_PADDING_H_DP), dp(CoPlayUiTokens.CARD_PADDING_V_DP),
        )
    }

    protected fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(-1, -2)
    }

    protected fun row() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(-1, -2)
    }

    protected fun label(value: String, size: Int, color: Int, bold: Boolean = false, centreGlyphs: Boolean = false) =
        (if (centreGlyphs) HeaderTitleView(this) else TextView(this)).apply {
            text = value; textSize = size.toFloat(); setTextColor(color); gravity = Gravity.CENTER_VERTICAL
            typeface = if (bold) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.create("sans-serif", Typeface.NORMAL)
            setLineSpacing(dp(3).toFloat(), 1f)
        }

    protected fun layoutCornerRadius(): Float = dp(CoPlayUiTokens.CONTROL_RADIUS_DP).toFloat()

    protected fun buttonShape(color: Int, stroke: Int, heightPx: Int = 0) = rounded(color, stroke).apply {
        cornerRadius = if (heightPx > 0) minOf(dp(15).toFloat(), heightPx * 0.28f) else layoutCornerRadius()
    }

    protected fun buttonFocusRing() = focusRing(
        (layoutCornerRadius() / resources.displayMetrics.density).roundToInt(),
    )

    protected fun focusRing(radiusDp: Int = 20) = android.graphics.drawable.StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
            setColor(Color.TRANSPARENT); cornerRadius = dp(radiusDp).toFloat(); setStroke(dp(3), FOCUS_RING)
        })
    }

    protected fun rounded(color: Int, stroke: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(CoPlayUiTokens.CARD_RADIUS_DP).toFloat()
        setStroke(dp(1).coerceAtLeast(1), stroke)
    }

    protected val BG get() = palette.background
    protected val SURFACE get() = palette.surface
    protected val BUTTON get() = palette.button
    protected val BORDER get() = palette.outline
    protected val ACCENT get() = palette.accent
    protected val ON_ACCENT get() = palette.onAccent
    protected val RAIL_SELECTED get() = palette.railSelected
    protected val RAIL_SELECTED_BORDER get() = palette.railSelectedOutline
    protected val TEXT get() = palette.primaryText
    protected val MUTED get() = palette.secondaryText
    protected val WARNING get() = palette.warning
    protected val READY get() = palette.success
    protected val RIPPLE get() = palette.ripple
    protected val FOCUS_RING get() = palette.focusRing
}
