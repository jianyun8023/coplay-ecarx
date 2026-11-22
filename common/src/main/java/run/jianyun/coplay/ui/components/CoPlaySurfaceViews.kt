package run.jianyun.coplay.ui.components

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import run.jianyun.coplay.CoPlayButton
import run.jianyun.coplay.CoPlayButtonKind
import run.jianyun.coplay.CoPlayPalette

/** Pure native View helpers implementing the Lynk & Co 01 OEM automotive surface language. */
internal object CoPlaySurfaceViews {

    fun surfaceDrawable(
        context: Context,
        fill: Int,
        stroke: Int? = null,
        radiusDp: Int = CoPlayUiTokens.CARD_RADIUS_DP,
    ): GradientDrawable = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = CoPlayUiTokens.dp(context, radiusDp).toFloat()
        if (stroke != null) {
            setStroke(CoPlayUiTokens.dp(context, 1).coerceAtLeast(1), stroke)
        }
    }

    fun automotiveRipple(
        context: Context,
        palette: CoPlayPalette,
        fill: Int,
        stroke: Int? = palette.automotiveOutline,
        radiusDp: Int = CoPlayUiTokens.AUTOMOTIVE_CONTROL_RADIUS_DP,
    ): RippleDrawable = RippleDrawable(
        ColorStateList.valueOf(palette.ripple),
        surfaceDrawable(context, fill, stroke, radiusDp),
        surfaceDrawable(context, Color.WHITE, radiusDp = radiusDp),
    )

    /** Architectural cockpit card with subtle vertical surface lighting and hairline rim. */
    fun cockpitCardDrawable(
        context: Context,
        palette: CoPlayPalette,
        radiusDp: Int = CoPlayUiTokens.CARD_RADIUS_DP,
    ): GradientDrawable {
        val isDark = ColorUtils.calculateLuminance(palette.surface) < 0.5
        val topColor = if (isDark) ColorUtils.blendARGB(palette.surface, Color.WHITE, 0.032f) else palette.surface
        val bottomColor = if (isDark) ColorUtils.blendARGB(palette.surface, Color.BLACK, 0.14f) else ColorUtils.blendARGB(palette.surface, palette.background, 0.25f)
        val borderColor = if (isDark) ColorUtils.blendARGB(palette.outline, Color.WHITE, 0.06f) else palette.outline
        return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(topColor, bottomColor)).apply {
            cornerRadius = CoPlayUiTokens.dp(context, radiusDp).toFloat()
            setStroke(CoPlayUiTokens.dp(context, 1).coerceAtLeast(1), borderColor)
        }
    }

    /** Sculpted vertical-lit glass tile with chamfered top highlight for overlays (QuickControlSheet). */
    fun overlayTileDrawable(
        context: Context,
        palette: CoPlayPalette,
        active: Boolean = false,
        danger: Boolean = false,
        radiusDp: Int = 18,
    ): android.graphics.drawable.LayerDrawable {
        val isDark = ColorUtils.calculateLuminance(palette.surface) < 0.5
        val r = CoPlayUiTokens.dpf(context, radiusDp.toFloat())
        val strokePx = CoPlayUiTokens.dp(context, 1).coerceAtLeast(1)
        val topFill = when {
            danger && isDark -> ColorUtils.blendARGB(0xFF282024.toInt(), palette.danger, 0.22f)
            danger -> ColorUtils.blendARGB(Color.WHITE, palette.danger, 0.11f)
            active && isDark -> ColorUtils.blendARGB(0xFF1E2B2B.toInt(), palette.accent, 0.20f)
            active -> ColorUtils.blendARGB(Color.WHITE, palette.accent, 0.10f)
            isDark -> 0xFF282B31.toInt()
            else -> 0xFFFFFFFF.toInt()
        }
        val bottomFill = when {
            danger && isDark -> ColorUtils.blendARGB(0xFF1D171A.toInt(), palette.danger, 0.14f)
            danger -> ColorUtils.blendARGB(0xFFFBF5F5.toInt(), palette.danger, 0.06f)
            active && isDark -> ColorUtils.blendARGB(0xFF172122.toInt(), palette.accent, 0.12f)
            active -> ColorUtils.blendARGB(0xFFF3FBF9.toInt(), palette.accent, 0.05f)
            isDark -> 0xFF1E2025.toInt()
            else -> 0xFFF3F6FA.toInt()
        }
        val rimColor = when {
            danger -> ColorUtils.setAlphaComponent(palette.danger, if (isDark) 0x85 else 0x62)
            active -> ColorUtils.setAlphaComponent(palette.accent, if (isDark) 0x85 else 0x60)
            isDark -> 0x2BFFFFFF
            else -> 0x1E102030
        }
        val outer = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(topFill, bottomFill)).apply {
            cornerRadius = r
            setStroke(strokePx, rimColor)
        }
        val inner = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                ColorUtils.blendARGB(topFill, if (isDark) Color.WHITE else Color.WHITE, if (isDark) 0.015f else 0f),
                bottomFill,
            ),
        ).apply {
            cornerRadius = (r - strokePx).coerceAtLeast(0f)
        }
        return android.graphics.drawable.LayerDrawable(arrayOf(outer, inner)).apply {
            setLayerInset(1, strokePx, (strokePx * 1.5f).toInt().coerceAtLeast(1), strokePx, strokePx)
        }
    }

    /** Soft translucent inner tile eliminating heavy nested-box clutter ("框套框"). */
    fun glassTileDrawable(
        context: Context,
        palette: CoPlayPalette,
        active: Boolean = false,
        activeColor: Int = palette.accent,
        radiusDp: Int = 16,
    ): GradientDrawable {
        val isDark = ColorUtils.calculateLuminance(palette.surface) < 0.5
        val fill = when {
            active && isDark -> ColorUtils.setAlphaComponent(activeColor, 0x1D)
            active -> ColorUtils.setAlphaComponent(activeColor, 0x14)
            isDark -> 0x0FFFFFFF
            else -> 0xFFF4F6F9.toInt()
        }
        val stroke = when {
            active -> ColorUtils.setAlphaComponent(activeColor, if (isDark) 0x55 else 0x45)
            isDark -> 0x16FFFFFF
            else -> 0x14000000
        }
        return GradientDrawable().apply {
            setColor(fill)
            cornerRadius = CoPlayUiTokens.dp(context, radiusDp).toFloat()
            setStroke(CoPlayUiTokens.dp(context, 1).coerceAtLeast(1), stroke)
        }
    }

    /** Luminous gradient primary CTA background. */
    fun primaryGradientDrawable(
        context: Context,
        palette: CoPlayPalette,
        radiusPx: Float,
    ): GradientDrawable {
        val isDark = ColorUtils.calculateLuminance(palette.surface) < 0.5
        val start = if (isDark) ColorUtils.blendARGB(palette.accent, 0xFF00998C.toInt(), 0.35f)
        else ColorUtils.blendARGB(palette.accent, Color.WHITE, 0.08f)
        val end = if (isDark) ColorUtils.blendARGB(palette.accent, Color.WHITE, 0.12f)
        else ColorUtils.blendARGB(palette.accent, Color.BLACK, 0.14f)
        return GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(start, end)).apply {
            cornerRadius = radiusPx
            if (isDark) {
                setStroke(CoPlayUiTokens.dp(context, 1).coerceAtLeast(1), ColorUtils.setAlphaComponent(Color.WHITE, 0x2A))
            }
        }
    }

    fun focusRingDrawable(context: Context, palette: CoPlayPalette, radiusDp: Int): StateListDrawable =
        StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_focused),
                GradientDrawable().apply {
                    setColor(Color.TRANSPARENT)
                    cornerRadius = CoPlayUiTokens.dp(context, radiusDp).toFloat()
                    setStroke(CoPlayUiTokens.dp(context, 3).coerceAtLeast(1), palette.focusRing)
                },
            )
        }

    fun dividerView(context: Context, palette: CoPlayPalette, verticalMarginDp: Int = 0): View =
        View(context).apply {
            setBackgroundColor(palette.divider)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                CoPlayUiTokens.dp(context, 1).coerceAtLeast(1),
            ).apply {
                val margin = CoPlayUiTokens.dp(context, verticalMarginDp)
                topMargin = margin
                bottomMargin = margin
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

    /**
     * Recessed track-based segmented selector replacing giant full-width solid active buttons.
     * Each option is a real [CoPlayButton] (subclass of [android.widget.Button]) so accessibility
     * and existing UI tests continue to discover options by their text.
     */
    fun createSegmentedTrack(
        context: Context,
        palette: CoPlayPalette,
        options: List<String>,
        selectedIndex: Int,
        compact: Boolean = false,
        automotive: Boolean = false,
        selectOnClick: Boolean = true,
        onSelected: (Int) -> Unit,
    ): LinearLayout {
        val pad = CoPlayUiTokens.dp(context, CoPlayUiTokens.SEGMENT_TRACK_PAD_DP)
        val height = CoPlayUiTokens.dp(context, if (compact) 42 else CoPlayUiTokens.SEGMENT_HEIGHT_DP)
        val track = (if (automotive) AutomotiveSegmentTrack(context) else LinearLayout(context)).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, pad, pad, pad)
            background = surfaceDrawable(
                context,
                fill = if (automotive) palette.background else palette.track,
                stroke = if (automotive) null else palette.outline,
                radiusDp = if (automotive) CoPlayUiTokens.AUTOMOTIVE_CONTROL_RADIUS_DP else CoPlayUiTokens.SEGMENT_TRACK_RADIUS_DP,
            )
        }
        val buttons = mutableListOf<CoPlayButton>()
        fun select(index: Int) {
            buttons.forEachIndexed { idx, btn ->
                val active = idx == index
                btn.isSelected = active
                if (automotive) {
                    btn.setTextColor(if (active) palette.accent else palette.primaryText)
                    btn.background = automotiveRipple(
                        context, palette,
                        fill = if (active) palette.button else palette.surface,
                        stroke = if (active) palette.accent else palette.automotiveOutline,
                    )
                    btn.foreground = focusRingDrawable(context, palette, CoPlayUiTokens.AUTOMOTIVE_CONTROL_RADIUS_DP)
                } else {
                    btn.style(
                        if (active) CoPlayButtonKind.SEGMENT_ACTIVE else CoPlayButtonKind.SEGMENT_IDLE,
                        palette,
                        overlay = false,
                    )
                }
            }
        }
        options.forEachIndexed { index, option ->
            val btn = CoPlayButton(context).apply {
                text = option
                if (automotive) {
                    applyAutomotiveText(AutomotiveText.CURRENT_VALUE)
                    minHeight = CoPlayUiTokens.dp(context, CoPlayUiTokens.HIT_TARGET_DP)
                    minimumHeight = minHeight
                    minWidth = minHeight
                    val horizontal = CoPlayUiTokens.dp(context, CoPlayUiTokens.CONTROL_GAP_DP)
                    val vertical = CoPlayUiTokens.dp(context, CoPlayUiTokens.COMPACT_GAP_DP)
                    setPaddingRelative(horizontal, vertical, horizontal, vertical)
                } else {
                    textSize = if (compact) 14f else 15f
                    minHeight = height
                    minimumHeight = height
                    setPadding(CoPlayUiTokens.dp(context, 14), 0, CoPlayUiTokens.dp(context, 14), 0)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                setOnClickListener {
                    if (selectOnClick) select(index)
                    onSelected(index)
                }
            }
            buttons += btn
            track.addView(
                btn,
                if (automotive) LinearLayout.LayoutParams(-1, -2)
                else LinearLayout.LayoutParams(0, height, 1f).apply {
                    if (index > 0) marginStart = CoPlayUiTokens.dp(context, 4)
                },
            )
        }
        select(selectedIndex.coerceIn(0, (options.size - 1).coerceAtLeast(0)))
        return track
    }

    /** A native radio-style row when all choices fit; a list when the actual labels cannot. */
    private class AutomotiveSegmentTrack(context: Context) : LinearLayout(context) {
        private val gap = CoPlayUiTokens.dp(context, CoPlayUiTokens.CONTROL_GAP_DP)
        private val minimum = CoPlayUiTokens.dp(context, CoPlayUiTokens.HIT_TARGET_DP)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (childCount > 0) {
                val available = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
                val itemWidth = (available - (childCount - 1) * gap) / childCount
                val fitsInline = itemWidth >= minimum && (0 until childCount).all { index ->
                    val button = getChildAt(index) as CoPlayButton
                    android.text.Layout.getDesiredWidth(button.text, button.paint) +
                        button.paddingLeft + button.paddingRight <= itemWidth
                }
                orientation = if (fitsInline) HORIZONTAL else VERTICAL
                for (index in 0 until childCount) {
                    val lp = getChildAt(index).layoutParams as LayoutParams
                    lp.width = if (fitsInline) 0 else LayoutParams.MATCH_PARENT
                    lp.weight = if (fitsInline) 1f else 0f
                    lp.marginStart = if (fitsInline && index > 0) gap else 0
                    lp.resolveLayoutDirection(layoutDirection)
                    lp.topMargin = if (!fitsInline && index > 0) gap else 0
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    /** Small pill badge with optional leading status dot. */
    fun createStatusBadge(
        context: Context,
        label: String,
        dotColor: Int,
        textColor: Int,
        fillColor: Int,
        strokeColor: Int? = null,
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val padH = CoPlayUiTokens.dp(context, 12)
        val padV = CoPlayUiTokens.dp(context, 6)
        setPadding(padH, padV, padH, padV)
        background = surfaceDrawable(context, fillColor, strokeColor, radiusDp = CoPlayUiTokens.PILL_RADIUS_DP)
        addView(
            View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(dotColor)
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(CoPlayUiTokens.dp(context, 8), CoPlayUiTokens.dp(context, 8)).apply {
                marginEnd = CoPlayUiTokens.dp(context, 8)
            },
        )
        addView(
            TextView(context).apply {
                text = label
                textSize = 13f
                setTextColor(textColor)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setSingleLine(true)
            },
        )
    }

    /** Capsule chip (used for transport tag or customize action). */
    fun createTagChip(
        context: Context,
        palette: CoPlayPalette,
        label: String,
        textColor: Int = palette.secondaryText,
        fillColor: Int = palette.button,
        strokeColor: Int? = palette.outline,
        onClick: (() -> Unit)? = null,
    ): TextView = TextView(context).apply {
        text = label
        textSize = 13f
        setTextColor(textColor)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        val padH = CoPlayUiTokens.dp(context, if (onClick != null) 16 else 13)
        val padV = CoPlayUiTokens.dp(context, 6)
        setPadding(padH, padV, padH, padV)
        val shape = surfaceDrawable(context, fillColor, strokeColor, radiusDp = CoPlayUiTokens.CHIP_RADIUS_DP)
        if (onClick != null) {
            isClickable = true
            isFocusable = true
            minHeight = CoPlayUiTokens.dp(context, 42)
            background = RippleDrawable(
                ColorStateList.valueOf(palette.ripple),
                shape,
                GradientDrawable().apply {
                    setColor(Color.WHITE)
                    cornerRadius = CoPlayUiTokens.dp(context, CoPlayUiTokens.CHIP_RADIUS_DP).toFloat()
                },
            )
            foreground = focusRingDrawable(context, palette, CoPlayUiTokens.CHIP_RADIUS_DP)
            setOnClickListener { onClick() }
        } else {
            background = shape
        }
    }
}
