package run.jianyun.coplay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import run.jianyun.coplay.airplay.AirPlaySafeArea
import run.jianyun.coplay.airplay.SafeAreaRect
import kotlin.math.abs
import kotlin.math.roundToInt

internal class SafeAreaEditorView(
    context: Context,
    palette: CoPlayPalette = CoPlayPalette.DARK,
    private val example: Drawable? = null,
) : View(context) {
    private enum class Edge {
        LEFT,
        TOP,
        RIGHT,
        BOTTOM,
        TOP_LEFT,
        TOP_RIGHT,
        BOTTOM_LEFT,
        BOTTOM_RIGHT,
        MOVE,
    }

    private data class Drag(val edge: Edge, val rect: SafeAreaRect, val x: Float, val y: Float)

    private val density = resources.displayMetrics.density
    private val touchRadius = 40f * density
    private val dimPaint = Paint().apply { color = Color.argb(118, 0, 0, 0) }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.overlayAccent
        strokeWidth = 3f * density
        style = Paint.Style.STROKE
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.overlayPrimaryText
        alpha = 210
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.overlayPrimaryText
        textSize = 15f * density * resources.configuration.fontScale
        typeface = android.graphics.Typeface.MONOSPACE
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.overlayAccent }
    private val exampleBounds = RectF()

    private var rect: SafeAreaRect? = null
    private var sourceRect: SafeAreaRect? = null
    private var sourceWidth = 0
    private var sourceHeight = 0
    private var drag: Drag? = null
    var interactive = true
    var dimOutside = true
    var onRectChanged: ((SafeAreaRect) -> Unit)? = null

    init {
        isClickable = true
    }

    fun applyPalette(palette: CoPlayPalette) {
        linePaint.color = palette.overlayAccent
        handlePaint.color = palette.overlayAccent
        borderPaint.color = palette.overlayPrimaryText
        borderPaint.alpha = 210
        textPaint.color = palette.overlayPrimaryText
        invalidate()
    }

    fun setRect(value: SafeAreaRect, sourceWidthPixels: Int, sourceHeightPixels: Int) {
        require(sourceWidthPixels > 0 && sourceHeightPixels > 0) {
            "Source dimensions must be positive"
        }
        sourceWidth = sourceWidthPixels
        sourceHeight = sourceHeightPixels
        sourceRect = value
        if (width > 0 && height > 0) {
            rect = AirPlaySafeArea.scaleRect(
                value,
                sourceWidth,
                sourceHeight,
                width,
                height,
            )
            invalidate()
        }
    }

    fun currentRectForSource(): SafeAreaRect? {
        sourceRect?.let { return it }
        val current = rect ?: return null
        if (sourceWidth <= 0 || sourceHeight <= 0 || width <= 0 || height <= 0) return null
        return AirPlaySafeArea.scaleRect(current, width, height, sourceWidth, sourceHeight)
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        if (width <= 0 || height <= 0) return
        val source = sourceRect ?: AirPlaySafeArea.default(width, height)
        rect = if (sourceWidth > 0 && sourceHeight > 0) {
            AirPlaySafeArea.scaleRect(source, sourceWidth, sourceHeight, width, height)
        } else {
            source.clampTo(width, height)
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val safe = rect ?: return
        val width = width.toFloat()
        val height = height.toFloat()
        val left = safe.left.toFloat()
        val top = safe.top.toFloat()
        val right = safe.right.toFloat()
        val bottom = safe.bottom.toFloat()

        if (example != null) {
            val bounds = clusterJunctionBounds(example.intrinsicWidth, example.intrinsicHeight, exampleBounds, safe)
            example.setBounds(bounds.left.roundToInt(), bounds.top.roundToInt(),
                bounds.right.roundToInt(), bounds.bottom.roundToInt())
            example.draw(canvas)
            canvas.drawRect(left, top, right, bottom, linePaint)
            val handleSize = minOf(8f * density, safe.width / 6f, safe.height / 6f)
            for (x in listOf(left + handleSize, right - handleSize)) {
                for (y in listOf(top + handleSize, bottom - handleSize)) {
                    canvas.drawRect(x - handleSize, y - handleSize, x + handleSize, y + handleSize, handlePaint)
                }
            }
            return
        }
        if (dimOutside) {
            canvas.drawRect(0f, 0f, width, top, dimPaint)
            canvas.drawRect(0f, bottom, width, height, dimPaint)
            canvas.drawRect(0f, top, left, bottom, dimPaint)
            canvas.drawRect(right, top, width, bottom, dimPaint)
        }

        canvas.drawRect(left, top, right, bottom, borderPaint)
        val inset = minOf(linePaint.strokeWidth / 2f, width / 2f, height / 2f)
        canvas.drawLine(left.coerceIn(inset, width - inset), 0f, left.coerceIn(inset, width - inset), height, linePaint)
        canvas.drawLine(right.coerceIn(inset, width - inset), 0f, right.coerceIn(inset, width - inset), height, linePaint)
        canvas.drawLine(0f, top.coerceIn(inset, height - inset), width, top.coerceIn(inset, height - inset), linePaint)
        canvas.drawLine(0f, bottom.coerceIn(inset, height - inset), width, bottom.coerceIn(inset, height - inset), linePaint)

        val source = currentRectForSource() ?: safe
        drawLabel(canvas, "x=${source.left}", 4f * density, top + 20f * density)
        drawLabel(canvas, "y=${source.top}", width, top + 20f * density)
        drawLabel(canvas, "x=${source.right}", 4f * density, bottom + 20f * density)
        drawLabel(canvas, "y=${source.bottom}", width, bottom + 20f * density)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!interactive) return false
        val safe = rect ?: return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val edge = if (example == null) nearestEdge(event.x, event.y, safe)
                    else exampleDragEdge(event.x, event.y, safe)
                drag = edge?.let { Drag(it, safe, event.x, event.y) }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val active = drag ?: return true
                val moved = if (example == null) moveEdge(safe, active.edge, event.x, event.y)
                    else moveExample(active, (event.x - active.x).roundToInt(), (event.y - active.y).roundToInt())
                if (moved == safe) return true
                rect = moved
                if (sourceWidth > 0 && sourceHeight > 0 && width > 0 && height > 0) {
                    sourceRect = AirPlaySafeArea.scaleRect(
                        moved,
                        width,
                        height,
                        sourceWidth,
                        sourceHeight,
                    )
                }
                currentRectForSource()?.let { onRectChanged?.invoke(it) }
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                drag = null
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun nearestEdge(x: Float, y: Float, safe: SafeAreaRect): Edge? {
        val candidates = listOf(
            Edge.LEFT to abs(x - safe.left),
            Edge.RIGHT to abs(x - safe.right),
            Edge.TOP to abs(y - safe.top),
            Edge.BOTTOM to abs(y - safe.bottom),
        ).filter { it.second <= touchRadius }
        return candidates.minByOrNull { it.second }?.first
    }

    private fun moveEdge(safe: SafeAreaRect, edge: Edge, x: Float, y: Float): SafeAreaRect {
        val pointX = x.toInt().coerceIn(0, width)
        val pointY = y.toInt().coerceIn(0, height)
        return when (edge) {
            Edge.LEFT -> safe.copy(left = pointX.coerceIn(0, safe.right - 1))
            Edge.TOP -> safe.copy(top = pointY.coerceIn(0, safe.bottom - 1))
            Edge.RIGHT -> safe.copy(right = pointX.coerceIn(safe.left + 1, width))
            Edge.BOTTOM -> safe.copy(bottom = pointY.coerceIn(safe.top + 1, height))
            else -> safe
        }
    }

    private fun exampleDragEdge(x: Float, y: Float, safe: SafeAreaRect): Edge? {
        val hit = minOf(touchRadius, safe.width / 3f, safe.height / 3f)
        val nearLeft = abs(x - safe.left) <= hit
        val nearRight = abs(x - safe.right) <= hit
        val nearTop = abs(y - safe.top) <= hit
        val nearBottom = abs(y - safe.bottom) <= hit
        return when {
            nearLeft && nearTop -> Edge.TOP_LEFT
            nearRight && nearTop -> Edge.TOP_RIGHT
            nearLeft && nearBottom -> Edge.BOTTOM_LEFT
            nearRight && nearBottom -> Edge.BOTTOM_RIGHT
            x >= safe.left && x <= safe.right && y >= safe.top && y <= safe.bottom -> Edge.MOVE
            else -> null
        }
    }

    private fun moveExample(drag: Drag, dx: Int, dy: Int): SafeAreaRect {
        val start = drag.rect
        if (drag.edge == Edge.MOVE) {
            val x = dx.coerceIn(-start.left, width - start.right)
            val y = dy.coerceIn(-start.top, height - start.bottom)
            return SafeAreaRect(start.left + x, start.top + y, start.right + x, start.bottom + y)
        }
        val minWidth = (96 * width / sourceWidth).coerceIn(1, start.width)
        val minHeight = (64 * height / sourceHeight).coerceIn(1, start.height)
        val left = (start.left + dx).coerceIn(0, start.right - minWidth)
        val right = (start.right + dx).coerceIn(start.left + minWidth, width)
        val top = (start.top + dy).coerceIn(0, start.bottom - minHeight)
        val bottom = (start.bottom + dy).coerceIn(start.top + minHeight, height)
        return when (drag.edge) {
            Edge.TOP_LEFT -> start.copy(left = left, top = top)
            Edge.TOP_RIGHT -> start.copy(right = right, top = top)
            Edge.BOTTOM_LEFT -> start.copy(left = left, bottom = bottom)
            Edge.BOTTOM_RIGHT -> start.copy(right = right, bottom = bottom)
            else -> start
        }
    }

    private fun drawLabel(canvas: Canvas, value: String, x: Float, y: Float) {
        val horizontalMin = 4f * density
        val horizontalMax = (width - textPaint.measureText(value) - 4f * density)
            .coerceAtLeast(horizontalMin)
        val verticalMin = textPaint.textSize + 4f * density
        val verticalMax = (height - 4f * density).coerceAtLeast(verticalMin)
        val safeX = x.coerceIn(horizontalMin, horizontalMax)
        val safeY = y.coerceIn(verticalMin, verticalMax)
        canvas.drawText(value, safeX, safeY, textPaint)
    }
}
