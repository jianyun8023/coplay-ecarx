package run.jianyun.coplay

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View

private const val BAR_HEIGHT = 54f
private const val BOTTOM_BAR_TOP = 620f
private const val EDGE_GAP = 18f
internal const val CLUSTER_GUIDANCE_TOP = BOTTOM_BAR_TOP - EDGE_GAP - BAR_HEIGHT

internal class ClusterGuidanceStripView(context: Context) : View(context) {
    var content: ClusterGuidanceStrip.Line? = null
        set(value) {
            if (field == value) return
            field = value
            rebuild()
            invalidate()
        }

    var night: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            rebuild()
            invalidate()
        }

    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val wash = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val drop = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bar = RectF()
    private val layer = RectF()
    private var label = ""
    private var baseline = 0f
    private var radius = 0f
    private var unit = 1f

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        rebuild()
    }

    private fun rebuild() {
        val line = content ?: return
        if (width <= 0 || height <= 0) return
        unit = width / PANEL_WIDTH
        val palette = if (night) NIGHT_GLASS else DAY_GLASS
        text.color = palette.ink
        text.textSize = TEXT_SIZE * unit
        label = line.text
        val pad = HORIZONTAL_PADDING * unit
        val barHeight = BAR_HEIGHT * unit
        radius = barHeight / 2f
        val right = (RIGHT_MENU_LEFT - EDGE_GAP) * unit
        val bottom = (BOTTOM_BAR_TOP - EDGE_GAP) * unit
        val widthPx = text.measureText(label) + 2 * pad
        bar.set(right - widthPx, bottom - barHeight, right, bottom)
        val metrics = text.fontMetrics
        baseline = bar.centerY() - (metrics.ascent + metrics.descent) / 2f

        wash.shader = LinearGradient(
            bar.left, bar.top, bar.left, bar.bottom,
            intArrayOf(palette.washTop, palette.washMid, palette.washBottom),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        sheen.shader = LinearGradient(
            bar.left, bar.top, bar.left + bar.width() * 0.65f, bar.top + bar.height() * 0.9f,
            palette.sheen, 0x00FFFFFF, Shader.TileMode.CLAMP,
        )
        rim.shader = LinearGradient(
            bar.left, bar.top, bar.right, bar.bottom,
            palette.rimNear, palette.rimFar, Shader.TileMode.CLAMP,
        )
        rim.strokeWidth = 1.5f * unit
    }

    override fun onDraw(canvas: Canvas) {
        if (content == null || bar.isEmpty) return

        for (step in SHADOW_STEPS downTo 1) {
            val grow = step * 2.4f * unit
            layer.set(bar)
            layer.inset(-grow, -grow)
            layer.offset(0f, SHADOW_OFFSET * unit)
            drop.color = SHADOW_ALPHA[step - 1] shl 24
            canvas.drawRoundRect(layer, radius + grow, radius + grow, drop)
        }

        canvas.drawRoundRect(bar, radius, radius, wash)
        canvas.drawRoundRect(bar, radius, radius, sheen)
        canvas.drawRoundRect(bar, radius, radius, rim)
        canvas.drawText(label, bar.left + HORIZONTAL_PADDING * unit, baseline, text)
    }

    private class Palette(
        val washTop: Int,
        val washMid: Int,
        val washBottom: Int,
        val sheen: Int,
        val rimNear: Int,
        val rimFar: Int,
        val ink: Int,
    )

    private companion object {
        const val PANEL_WIDTH = 1920f
        const val HORIZONTAL_PADDING = 30f
        const val TEXT_SIZE = 29f
        const val RIGHT_MENU_LEFT = 1730f
        const val SHADOW_STEPS = 3
        const val SHADOW_OFFSET = 5f
        val SHADOW_ALPHA = intArrayOf(0x14, 0x0E, 0x08)

        val DAY_GLASS = Palette(
            washTop = 0x66FFFFFF,
            washMid = 0x3AFFFFFF,
            washBottom = 0x22FFFFFF,
            sheen = 0x40FFFFFF,
            rimNear = 0xFFFFFFFF.toInt(),
            rimFar = 0x26FFFFFF,
            ink = 0xF00B0B0F.toInt(),
        )

        val NIGHT_GLASS = Palette(
            washTop = 0x4D000000,
            washMid = 0x38000000,
            washBottom = 0x4D000000,
            sheen = 0x24FFFFFF,
            rimNear = 0xB8FFFFFF.toInt(),
            rimFar = 0x1FFFFFFF,
            ink = 0xF2FFFFFF.toInt(),
        )
    }
}
