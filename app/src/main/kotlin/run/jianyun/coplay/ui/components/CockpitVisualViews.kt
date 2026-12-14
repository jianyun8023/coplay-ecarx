package run.jianyun.coplay.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.R
import run.jianyun.coplay.iap2.message.LaneGuidanceLane
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private fun resolveDefaultPalette(context: Context): CoPlayPalette {
    val ta = context.obtainStyledAttributes(intArrayOf(R.attr.coplaySurface))
    return try {
        val surface = ta.getColor(0, CoPlayPalette.DARK.surface)
        if (ColorUtils.calculateLuminance(surface) < 0.5) CoPlayPalette.DARK else CoPlayPalette.LIGHT
    } finally {
        ta.recycle()
    }
}

internal class CockpitAmbientGlowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var palette: CoPlayPalette = resolveDefaultPalette(context)
    private var isDark: Boolean = ColorUtils.calculateLuminance(palette.surface) < 0.5
    private var glowColor: Int = palette.accent
    private var anchorX: Float = 0.5f
    private var anchorY: Float = 0.25f
    private var radiusFraction: Float = 0.75f
    private var peakAlphaDark: Int = 52
    private var peakAlphaLight: Int = 26
    private var active: Boolean = true

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var cachedWidth = 0
    private var cachedHeight = 0
    private var shaderDirty = true

    fun configure(
        palette: CoPlayPalette,
        color: Int,
        anchorX: Float = 0.5f,
        anchorY: Float = 0.28f,
        radiusFraction: Float = 0.78f,
        peakAlphaDark: Int = 54,
        peakAlphaLight: Int = 28,
        active: Boolean = true,
    ) {
        val dark = ColorUtils.calculateLuminance(palette.surface) < 0.5
        if (this.palette == palette && this.glowColor == color && this.anchorX == anchorX &&
            this.anchorY == anchorY && this.radiusFraction == radiusFraction &&
            this.peakAlphaDark == peakAlphaDark && this.peakAlphaLight == peakAlphaLight &&
            this.active == active
        ) return
        this.palette = palette
        this.isDark = dark
        this.glowColor = color
        this.anchorX = anchorX
        this.anchorY = anchorY
        this.radiusFraction = radiusFraction
        this.peakAlphaDark = peakAlphaDark
        this.peakAlphaLight = peakAlphaLight
        this.active = active
        shaderDirty = true
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!active || width <= 0 || height <= 0) return
        if (shaderDirty || cachedWidth != width || cachedHeight != height) {
            cachedWidth = width
            cachedHeight = height
            shaderDirty = false
            val cx = width * anchorX
            val cy = height * anchorY
            val radius = (maxOf(width, height) * radiusFraction).coerceAtLeast(1f)
            val peak = if (isDark) peakAlphaDark else peakAlphaLight
            val mid = (peak * 0.40f).toInt()
            paint.shader = RadialGradient(
                cx,
                cy,
                radius,
                intArrayOf(
                    ColorUtils.setAlphaComponent(glowColor, peak),
                    ColorUtils.setAlphaComponent(glowColor, mid),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        val cornerRadius = resources.getDimension(R.dimen.home_card_radius)
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), cornerRadius, cornerRadius, paint)
    }
}

