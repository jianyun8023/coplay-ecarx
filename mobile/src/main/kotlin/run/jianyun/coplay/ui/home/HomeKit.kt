// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.ui.home

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.R
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.tokens.CoPlayTokens
import run.jianyun.coplay.ui.components.CoPlayUiTokens
import kotlin.math.ceil

/**
 * Building blocks for the programmatic Home screen.
 *
 * The Home screen used to be seven XML layouts inflated into MaterialCardViews. That combination
 * made the API 28 ConstraintLayout solver recurse on the nested cards and forced the unit tests
 * onto SDK 33 (see the p4 commits). Every Home component is now composed here in Kotlin:
 * LinearLayout/FrameLayout only, one palette source, no ViewBinding, ids from `res/values/ids.xml`.
 *
 * Visual rules come from the CoPlay automotive HMI design kit (v1.0.0):
 * 24dp cards on a `surfaceTop -> surface` gradient, 17dp metric tiles on `panelTop -> panel`,
 * 16dp controls, 64dp hit targets, 20dp section titles, 42sp key values.
 */
internal object HomeKit {

    val semibold: Typeface = if (android.os.Build.VERSION.SDK_INT >= 28) {
        Typeface.create(Typeface.DEFAULT, 600, false)
    } else {
        Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun dp(context: Context, value: Int): Int = CoPlayUiTokens.dp(context, value)

    fun dpf(context: Context, value: Float): Float = value * context.resources.displayMetrics.density

    fun row(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun column(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }

    /** Fixed-size transparent gap view (avoids margins leaking through `layout_weight` rows). */
    fun gap(context: Context, sizeDp: Int, vertical: Boolean = true): View = View(context).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = if (vertical) {
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(context, sizeDp))
        } else {
            LinearLayout.LayoutParams(dp(context, sizeDp), 1)
        }
    }

