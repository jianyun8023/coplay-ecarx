// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.annotation.SuppressLint
import android.os.Build
import android.graphics.Canvas
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.content.res.ColorStateList
import android.util.TypedValue
import run.jianyun.coplay.ui.components.AutomotiveText
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.tokens.CoPlayTokens
import run.jianyun.coplay.ui.components.CoPlayUiTokens as Tokens
import run.jianyun.coplay.ui.components.applyAutomotiveText
import android.widget.Button

internal const val VALUE_SEPARATOR = " · "

/**
 * Text in the "Title · Value" form opens a choice, so it reads as a setting row:
 * start-aligned, muted value, chevron. Any other text stays a centred action button.
 * The plain text is unchanged, so callers and tests keep matching "Title · Value".
 */
@SuppressLint("AppCompatCustomView")
internal class SettingButton(
    context: android.content.Context,
    private val muted: Int,
    private val accent: Int,
    private val primary: Boolean,
) : Button(context) {
    var action = false
    var contentOffsetY = 0f
    var alignVisibleGlyphs = true

    private var automotivePalette: CoPlayPalette? = null
    private var titleLayout: StaticLayout? = null
    private var valueLayout: StaticLayout? = null
    private var stacked = false
    val automotiveStyled: Boolean get() = automotivePalette != null

    internal fun applyAutomotiveStyle(palette: CoPlayPalette, header: Boolean = false) {
        if (automotiveStyled) return
        automotivePalette = palette
        val inset = Tokens.dp(context, if (header) Tokens.AUTOMOTIVE_GAP_DP else Tokens.AUTOMOTIVE_INSET_DP)
        val paddingY = Tokens.dp(context, Tokens.COMPACT_GAP_DP)
        minHeight = Tokens.dp(context, if (header) Tokens.HIT_TARGET_DP else Tokens.SETTINGS_ROW_MIN_HEIGHT_DP)
        minimumHeight = minHeight
        minWidth = Tokens.dp(context, Tokens.HIT_TARGET_DP)
        minimumWidth = minWidth
        setSingleLine(false)
        ellipsize = null
        alignVisibleGlyphs = false
        applyAutomotiveText(AutomotiveText.ACTION)
        val color = if (primary) palette.onAccent else palette.primaryText
        setTextColor(ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(if (primary) color else palette.automotiveSecondaryText, color),
        ))
        val radius = if (header) CoPlayTokens.Radius.pill else CoPlayTokens.Radius.inner
        background = if (primary) {
            android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(palette.ripple),
                CoPlaySurfaceViews.primaryActionDrawable(context, palette, radius), null)
        } else {
            if (header) CoPlaySurfaceViews.automotiveRipple(context, palette, palette.panel,
                stroke = palette.border, radiusDp = radius)
            else run.jianyun.coplay.ui.components.CoPlayArtwork.settingsRowSurface(context, palette)
        }
        foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette, radius)
        setPaddingRelative(inset, paddingY, inset, paddingY)
        // Native text is retained for accessibility and for clients that update a choice in place.
        if (!header) setText(text, BufferType.NORMAL)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val palette = automotivePalette
        val split = if (action || primary) -1 else text?.indexOf(VALUE_SEPARATOR) ?: -1
        if (palette == null || split <= 0) {
            titleLayout = null
            valueLayout = null
            return
        }
        val title = text.subSequence(0, split)
        val value = text.subSequence(split + VALUE_SEPARATOR.length, text.length)
        val gap = Tokens.dp(context, Tokens.AUTOMOTIVE_GAP_DP)
        val width = (measuredWidth - paddingStart - paddingEnd).coerceAtLeast(1)
        val titlePaint = TextPaint(paint).apply { color = currentTextColor }
        val valuePaint = TextPaint(paint).apply {
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, AutomotiveText.CURRENT_VALUE.sp, resources.displayMetrics)
            color = palette.automotiveSecondaryText
        }
        val valueWidth = kotlin.math.ceil(Layout.getDesiredWidth(value, valuePaint).toDouble()).toInt().coerceAtLeast(1)
        val titleWidth = kotlin.math.ceil(Layout.getDesiredWidth(title, titlePaint).toDouble()).toInt()
        // Preserve two columns at ordinary widths; stack long labels/value rather than squeeze
        // each into a narrow column. The readable value still aligns with the trailing edge.
        stacked = (width - gap - valueWidth) < minOf(titleWidth, Tokens.dp(context, Tokens.SETTINGS_CHOICE_TEXT_MIN_WIDTH_DP)) ||
            valueWidth > width * 0.45f
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        titleLayout = settingTextLayout(title, titlePaint, if (stacked) width else width - valueWidth - gap, alignRight = rtl)
        valueLayout = settingTextLayout(value, valuePaint, if (stacked) width else valueWidth, alignRight = !rtl)
        val desired = paddingTop + paddingBottom + choiceHeight()
        setMeasuredDimension(measuredWidthAndState, resolveSize(maxOf(suggestedMinimumHeight, desired), heightMeasureSpec))
    }

    private fun settingTextLayout(text: CharSequence, paint: TextPaint, width: Int, alignRight: Boolean): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(1))
            // Absolute coordinates below mirror the start/end padding. Neutral digits/punctuation
            // use the same base direction as the other supported English/Chinese strings.
            .setTextDirection(android.text.TextDirectionHeuristics.LTR)
            .setAlignment(if (alignRight) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(true)
            .setLineSpacing(lineSpacingExtra, 1f)
            .apply { if (Build.VERSION.SDK_INT >= 28) setUseLineSpacingFromFallbacks(true) }
            .build()

    private fun choiceHeight(): Int {
        val titleHeight = titleLayout?.height ?: 0
        val valueHeight = valueLayout?.height ?: 0
        return if (stacked) titleHeight + valueHeight + Tokens.dp(context, Tokens.COMPACT_GAP_DP)
        else maxOf(titleHeight, valueHeight)
    }

    private fun drawChoice(canvas: Canvas, title: StaticLayout, value: StaticLayout) {
        val top = paddingTop + ((height - paddingTop - paddingBottom - choiceHeight()) / 2f).coerceAtLeast(0f)
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val offsetTitle = if (rtl) width - paddingRight - title.width else paddingLeft
        val offsetValue = if (rtl) paddingLeft else width - paddingRight - value.width
        title.paint.color = currentTextColor
        canvas.save()
        canvas.translate(offsetTitle.toFloat(), if (stacked) top else top + (choiceHeight() - title.height) / 2f)
        title.draw(canvas)
        canvas.restore()
        canvas.save()
        val valueTop = if (stacked) top + title.height + Tokens.dp(context, Tokens.COMPACT_GAP_DP)
        else top + (choiceHeight() - value.height) / 2f
        canvas.translate(offsetValue.toFloat(), valueTop)
        value.draw(canvas)
        canvas.restore()
    }

    override fun onDraw(canvas: Canvas) {
        val title = titleLayout
        val value = valueLayout
        if (title != null && value != null) {
            drawChoice(canvas, title, value)
        } else {
            val shift = when {
                !alignVisibleGlyphs -> contentOffsetY
                lineCount != 1 -> 0f
                else -> (height + compoundPaddingTop - compoundPaddingBottom) * 0.5f - textAlignmentCentreY()
            }
            drawAlignedContent(canvas, shift, compensateIcons = alignVisibleGlyphs) { super.onDraw(canvas) }
        }
    }

    private val textInk = android.graphics.Rect()

    fun textAlignmentCentreY(): Float =
        baseline + textMidpointFromBaseline(text, textInk)

    override fun setText(value: CharSequence?, type: android.widget.TextView.BufferType?) {
        val divider = if (action || automotiveStyled) -1 else value?.indexOf(" · ") ?: -1
        if (divider <= 0 || value == null) {
            gravity = android.view.Gravity.CENTER
            setCompoundDrawablesRelative(null, null, null, null)
            super.setText(value, type)
            return
        }

        val formatted = android.text.SpannableString(value)
        formatted.setSpan(
            android.text.style.ForegroundColorSpan(muted), divider, formatted.length,
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        val arrow = context.getDrawable(R.drawable.ic_dp_chevron)?.mutate()?.apply { setTint(accent) }
        gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, arrow, null)
        super.setText(formatted, type)
    }
}