internal class LaneGuidanceStripView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var palette: CoPlayPalette = resolveDefaultPalette(context)
    private var isDark: Boolean = ColorUtils.calculateLuminance(palette.surface) < 0.5
    private var lanes: List<LaneGuidanceLane> = emptyList()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val pillRect = RectF()
    private val dividerDash = DashPathEffect(
        floatArrayOf(3f * resources.displayMetrics.density, 3f * resources.displayMetrics.density),
        0f,
    )

    fun applyPalette(palette: CoPlayPalette) {
        this.palette = palette
        this.isDark = ColorUtils.calculateLuminance(palette.surface) < 0.5
        invalidate()
    }

    fun bind(nextLanes: List<LaneGuidanceLane>) {
        val visibleLanes = nextLanes.take(6)
        visibility = if (visibleLanes.any { it.angles.isNotEmpty() || it.highlightAngle != null }) VISIBLE else GONE
        if (lanes == visibleLanes) return
        lanes = visibleLanes
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (lanes.isEmpty() || width <= 0 || height <= 0) return
        val d = resources.displayMetrics.density
        val laneW = (66f * d).coerceAtMost((width - 14f * d).coerceAtLeast(0f) / lanes.size)
        val totalW = (laneW * lanes.size + 14f * d).coerceAtMost(width.toFloat())
        val startX = 0f
        val r = 10f * d
        pillRect.set(startX, 1f * d, startX + totalW, height - 1f * d)

        bgPaint.color = palette.panelTop
        canvas.drawRoundRect(pillRect, r, r, bgPaint)
        borderPaint.strokeWidth = (1f * d).coerceAtLeast(1f)
        borderPaint.color = if (isDark) 0x26FFFFFF else 0x1A000000
        canvas.drawRoundRect(pillRect, r, r, borderPaint)

        dividerPaint.strokeWidth = (1f * d).coerceAtLeast(1f)
        dividerPaint.color = if (isDark) 0x30FFFFFF else 0x24000000
        dividerPaint.pathEffect = dividerDash

        val contentLeft = startX + 7f * d
        val cy = height / 2f
        val glyphR = min(laneW, height.toFloat()) * 0.34f

        lanes.forEachIndexed { idx, lane ->
            val cx = contentLeft + laneW * (idx + 0.5f)
            if (idx > 0) {
                val divX = contentLeft + laneW * idx
                canvas.drawLine(divX, 7f * d, divX, height - 7f * d, dividerPaint)
            }
            val mutedColor = palette.subtle
            val activeColor = if (lane.recommended) palette.accent else palette.primaryText
            val angles = if (lane.angles.isEmpty()) listOfNotNull(lane.highlightAngle) else lane.angles
            for (angle in angles) {
                if (lane.highlightAngle != null && angle == lane.highlightAngle) continue
                drawLaneArrow(canvas, cx, cy, glyphR, angle, if (lane.recommended && lane.highlightAngle == null) activeColor else mutedColor, d, highlighted = false)
            }
            lane.highlightAngle?.let { hi ->
                drawLaneArrow(canvas, cx, cy, glyphR, hi, activeColor, d, highlighted = true)
            }
        }
    }

    private fun drawLaneArrow(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        angleDeg: Int,
        color: Int,
        d: Float,
        highlighted: Boolean,
    ) {
        arrowPaint.color = color
        arrowPaint.strokeWidth = ((if (highlighted) 4f else 3f) * d).coerceAtLeast(1.5f)
        val stemBottom = cy + r * 0.95f
        val stemMid = cy + r * 0.05f
        val norm = ((angleDeg + 180) % 360 + 360) % 360 - 180
        when {
            norm in -22..22 -> {
                val top = cy - r * 0.92f
                canvas.drawLine(cx, stemBottom, cx, top, arrowPaint)
                drawArrowHead(canvas, cx, top, -90f, r * 0.45f)
            }
            norm in 23..67 -> {
                canvas.drawLine(cx, stemBottom, cx, stemMid, arrowPaint)
                val tipX = cx + r * 0.65f
                val tipY = cy - r * 0.72f
                canvas.drawLine(cx, stemMid, tipX, tipY, arrowPaint)
                drawArrowHead(canvas, tipX, tipY, -45f, r * 0.42f)
            }
            norm in -67..-23 -> {
                canvas.drawLine(cx, stemBottom, cx, stemMid, arrowPaint)
                val tipX = cx - r * 0.65f
                val tipY = cy - r * 0.72f
                canvas.drawLine(cx, stemMid, tipX, tipY, arrowPaint)
                drawArrowHead(canvas, tipX, tipY, -135f, r * 0.42f)
            }
            norm in 68..135 -> {
                canvas.drawLine(cx, stemBottom, cx, cy - r * 0.15f, arrowPaint)
                val tipX = cx + r * 0.82f
                val tipY = cy - r * 0.15f
                canvas.drawLine(cx, tipY, tipX, tipY, arrowPaint)
                drawArrowHead(canvas, tipX, tipY, 0f, r * 0.42f)
            }
            norm in -135..-68 -> {
                canvas.drawLine(cx, stemBottom, cx, cy - r * 0.15f, arrowPaint)
                val tipX = cx - r * 0.82f
                val tipY = cy - r * 0.15f
                canvas.drawLine(cx, tipY, tipX, tipY, arrowPaint)
                drawArrowHead(canvas, tipX, tipY, 180f, r * 0.42f)
            }
            else -> {
                val dir = if (norm >= 0) 1f else -1f
                canvas.drawLine(cx, stemBottom, cx, cy - r * 0.45f, arrowPaint)
                val arcW = r * 0.72f
                val tipX = cx + dir * arcW
                canvas.drawLine(cx, cy - r * 0.45f, tipX, cy - r * 0.45f, arrowPaint)
                val tipY = cy + r * 0.35f
                canvas.drawLine(tipX, cy - r * 0.45f, tipX, tipY, arrowPaint)
                drawArrowHead(canvas, tipX, tipY, 90f, r * 0.38f)
            }
        }
    }

    private fun drawArrowHead(canvas: Canvas, tipX: Float, tipY: Float, headingDeg: Float, headLen: Float) {
        val leftRad = Math.toRadians((headingDeg + 142f).toDouble())
        val rightRad = Math.toRadians((headingDeg - 142f).toDouble())
        canvas.drawLine(
            tipX, tipY,
            tipX + (cos(leftRad) * headLen).toFloat(),
            tipY + (sin(leftRad) * headLen).toFloat(),
            arrowPaint,
        )
        canvas.drawLine(
            tipX, tipY,
            tipX + (cos(rightRad) * headLen).toFloat(),
            tipY + (sin(rightRad) * headLen).toFloat(),
            arrowPaint,
        )
    }
}