    fun weightGap(context: Context): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(1, 0, 1f)
    }

    fun label(
        context: Context,
        text: CharSequence,
        sizeSp: Float,
        color: Int,
        medium: Boolean = false,
        maxLines: Int = 1,
        ellipsize: TextUtils.TruncateAt? = TextUtils.TruncateAt.END,
    ): TextView = TextView(context).apply {
        this.text = text
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        typeface = if (medium) Typeface.create("sans-serif-medium", Typeface.NORMAL)
        else Typeface.create("sans-serif", Typeface.NORMAL)
        gravity = Gravity.CENTER_VERTICAL
        this.maxLines = maxLines
        if (ellipsize != null) this.ellipsize = ellipsize
        includeFontPadding = true
    }

    /** Key numeric readout: tabular figures so values do not jitter while driving. */
    fun value(context: Context, text: CharSequence, sizeSp: Float, color: Int): TextView = TextView(context).apply {
        this.text = text
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        fontFeatureSettings = "tnum"
        // Keep font padding: without it the measured height can be a few px shorter than the laid
        // out line box, which clips ascenders/descenders and trips the clip assertions.
        includeFontPadding = true
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 1
    }

    fun icon(context: Context, resId: Int, sizeDp: Int, tint: Int?): ImageView = ImageView(context).apply {
        setImageResource(resId)
        if (tint != null) imageTintList = ColorStateList.valueOf(tint)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        contentDescription = null
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(dp(context, sizeDp), dp(context, sizeDp))
    }

    fun chevron(context: Context, palette: CoPlayPalette, tint: Int = palette.subtle): ImageView =
        icon(context, R.drawable.ic_cp_chevron_right, 18, tint)

    /**
     * Cockpit card: opaque `surfaceTop -> surface` gradient, hairline border, 24dp corners.
     * `hero = true` keeps a single soft elevation, matching the kit's "only the primary card lifts".
     */
    fun card(
        context: Context,
        palette: CoPlayPalette,
        hero: Boolean = false,
        radiusDp: Int = CoPlayTokens.Radius.card,
        paddingH: Int = CoPlayTokens.Space.cardPaddingH,
        paddingV: Int = CoPlayTokens.Space.cardPaddingV,
    ): LinearLayout = column(context).apply {
        background = CoPlaySurfaceViews.cockpitCardDrawable(context, palette, radiusDp)
        if (hero) {
            elevation = dpf(context, 4f)
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }
        setPadding(dp(context, paddingH), dp(context, paddingV), dp(context, paddingH), dp(context, paddingV))
        clipToPadding = false
    }

    /** Inner metric tile: `panelTop -> panel` gradient with a 17dp radius. */
    fun tile(
        context: Context,
        palette: CoPlayPalette,
        radiusDp: Int = CoPlayTokens.Radius.tile,
        paddingH: Int = CoPlayTokens.Space.tilePaddingH,
        paddingV: Int = CoPlayTokens.Space.tilePaddingV,
    ): LinearLayout = column(context).apply {
        background = CoPlaySurfaceViews.panelTileDrawable(context, palette, radiusDp)
        setPadding(dp(context, paddingH), dp(context, paddingV), dp(context, paddingH), dp(context, paddingV))
    }

    /** Section title line: heading plus an optional trailing pill. */
    fun sectionHeader(
        context: Context,
        palette: CoPlayPalette,
        titleRes: Int,
        iconRes: Int? = null,
        trailing: View? = null,
    ): LinearLayout = row(context).apply {
        iconRes?.let { addView(icon(context, it, 22, palette.accent)) }
        addView(
            label(context, context.getString(titleRes), CoPlayTokens.Type.cardTitle, palette.primaryText, medium = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (iconRes != null) marginStart = dp(context, 10)
            },
        )
        trailing?.let { addView(it) }
    }

    /** Capsule status pill. `dotColor != null` prepends the kit's "●" status dot. */
    fun chip(
        context: Context,
        text: CharSequence,
        textColor: Int,
        fillColor: Int,
        dotColor: Int? = null,
        strokeColor: Int? = null,
        sizeSp: Float = CoPlayTokens.Type.chip,
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val padH = dp(context, CoPlayTokens.Space.gapSmall)
        val padV = dp(context, CoPlayTokens.Space.gapHairline + 2)
        setPadding(padH, padV, padH, padV)
        background = CoPlaySurfaceViews.surfaceDrawable(
            context,
            fillColor,
            strokeColor,
            radiusDp = CoPlayUiTokens.PILL_RADIUS_DP,
        )
        if (dotColor != null) {
            addView(statusDot(context, dotColor, CoPlayTokens.Size.accentDot), LinearLayout.LayoutParams(
                dp(context, CoPlayTokens.Size.accentDot), dp(context, CoPlayTokens.Size.accentDot),
            ).apply { marginEnd = dp(context, 7) })
        }
        addView(label(context, text, sizeSp, textColor, medium = true))
    }

    fun statusDot(context: Context, color: Int, sizeDp: Int = CoPlayTokens.Size.statusDot): View = View(context).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Ripple + press shape for a tappable surface (cards, rows, quick actions). */
    fun applyRipple(view: View, palette: CoPlayPalette, fill: Int, stroke: Int?, radiusDp: Int) {
        val shape = CoPlaySurfaceViews.surfaceDrawable(view.context, fill, stroke, radiusDp)
        view.background = RippleDrawable(
            ColorStateList.valueOf(palette.ripple),
            shape,
            CoPlaySurfaceViews.surfaceDrawable(view.context, Color.WHITE, null, radiusDp),
        )
    }

    fun applyFocus(view: View, palette: CoPlayPalette, radiusDp: Int) {
        view.foreground = CoPlaySurfaceViews.focusRingDrawable(view.context, palette, radiusDp)
    }

    /** Gradient primary action fill: `accent -> accentEnd`. */
    fun primaryFill(context: Context, palette: CoPlayPalette, radiusDp: Int = CoPlayUiTokens.AUTOMOTIVE_CONTROL_RADIUS_DP): GradientDrawable =
        CoPlaySurfaceViews.primaryGradientDrawable(
            context,
            palette,
            dpf(context, radiusDp.toFloat()),
        )

    /** Secondary control fill: `panelTop -> panel`, hairline border. */
    fun controlFill(context: Context, palette: CoPlayPalette, radiusDp: Int = CoPlayUiTokens.AUTOMOTIVE_CONTROL_RADIUS_DP): GradientDrawable =
        CoPlaySurfaceViews.surfaceDrawable(
            context,
            palette.button,
            blendBorder(palette),
            radiusDp,
        )

    fun blendBorder(palette: CoPlayPalette): Int = ColorUtils.setAlphaComponent(palette.border, 0xCC)

    /** Danger-soft control fill used by "disconnect". */
    fun dangerFill(context: Context, palette: CoPlayPalette, radiusDp: Int = CoPlayUiTokens.AUTOMOTIVE_CONTROL_RADIUS_DP): GradientDrawable =
        CoPlaySurfaceViews.surfaceDrawable(context, palette.dangerSoft, palette.danger, radiusDp)

    fun isDark(palette: CoPlayPalette): Boolean = ColorUtils.calculateLuminance(palette.surface) < 0.5
}

