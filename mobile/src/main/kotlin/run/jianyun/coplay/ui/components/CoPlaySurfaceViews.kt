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

    /** Page canvas: the kit's `backgroundTop` fading down into `background`. */
    fun canvasDrawable(palette: CoPlayPalette): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(palette.backgroundTop, palette.background),
        )

    /**
     * Cockpit card: kit `surfaceTop` fading into `surface`, 1dp `border` rim.
     * No outer shadow — the kit reserves elevation for the hero card only, and an unbounded
     * ShadowLayer is expensive on the 820A GPU.
     */
    fun cockpitCardDrawable(
        context: Context,
        palette: CoPlayPalette,
        radiusDp: Int = CoPlayUiTokens.AUTOMOTIVE_CARD_RADIUS_DP,
    ): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(palette.surfaceTop, palette.surface),
    ).apply {
        cornerRadius = CoPlayUiTokens.dp(context, radiusDp).toFloat()
        setStroke(CoPlayUiTokens.dp(context, 1).coerceAtLeast(1), palette.border)
    }

    /** Metric tile / inner panel: kit `panelTop` fading into `panel`, hairline rim. */
    fun panelTileDrawable(
        context: Context,
        palette: CoPlayPalette,
        radiusDp: Int = CoPlayUiTokens.HOME_TILE_RADIUS_DP,
    ): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(palette.panelTop, palette.panel),
    ).apply {
        cornerRadius = CoPlayUiTokens.dp(context, radiusDp).toFloat()
        setStroke(CoPlayUiTokens.dp(context, 1).coerceAtLeast(1), palette.border)
    }

    /** Primary action: horizontal `accent` -> `accentEnd` satin gradient, 16dp corners. */
    fun primaryActionDrawable(
        context: Context,
        palette: CoPlayPalette,
        radiusDp: Int = CoPlayUiTokens.AUTOMOTIVE_CONTROL_RADIUS_DP,
    ): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.LEFT_RIGHT,
        intArrayOf(palette.accent, palette.accentEnd),
    ).apply {
        cornerRadius = CoPlayUiTokens.dp(context, radiusDp).toFloat()
        setStroke(CoPlayUiTokens.dp(context, 1).coerceAtLeast(1), palette.accent)
    }

    /**
     * Horizontal 6dp track with a rounded fill. Drawn directly instead of a ProgressBar so the
     * level is deterministic under Robolectric (no animator, no drawable level plumbing).
     */
    class ProgressStripView(context: Context, private val showPosition: Boolean = false) : View(context) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val trackPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private var fraction = 0f
        var fillColor: Int = Color.WHITE
            set(value) { field = value; invalidate() }
        var trackColor: Int = Color.DKGRAY
            set(value) { field = value; invalidate() }

        fun setFraction(value: Float) {
            fraction = value.coerceIn(0f, 1f)
            invalidate()
        }

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), resolveSize(CoPlayUiTokens.dp(context, 4), heightMeasureSpec))
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            val h = height.toFloat()
            val rail = if (showPosition) h * 0.45f else h
            val top = (h - rail) / 2
            val radius = rail / 2
            trackPaint.color = trackColor
            paint.color = fillColor
            canvas.drawRoundRect(0f, top, width.toFloat(), top + rail, radius, radius, trackPaint)
            val end = width * fraction
            if (end > 0f) canvas.drawRoundRect(0f, top, end, top + rail, radius, radius, paint)
            if (showPosition && width >= h) canvas.drawCircle(end.coerceIn(h / 2, width - h / 2), h / 2, h / 2, paint)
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
            danger -> ColorUtils.blendARGB(palette.panelTop, palette.danger, if (isDark) 0.28f else 0.12f)
            active -> ColorUtils.blendARGB(palette.panelTop, palette.accent, if (isDark) 0.22f else 0.10f)
            else -> palette.panelTop
        }
        val bottomFill = when {
            danger -> ColorUtils.blendARGB(palette.panel, palette.danger, if (isDark) 0.18f else 0.08f)
            active -> ColorUtils.blendARGB(palette.panel, palette.accent, if (isDark) 0.14f else 0.06f)
            else -> palette.panel
        }
        val rimColor = when {
            danger -> ColorUtils.setAlphaComponent(palette.danger, if (isDark) 0x85 else 0x62)
            active -> ColorUtils.setAlphaComponent(palette.accent, if (isDark) 0x85 else 0x60)
            else -> ColorUtils.setAlphaComponent(palette.border, if (isDark) 0xCC else 0x99)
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
            isDark -> ColorUtils.setAlphaComponent(palette.panelTop, 0x14)
            else -> palette.panel
        }
        val stroke = when {
            active -> ColorUtils.setAlphaComponent(activeColor, if (isDark) 0x55 else 0x45)
            else -> ColorUtils.setAlphaComponent(palette.border, if (isDark) 0x99 else 0x80)
        }
        return GradientDrawable().apply {
            setColor(fill)
            cornerRadius = CoPlayUiTokens.dp(context, radiusDp).toFloat()
            setStroke(CoPlayUiTokens.dp(context, 1).coerceAtLeast(1), stroke)
        }
    }

    /** Luminous gradient primary CTA background (kit `primary` -> `primaryEnd`). */
    fun primaryGradientDrawable(
        context: Context,
        palette: CoPlayPalette,
        radiusPx: Float,
    ): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.LEFT_RIGHT,
        intArrayOf(palette.accent, palette.accentEnd),
    ).apply {
        cornerRadius = radiusPx
        setStroke(CoPlayUiTokens.dp(context, 1).coerceAtLeast(1), palette.accent)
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
        icons: List<Int> = emptyList(),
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
        if (automotive) {
            track.background = null
            track.setPadding(0, 0, 0, 0)
        }
        val buttons = mutableListOf<CoPlayButton>()
        fun select(index: Int) {
            buttons.forEachIndexed { idx, btn ->
                val active = idx == index
                btn.isSelected = active
                if (automotive) {
                    btn.setTextColor(if (active) palette.accent else palette.primaryText)
                    btn.background = CoPlayArtwork.settingsRowSurface(context, palette, selected = active)
                    val iconRes = if (active) run.jianyun.coplay.R.drawable.ic_cp_check else icons.getOrNull(idx)
                    val icon = iconRes?.let { context.getDrawable(it)?.mutate() }?.apply {
                        val size = CoPlayUiTokens.dp(context, CoPlayUiTokens.INLINE_ICON_DP)
                        setBounds(0, 0, size, size)
                        setTint(if (active) palette.accent else palette.primaryText)
                    }
                    btn.setCompoundDrawablesRelative(icon, null, null, null)
                    btn.compoundDrawablePadding = CoPlayUiTokens.dp(context, CoPlayUiTokens.CONTROL_GAP_DP)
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
                        button.compoundPaddingLeft + button.compoundPaddingRight <= itemWidth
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
