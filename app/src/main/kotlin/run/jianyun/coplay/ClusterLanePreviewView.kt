package run.jianyun.coplay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import run.jianyun.coplay.hud.LaneVisionPreview

internal class ClusterLanePreviewView(context: Context) : View(context) {
    private var content: LaneVisionPreview? = null
    private var image: Bitmap? = null
    private var label = ""
    private val imageArea = RectF()
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x479AB9CE
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val surface = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE614202C.toInt() }
    private val divider = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33B9D9EB }
    private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFEEFAFF.toInt()
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = 24f
    }
    private val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
        textSize = 13f
    }
    private val arrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.7f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    fun setPreview(preview: LaneVisionPreview?) {
        if (preview === content) return
        content = preview
        image = preview?.let { Bitmap.createBitmap(it.pixels, it.width, it.height, Bitmap.Config.ARGB_8888) }
        label = preview?.let { context.getString(R.string.cluster_lane_preview_count, it.lanes.size) }.orEmpty()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val preview = content ?: return
        val crop = image ?: return
        val unit = minOf(width / PANEL_WIDTH, height / PANEL_HEIGHT)
        if (unit <= 0f) return

        val base = canvas.save()
        canvas.translate((width - PANEL_WIDTH * unit) / 2f, (height - PANEL_HEIGHT * unit) / 2f)
        canvas.scale(unit, unit)
        canvas.drawRoundRect(CARD, 16f, 16f, surface)
        canvas.drawRoundRect(CARD, 16f, 16f, border)
        canvas.drawText(label, CARD.left + 16f, CARD.top + 32f, text)

        val cropScale = minOf(CROP_WIDTH / crop.width, CROP_HEIGHT / crop.height)
        val cropWidth = crop.width * cropScale
        val cropHeight = crop.height * cropScale
        imageArea.set(CARD.centerX() - cropWidth / 2f, CROP_CENTER_Y - cropHeight / 2f,
            CARD.centerX() + cropWidth / 2f, CROP_CENTER_Y + cropHeight / 2f)
        canvas.drawBitmap(crop, null, imageArea, imagePaint)

        val rowWidth = CARD.width() - 30f
        val laneWidth = minOf(68f, rowWidth / preview.lanes.size)
        val left = CARD.centerX() - laneWidth * preview.lanes.size / 2f
        for ((index, lane) in preview.lanes.withIndex()) {
            val x = left + laneWidth * index
            if (index != 0) canvas.drawLine(x, 437f, x, 490f, divider)
            val translated = canvas.save()
            canvas.translate(x + laneWidth / 2f, 459f)
            val scale = minOf(1f, laneWidth / 43f)
            canvas.scale(scale, scale)
            if (lane.directions == 0) {
                badge.color = if (lane.recommended) HIGHLIGHT else INACTIVE
                canvas.drawText("#${lane.iconId}", 0f, 5f, badge)
            } else {
                for (direction in DIRECTIONS) {
                    if (lane.directions and direction != 0 && lane.highlighted and direction == 0) {
                        drawArrow(canvas, direction, INACTIVE)
                    }
                }
                for (direction in DIRECTIONS) {
                    if (lane.directions and lane.highlighted and direction != 0) {
                        drawArrow(canvas, direction, HIGHLIGHT)
                    }
                }
            }
            canvas.restoreToCount(translated)
        }
        canvas.restoreToCount(base)
    }

    private fun drawArrow(canvas: Canvas, direction: Int, color: Int) {
        path.reset()
        path.moveTo(0f, 19f)
        when (direction) {
            LEFT -> {
                path.lineTo(0f, 1f)
                path.quadTo(0f, -8f, -8f, -8f)
                path.lineTo(-17f, -8f)
                path.moveTo(-11f, -14f)
                path.lineTo(-17f, -8f)
                path.lineTo(-11f, -2f)
            }
            RIGHT -> {
                path.lineTo(0f, 1f)
                path.quadTo(0f, -8f, 8f, -8f)
                path.lineTo(17f, -8f)
                path.moveTo(11f, -14f)
                path.lineTo(17f, -8f)
                path.lineTo(11f, -2f)
            }
            STRAIGHT -> {
                path.lineTo(0f, -20f)
                path.moveTo(-6f, -14f)
                path.lineTo(0f, -20f)
                path.lineTo(6f, -14f)
            }
            UTURN -> {
                path.lineTo(0f, -7f)
                path.cubicTo(0f, -25f, -17f, -25f, -17f, -7f)
                path.lineTo(-17f, 7f)
                path.moveTo(-21f, 1f)
                path.lineTo(-17f, 7f)
                path.lineTo(-13f, 1f)
            }
        }
        arrow.color = color
        canvas.drawPath(path, arrow)
    }

    private companion object {
        val CARD = RectF(1340f, 316f, 1702f, 503f)
        const val PANEL_WIDTH = 1920f
        const val PANEL_HEIGHT = 720f
        const val CROP_WIDTH = 330f
        const val CROP_HEIGHT = 64f
        const val CROP_CENTER_Y = 395f
        const val LEFT = 1
        const val STRAIGHT = 2
        const val RIGHT = 4
        const val UTURN = 8
        val DIRECTIONS = intArrayOf(LEFT, STRAIGHT, RIGHT, UTURN)
        val INACTIVE = 0xFF8495A5.toInt()
        val HIGHLIGHT = 0xFF62E8CA.toInt()
    }
}