/** Wraps the activity context in the Material3 cockpit theme when the caller has none. */
internal fun wrapHomeMaterialContext(context: Context, palette: CoPlayPalette): Context {
    val ta = context.obtainStyledAttributes(intArrayOf(R.attr.coplayCardBackground))
    val hasTheme = try {
        ta.hasValue(0)
    } finally {
        ta.recycle()
    }
    if (hasTheme) return context
    val styleRes = if (HomeKit.isDark(palette)) R.style.Theme_CoPlay_Home_Dark else R.style.Theme_CoPlay_Home_Light
    return ContextThemeWrapper(context, styleRes)
}

internal fun resolvePaletteFromContext(context: Context): CoPlayPalette {
    val ta = context.obtainStyledAttributes(intArrayOf(R.attr.coplaySurface))
    return try {
        val surface = ta.getColor(0, CoPlayPalette.DARK.surface)
        if (ColorUtils.calculateLuminance(surface) < 0.5) CoPlayPalette.DARK else CoPlayPalette.LIGHT
    } finally {
        ta.recycle()
    }
}

/** Splits a formatted distance or measurement string like "350 米" or "39.4 L" into number + unit. */
internal fun splitMetricNumberAndUnit(raw: String): Pair<String, String?> {
    val trimmed = raw.trim()
    val spaceIdx = trimmed.indexOf(' ')
    if (spaceIdx <= 0 || spaceIdx >= trimmed.lastIndex) return trimmed to null
    val head = trimmed.substring(0, spaceIdx)
    val tail = trimmed.substring(spaceIdx + 1).trim()
    val looksNumeric = head.any { it.isDigit() } || head == "--"
    return if (looksNumeric && tail.isNotEmpty()) head to tail else trimmed to null
}

/** Keeps metric value and unit baseline-aligned on one line whenever they fit, stacking only on overflow. */
internal class InlineMetricReadingLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {
    private val inlineGapPx = CoPlayUiTokens.dp(context, 8)
    private val stackedGapPx = CoPlayUiTokens.dp(context, 2)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val valueView = getChildAt(0) as? TextView
        val unitView = getChildAt(1) as? TextView
        if (valueView != null && unitView != null && unitView.visibility == View.VISIBLE) {
            val available = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
            val mode = MeasureSpec.getMode(widthMeasureSpec)
            val needed = ceil(android.text.Layout.getDesiredWidth(valueView.text, valueView.paint)).toInt() +
                valueView.paddingLeft + valueView.paddingRight +
                inlineGapPx +
                ceil(android.text.Layout.getDesiredWidth(unitView.text, unitView.paint)).toInt() +
                unitView.paddingLeft + unitView.paddingRight
            val fitsInline = mode == MeasureSpec.UNSPECIFIED || available <= 0 || needed <= available
            orientation = if (fitsInline) HORIZONTAL else VERTICAL
            isBaselineAligned = fitsInline
            val unitLp = unitView.layoutParams as LayoutParams
            unitLp.marginStart = if (fitsInline) inlineGapPx else 0
            unitLp.topMargin = if (fitsInline) 0 else stackedGapPx
            unitLp.resolveLayoutDirection(layoutDirection)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
