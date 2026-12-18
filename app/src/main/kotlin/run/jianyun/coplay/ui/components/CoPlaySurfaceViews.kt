package run.jianyun.coplay.ui.components

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.isNotEmpty
import run.jianyun.coplay.CoPlayButton
import run.jianyun.coplay.CoPlayButtonKind
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.ui.tokens.CoPlayTokens.DarkMaterial
import run.jianyun.coplay.ui.tokens.CoPlayUiTokens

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

    fun canvasDrawable(palette: CoPlayPalette): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(if (palette.systemBarIconsAreDark) palette.backgroundTop else palette.background, palette.background),
        )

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

    fun panelTileDrawable(
        context: Context,
        palette: CoPlayPalette,
        radiusDp: Int = CoPlayUiTokens.HOME_TILE_RADIUS_DP,
    ): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(palette.panelTop, palette.panel),
    ).apply {
        cornerRadius = CoPlayUiTokens.dp(context, radiusDp).toFloat()
        setStroke(
            CoPlayUiTokens.dp(context, 1).coerceAtLeast(1),
            if (palette.systemBarIconsAreDark) palette.border else ColorUtils.setAlphaComponent(palette.border, DarkMaterial.insetBorderAlpha),
        )
    }

    fun secondaryActionDrawable(context: Context, palette: CoPlayPalette, radiusDp: Int): GradientDrawable =
        surfaceDrawable(context, palette.button, palette.border, radiusDp).apply {
            if (!palette.systemBarIconsAreDark) {
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
                colors = intArrayOf(DarkMaterial.secondaryTop, palette.button)
            }
        }

    fun primaryActionDrawable(
        context: Context,
        palette: CoPlayPalette,
        radiusDp: Int = CoPlayUiTokens.AUTOMOTIVE_CONTROL_RADIUS_DP,
    ): GradientDrawable = primaryGradientDrawable(context, palette, CoPlayUiTokens.dpf(context, radiusDp.toFloat()))

    class ProgressStripView @JvmOverloads constructor(
        context: Context,
        attrs: AttributeSet? = null,
        defStyleAttr: Int = 0,
    ) : View(context, attrs, defStyleAttr) {
        constructor(context: Context, showPosition: Boolean) : this(context, null, 0) {
            this.showPosition = showPosition
        }

        private var showPosition = false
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

    fun primaryGradientDrawable(
        context: Context,
        palette: CoPlayPalette,
        radiusPx: Float,
    ): GradientDrawable = GradientDrawable(
        if (palette.systemBarIconsAreDark) GradientDrawable.Orientation.LEFT_RIGHT else GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(if (palette.systemBarIconsAreDark) palette.accent else DarkMaterial.primaryTop, palette.accentEnd),
    ).apply {
        cornerRadius = radiusPx
        setStroke(CoPlayUiTokens.dp(context, 1).coerceAtLeast(1), if (palette.systemBarIconsAreDark) palette.accent else palette.accentEnd)
    }

    fun stateSurface(
        context: Context,
        disabled: Drawable,
        enabled: Drawable,
        radiusDp: Int,
    ): StateListDrawable {
        val radius = CoPlayUiTokens.dpf(context, radiusDp.toFloat())
        return object : StateListDrawable() {
            init {
                addState(intArrayOf(-android.R.attr.state_enabled), disabled)
                addState(intArrayOf(), enabled)
            }

            override fun getOutline(outline: Outline) = outline.setRoundRect(bounds, radius)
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

    private class AutomotiveSegmentTrack(context: Context) : LinearLayout(context) {
        private val gap = CoPlayUiTokens.dp(context, CoPlayUiTokens.CONTROL_GAP_DP)
        private val minimum = CoPlayUiTokens.dp(context, CoPlayUiTokens.HIT_TARGET_DP)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (isNotEmpty()) {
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
                applyAutomotiveText(AutomotiveText.DETAIL)
                setTextColor(textColor)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setSingleLine(true)
            },
        )
    }
}
