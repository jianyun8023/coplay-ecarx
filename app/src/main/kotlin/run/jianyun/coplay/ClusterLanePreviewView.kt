package run.jianyun.coplay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import run.jianyun.coplay.hud.LaneVisionPreview
import run.jianyun.coplay.hud.LaneVisionStatus

internal const val CLUSTER_LANE_PREVIEW_TOP = 286f

internal class ClusterLanePreviewView(context: Context) : View(context) {
    private var content: LaneVisionStatus? = null
    private var image: Bitmap? = null
    private var label = ""
    private var detail = ""
    private var sampling = ""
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
    private val statusText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFB9D9EB.toInt()
        textSize = 17f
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
    private val compactCard = RectF()
    private var junctionBottom: Float? = null

    fun setJunctionBottom(bottom: Float?) {
        if (bottom == junctionBottom) return
        junctionBottom = bottom
        invalidate()
    }

    fun setPreview(status: LaneVisionStatus?) {
        if (status == content) return
        if (status?.preview !== content?.preview) {
            image = status?.preview?.let { Bitmap.createBitmap(it.pixels, it.width, it.height, Bitmap.Config.ARGB_8888) }
        }
        content = status
        label = when (status?.state) {
            null -> ""
            LaneVisionStatus.State.WAITING_SESSION -> context.getString(R.string.cluster_lane_waiting_session)
            LaneVisionStatus.State.WAITING_ROUTE -> context.getString(R.string.cluster_lane_waiting_route)
            LaneVisionStatus.State.UNSUPPORTED_SOURCE -> context.getString(R.string.cluster_lane_unsupported_source)
            LaneVisionStatus.State.WAITING_VIDEO -> context.getString(R.string.cluster_lane_waiting_video)
            LaneVisionStatus.State.WAITING_SAMPLE -> context.getString(R.string.cluster_lane_waiting_sample)
            LaneVisionStatus.State.CAPTURE_UNAVAILABLE -> context.getString(R.string.cluster_lane_capture_unavailable)
            LaneVisionStatus.State.SEARCHING -> context.getString(R.string.cluster_lane_searching)
            LaneVisionStatus.State.CONFIRMING -> context.getString(R.string.cluster_lane_confirming, status.matchingFrames, status.requiredFrames)
            LaneVisionStatus.State.CONFIRMED -> context.getString(R.string.cluster_lane_preview_count, status.confirmedLanes)
            LaneVisionStatus.State.STALLED -> context.getString(R.string.cluster_lane_stalled)
        }
        detail = when (status?.reason) {
            null, LaneVisionStatus.Reason.NONE -> ""
            LaneVisionStatus.Reason.FRAME_UNAVAILABLE -> context.getString(R.string.cluster_lane_frame_unavailable)
            LaneVisionStatus.Reason.NO_STRIP -> context.getString(R.string.cluster_lane_no_strip)
            LaneVisionStatus.Reason.REJECTED -> context.getString(R.string.cluster_lane_rejected)
            LaneVisionStatus.Reason.UNSUPPORTED_LANE -> context.getString(R.string.cluster_lane_unsupported_lane)
            LaneVisionStatus.Reason.CANDIDATE_CHANGED -> context.getString(R.string.cluster_lane_candidate_changed)
            LaneVisionStatus.Reason.OCCLUDED -> context.getString(R.string.cluster_lane_occluded)
            LaneVisionStatus.Reason.IMAGE_READER -> context.getString(R.string.cluster_lane_image_reader)
            LaneVisionStatus.Reason.INVALID_TIMESTAMP -> context.getString(R.string.cluster_lane_invalid_timestamp)
        }
        sampling = status?.frameAgeMs?.let { context.getString(R.string.cluster_lane_sample_age, it) }.orEmpty()
        contentDescription = listOf(label, detail, sampling).filter { it.isNotEmpty() }.joinToString("\n")
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val status = content ?: return
        val preview = status.preview
        val crop = image
        val unit = minOf(width / PANEL_WIDTH, height / PANEL_HEIGHT)
        if (unit <= 0f) return

        val base = canvas.save()
        canvas.translate((width - PANEL_WIDTH * unit) / 2f, (height - PANEL_HEIGHT * unit) / 2f)
        canvas.scale(unit, unit)
        val junction = junctionBottom
        if (junction != null) {
            drawCompact(canvas, junction, if (crop == null) null else preview)
            canvas.restoreToCount(base)
            return
        }
        val card = if (crop == null) STATUS_CARD else CARD
        canvas.drawRoundRect(card, 16f, 16f, surface)
        canvas.drawRoundRect(card, 16f, 16f, border)
        canvas.drawText(label, CARD.left + 16f, CARD.top + 32f, text)
        canvas.drawText(TextUtils.ellipsize(detail, statusText, CROP_WIDTH, TextUtils.TruncateAt.END).toString(),
            CARD.left + 16f, CARD.top + 56f, statusText)
        canvas.drawText(sampling, CARD.left + 16f, CARD.top + if (detail.isEmpty()) 56f else 78f, statusText)

        if (crop == null || preview == null) {
            canvas.restoreToCount(base)
            return
        }

        val cropScale = minOf(CROP_WIDTH / crop.width, CROP_HEIGHT / crop.height)
        val cropWidth = crop.width * cropScale
        val cropHeight = crop.height * cropScale
        imageArea.set(CARD.centerX() - cropWidth / 2f, CROP_CENTER_Y - cropHeight / 2f,
            CARD.centerX() + cropWidth / 2f, CROP_CENTER_Y + cropHeight / 2f)
        canvas.drawBitmap(crop, null, imageArea, imagePaint)
        drawLanes(canvas, preview, CARD, 459f)
        canvas.restoreToCount(base)
    }

