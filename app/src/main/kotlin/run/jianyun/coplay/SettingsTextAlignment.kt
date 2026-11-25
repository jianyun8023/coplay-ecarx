// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.text.Layout
import android.text.StaticLayout
import android.view.Gravity
import android.widget.EditText
import android.widget.TextView
import kotlin.math.ceil
import kotlin.math.roundToInt

internal fun usesChineseGlyphAlignment(language: String, text: CharSequence): Boolean =
    language.equals("zh", ignoreCase = true) && text.isNotBlank() &&
        text.none { it in 'a'..'z' || it in 'A'..'Z' }

/** Distance from the baseline to the middle of the visible text, in canvas coordinates. */
internal fun TextView.textMidpointFromBaseline(value: CharSequence, bounds: Rect): Float {
    val display = value.toString()
    paint.getTextBounds(display, 0, display.length, bounds)
    if (!bounds.isEmpty && usesChineseGlyphAlignment(resources.configuration.locales[0].language, value)) {
        return bounds.exactCenterY()
    }
    return (paint.ascent() + paint.descent()) * 0.5f
}

/** Keep relative icons stationary while the framework draws the text, highlight, and caret. */
internal inline fun TextView.drawAlignedContent(
    canvas: Canvas,
    shift: Float,
    compensateIcons: Boolean = true,
    draw: () -> Unit,
) {
    if (shift == 0f) {
        draw()
        return
    }
    val checkpoint = canvas.save()
    canvas.translate(0f, shift)
    val icons = if (compensateIcons) compoundDrawablesRelative else null
    val start = icons?.get(0)
    val end = icons?.get(2)
    val undo = -shift.roundToInt()
    start?.bounds?.offset(0, undo)
    if (end !== start) end?.bounds?.offset(0, undo)
    draw()
    start?.bounds?.offset(0, -undo)
    if (end !== start) end?.bounds?.offset(0, -undo)
    canvas.restoreToCount(checkpoint)
}

// The header sets its own typeface and aligns it to the platform TextView baseline.
@SuppressLint("AppCompatCustomView")
internal class HeaderTitleView(context: Context) : TextView(context) {
    private val ink = Rect()

    override fun onDraw(canvas: Canvas) {
        if (lineCount != 1 || text.isBlank()) {
            super.onDraw(canvas)
            return
        }
        val midpoint = textMidpointFromBaseline(text, ink)
        val target = (height + compoundPaddingTop - compoundPaddingBottom) * 0.5f
        val shift = if (ink.isEmpty) 0f else target - baseline - midpoint
        drawAlignedContent(canvas, shift) { super.onDraw(canvas) }
    }
}

// The locally styled search field draws the platform hint, selection and caret together.
@SuppressLint("AppCompatCustomView")
internal class SettingsSearchEditText(context: Context) : EditText(context) {
    private val ink = Rect()
    private var singleLineHint: StaticLayout? = null
    private var sourceLayout: Layout? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        singleLineHint = null
    }

    override fun onDraw(canvas: Canvas) {
        val showingHint = text.isNullOrEmpty()
        val visible = if (showingHint) hint else text
        if (lineCount != 1 || visible.isNullOrBlank()) {
            super.onDraw(canvas)
            return
        }

        val availableHeight = height - compoundPaddingTop - compoundPaddingBottom
        val displayBaseline = if (showingHint) {
            // The editable layout describes an empty line. Its metrics can differ from the hint's
            // when Android selects a fallback CJK font.
            val hintLayout = singleLineHint?.takeIf { it.text === visible && sourceLayout === layout } ?: run {
                val measured = ceil(Layout.getDesiredWidth(visible, paint).toDouble()).toInt()
                val lineWidth = maxOf(1, measured, width - compoundPaddingLeft - compoundPaddingRight)
                StaticLayout.Builder.obtain(visible, 0, visible.length, paint, lineWidth)
                    .setMaxLines(1)
                    .setIncludePad(includeFontPadding)
                    .setUseLineSpacingFromFallbacks(isFallbackLineSpacing)
                    .build().also {
                        singleLineHint = it
                        sourceLayout = layout
                    }
            }
            val free = (availableHeight - hintLayout.height).coerceAtLeast(0)
            val top = when (gravity and Gravity.VERTICAL_GRAVITY_MASK) {
                Gravity.BOTTOM -> free
                Gravity.CENTER_VERTICAL -> free / 2
                else -> 0
            }
            compoundPaddingTop + top + hintLayout.getLineBaseline(0)
        } else {
            baseline
        }
        val center = displayBaseline + textMidpointFromBaseline(visible, ink)
        drawAlignedContent(canvas, compoundPaddingTop + availableHeight * 0.5f - center) { super.onDraw(canvas) }
    }
}