internal class AlbumArtworkView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var palette: CoPlayPalette = resolveDefaultPalette(context)
    private var isDark = !palette.systemBarIconsAreDark
    private var artworkBitmap: Bitmap? = null
    private var active: Boolean = false
    private var placeholder = context.getDrawable(if (isDark) R.drawable.art_cockpit_album_placeholder else R.drawable.art_home_album_light)!!

    private val clipPath = Path()
    private val shadowRect = RectF()
    private val boundsF = RectF()
    private val srcRect = Rect()
    private val dstRect = Rect()
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var sheenShaderKey: Long = Long.MIN_VALUE

    fun applyPalette(palette: CoPlayPalette) {
        this.palette = palette
        val dark = !palette.systemBarIconsAreDark
        if (isDark != dark) {
            isDark = dark
            placeholder = context.getDrawable(if (isDark) R.drawable.art_cockpit_album_placeholder else R.drawable.art_home_album_light)!!
        }
        invalidate()
    }

    fun bind(bitmap: Bitmap?, isActive: Boolean) {
        val safeBitmap = bitmap?.takeUnless { it.isRecycled }
        if (artworkBitmap === safeBitmap && active == isActive) return
        artworkBitmap = safeBitmap
        active = isActive
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val d = resources.displayMetrics.density
        val pad = 3f * d
        val radius = 16f * d
        boundsF.set(pad, pad * 0.5f, w - pad, h - pad * 1.5f)
        val sheenSignature = (width.toLong() shl 33) xor height.toLong()
        if (!isDark && sheenSignature != sheenShaderKey) {
            sheenShaderKey = sheenSignature
            sheenPaint.shader = LinearGradient(
                boundsF.left, boundsF.top, boundsF.left, boundsF.top + boundsF.height() * 0.34f,
                0x2AFFFFFF, Color.TRANSPARENT, Shader.TileMode.CLAMP,
            )
        }

        if (!isDark) {
            shadowRect.set(boundsF.left + 1f * d, boundsF.top + 4f * d, boundsF.right - 1f * d, boundsF.bottom + 4.5f * d)
            shadowPaint.color = 0x22101A28
            canvas.drawRoundRect(shadowRect, radius, radius, shadowPaint)
        }

        val saveCount = canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(boundsF, radius, radius, Path.Direction.CW)
        canvas.clipPath(clipPath)

        val bmp = artworkBitmap?.takeUnless { it.isRecycled }
        if (bmp != null && bmp.width > 0 && bmp.height > 0) {
            val scale = maxOf(boundsF.width() / bmp.width, boundsF.height() / bmp.height)
            val cropW = (boundsF.width() / scale).toInt().coerceIn(1, bmp.width)
            val cropH = (boundsF.height() / scale).toInt().coerceIn(1, bmp.height)
            val sx = (bmp.width - cropW) / 2
            val sy = (bmp.height - cropH) / 2
            srcRect.set(sx, sy, sx + cropW, sy + cropH)
            dstRect.set(boundsF.left.toInt(), boundsF.top.toInt(), boundsF.right.toInt(), boundsF.bottom.toInt())
            canvas.drawBitmap(bmp, srcRect, dstRect, bitmapPaint)

            if (!isDark) canvas.drawRect(boundsF.left, boundsF.top, boundsF.right, boundsF.top + boundsF.height() * 0.34f, sheenPaint)
        } else {
            placeholder.setBounds(boundsF.left.toInt(), boundsF.top.toInt(), boundsF.right.toInt(), boundsF.bottom.toInt())
            placeholder.draw(canvas)
        }
        canvas.restoreToCount(saveCount)

        val stroke = (1.1f * d).coerceAtLeast(1f)
        rimPaint.strokeWidth = stroke
        rimPaint.color = when {
            bmp != null -> if (isDark) 0x3CFFFFFF else 0x24000000
            isDark -> palette.border
            active -> ColorUtils.setAlphaComponent(palette.accent, 0x5A)
            else -> 0x18000000
        }
        boundsF.inset(stroke / 2f, stroke / 2f)
        canvas.drawRoundRect(boundsF, radius, radius, rimPaint)
    }
}