    private fun drawCompact(canvas: Canvas, junctionBottom: Float, preview: LaneVisionPreview?) {
        val top = junctionBottom + COMPACT_GAP
        val lanes = preview?.takeIf { it.lanes.isNotEmpty() }
        compactCard.set(CLUSTER_JUNCTION_LEFT, top, CLUSTER_JUNCTION_RIGHT,
            top + if (lanes != null) COMPACT_LANE_HEIGHT else COMPACT_STATUS_HEIGHT)
        canvas.drawRoundRect(compactCard, 12f, 12f, surface)
        canvas.drawRoundRect(compactCard, 12f, 12f, border)
        val baseline = top + 30f
        canvas.drawText(label, compactCard.left + 16f, baseline, text)
        val statusLeft = compactCard.left + 16f + text.measureText(label) + 12f
        val status = detail.ifEmpty { sampling }
        canvas.drawText(TextUtils.ellipsize(status, statusText, (compactCard.right - 16f - statusLeft).coerceAtLeast(0f),
            TextUtils.TruncateAt.END).toString(), statusLeft, baseline, statusText)
        if (lanes != null) drawLanes(canvas, lanes, compactCard, top + 66f)
    }

    private fun drawLanes(canvas: Canvas, preview: LaneVisionPreview, card: RectF, centerY: Float) {
        val rowWidth = card.width() - 30f
        val laneWidth = minOf(68f, rowWidth / preview.lanes.size)
        val left = card.centerX() - laneWidth * preview.lanes.size / 2f
        for ((index, lane) in preview.lanes.withIndex()) {
            val x = left + laneWidth * index
            if (index != 0) canvas.drawLine(x, centerY - 22f, x, centerY + 31f, divider)
            val translated = canvas.save()
            canvas.translate(x + laneWidth / 2f, centerY)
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
        val CARD = RectF(1340f, CLUSTER_LANE_PREVIEW_TOP, 1702f, 503f)
        val STATUS_CARD = RectF(1340f, CLUSTER_LANE_PREVIEW_TOP, 1702f, 380f)
        const val PANEL_WIDTH = 1920f
        const val PANEL_HEIGHT = 720f
        const val CROP_WIDTH = 330f
        const val CROP_HEIGHT = 64f
        const val CROP_CENTER_Y = 404f
        const val COMPACT_GAP = 8f
        const val COMPACT_STATUS_HEIGHT = 44f
        const val COMPACT_LANE_HEIGHT = 100f
        const val LEFT = 1
        const val STRAIGHT = 2
        const val RIGHT = 4
        const val UTURN = 8
        val DIRECTIONS = intArrayOf(LEFT, STRAIGHT, RIGHT, UTURN)
        val INACTIVE = 0xFF8495A5.toInt()
        val HIGHLIGHT = 0xFF62E8CA.toInt()
    }
}
