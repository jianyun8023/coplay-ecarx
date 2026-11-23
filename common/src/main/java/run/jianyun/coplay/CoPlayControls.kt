// SPDX-License-Identifier: AGPL-3.0-only
// UI copy and visual language adapted from DiAuto. See docs/THIRD_PARTY_NOTICES.md.
package run.jianyun.coplay

import android.annotation.SuppressLint
import android.content.Context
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
import android.view.Gravity
import android.widget.*
import run.jianyun.coplay.host.R
import kotlin.math.roundToInt

internal const val VALUE_SEPARATOR = " · "

@SuppressLint("AppCompatCustomView")
internal class SettingsSearchEditText(context: android.content.Context) : EditText(context) {
    private val glyphBounds = android.graphics.Rect()
    private var measuredHint: String? = null
    private var measuredHintHeight = -1
    private var measuredHintTextSize = -1f
    private var measuredHintBaseline = 0

    override fun onDraw(canvas: android.graphics.Canvas) {
        val value: CharSequence = if (text.isNullOrEmpty()) hint ?: "" else text
        val drawingBaseline = if (text.isNullOrEmpty() && value.isNotEmpty()) hintBaseline(value) else baseline
        val offset = if (baseline >= 0) {
            val contentCentre = paddingTop + (height - paddingTop - paddingBottom) / 2f
            contentCentre - alignedTextCentreY(this, value, glyphBounds, drawingBaseline)
        } else 0f
        // Text, selection and cursor move together.
        val checkpoint = canvas.save()
        canvas.translate(0f, offset)
        super.onDraw(canvas)
        canvas.restoreToCount(checkpoint)
    }

    /**
     * TextView.baseline describes the editable layout, even while it draws a hint, and a hint in
     * a fallback font can sit differently. Measured once per hint, height and text size rather
     * than on every frame of the blinking cursor.
     */
    private fun hintBaseline(value: CharSequence): Int {
        if (value.toString() != measuredHint || height != measuredHintHeight || paint.textSize != measuredHintTextSize) {
            // The editor scrolls horizontally rather than wrapping: lay the hint out on one line.
            val hintWidth = maxOf(
                (width - compoundPaddingLeft - compoundPaddingRight).coerceAtLeast(1),
                kotlin.math.ceil(android.text.Layout.getDesiredWidth(value, paint).toDouble()).toInt(),
            )
            val hintLayout = android.text.StaticLayout.Builder.obtain(value, 0, value.length, paint, hintWidth)
                .setMaxLines(1).setIncludePad(includeFontPadding).apply {
                    if (Build.VERSION.SDK_INT >= 28) setUseLineSpacingFromFallbacks(isFallbackLineSpacing)
                }.build()
            measuredHintBaseline = extendedPaddingTop +
                ((height - extendedPaddingTop - extendedPaddingBottom - hintLayout.height).coerceAtLeast(0) / 2) +
                hintLayout.getLineBaseline(0)
            measuredHint = value.toString()
            measuredHintHeight = height
            measuredHintTextSize = paint.textSize
        }
        return measuredHintBaseline
    }
}

@SuppressLint("AppCompatCustomView")
internal class HeaderTitleView(context: android.content.Context) : TextView(context) {
    private val glyphBounds = android.graphics.Rect()

    override fun onDraw(canvas: android.graphics.Canvas) {
        val value = text.toString()
        paint.getTextBounds(value, 0, value.length, glyphBounds)
        val checkpoint = canvas.save()
        if (layout?.lineCount == 1 && !glyphBounds.isEmpty && baseline >= 0) {
            val textCentre = alignedTextCentreY(this, value, glyphBounds)
            val contentCentre = paddingTop + (height - paddingTop - paddingBottom) / 2f
            canvas.translate(0f, contentCentre - textCentre)
        }
        super.onDraw(canvas)
        canvas.restoreToCount(checkpoint)
    }
}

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
    private val glyphBounds = android.graphics.Rect()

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
            CoPlaySurfaceViews.automotiveRipple(context, palette, palette.panel,
                stroke = palette.border, radiusDp = radius)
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

    fun textAlignmentCentreY(): Float {
        return alignedTextCentreY(this, text, glyphBounds)
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        val choiceTitle = titleLayout
        val choiceValue = valueLayout
        if (choiceTitle != null && choiceValue != null) {
            drawChoice(canvas, choiceTitle, choiceValue)
            return
        }
        var offset = contentOffsetY
        if (alignVisibleGlyphs) {
            offset = 0f
            // Wrapped labels keep Android's multiline layout. Measure single-line labels
            // on every draw so changing a setting value also updates its visual centre.
            if (layout?.lineCount == 1 && baseline >= 0) {
                val textCentre = textAlignmentCentreY()
                val contentCentre = paddingTop + (height - paddingTop - paddingBottom) / 2f
                offset = contentCentre - textCentre
            }
            // The chevron is already centred by TextView; compensate for the text shift.
            compoundDrawablesRelative.filterNotNull().forEach { drawable ->
                val bounds = drawable.bounds
                val top = -offset.roundToInt()
                drawable.setBounds(bounds.left, top, bounds.right, top + bounds.height())
            }
        }
        val checkpoint = canvas.save()
        canvas.translate(0f, offset)
        super.onDraw(canvas)
        canvas.restoreToCount(checkpoint)
    }

    override fun setText(text: CharSequence?, type: BufferType?) {
        val split = if (action) -1 else text?.indexOf(VALUE_SEPARATOR) ?: -1
        if (text == null || split <= 0 || automotiveStyled) {
            super.setText(text, type)
            gravity = Gravity.CENTER
            setCompoundDrawablesRelative(null, null, null, null)
            return
        }
        val styled = android.text.SpannableString(text).apply {
            setSpan(android.text.style.ForegroundColorSpan(muted), split, text.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        super.setText(styled, BufferType.SPANNABLE)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
            context.getDrawable(R.drawable.ic_dp_chevron)?.mutate()?.apply { setTint(accent) }, null)
    }
}
private fun alignedTextCentreY(
    view: TextView,
    text: CharSequence,
    bounds: android.graphics.Rect,
    drawingBaseline: Int = view.baseline,
): Float {
    if (usesChineseGlyphAlignment(view.resources.configuration.locales[0].language, text)) {
        val value = text.toString()
        view.paint.getTextBounds(value, 0, value.length, bounds)
        return drawingBaseline + (bounds.top + bounds.bottom) / 2f
    }
    // Keep the baseline stable when labels contain descenders or accents.
    val metrics = view.paint.fontMetrics
    return drawingBaseline + (metrics.ascent + metrics.descent) / 2f
}

internal fun usesChineseGlyphAlignment(language: String, text: CharSequence): Boolean {
    return language == "zh" && text.isNotBlank() &&
        text.none { it in 'A'..'Z' || it in 'a'..'z' }
}
