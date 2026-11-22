package run.jianyun.coplay.ui.components

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.host.R
import run.jianyun.coplay.iap2.message.LaneGuidanceLane
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private fun isRobolectricEnvironment(): Boolean =
    robolectricOnClasspath() ||
        Build.FINGERPRINT.contains("robolectric", ignoreCase = true) ||
        Build.HARDWARE.contains("robolectric", ignoreCase = true) ||
        CockpitHeroMedallionView::class.java.classLoader?.javaClass?.name?.contains("SandboxClassLoader") == true ||
        Thread.currentThread().contextClassLoader?.javaClass?.name?.contains("SandboxClassLoader") == true

/** True only inside the Robolectric test sandbox (org.robolectric is on the test classpath). */
private fun robolectricOnClasspath(): Boolean =
    try { Class.forName("org.robolectric.Robolectric"); true } catch (_: Throwable) { false }

private fun resolveDefaultPalette(context: Context): CoPlayPalette {
    val ta = context.obtainStyledAttributes(intArrayOf(R.attr.coplaySurface))
    return try {
        val surface = ta.getColor(0, CoPlayPalette.DARK.surface)
        if (ColorUtils.calculateLuminance(surface) < 0.5) CoPlayPalette.DARK else CoPlayPalette.LIGHT
    } finally {
        ta.recycle()
    }
}

/**
 * Multi-stop radial ambient atmosphere light layer for cockpit cards (CarPlay Hero aurora,
 * active Navigation glow, and dynamic Palette-extracted Music album cover atmosphere).
 */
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

/**
 * Sculptural hardware-accelerated CarPlay Hero Medallion:
 * renders an ambient radial aurora, gently breathing concentric radar rings,
 * 24 fine cockpit graduation ticks, soft drop shadow, brushed metallic collar,
 * specular glass bezel with top-left light sheen, and the glowing CoPlay emblem.
 */
internal class CockpitHeroMedallionView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var palette: CoPlayPalette = resolveDefaultPalette(context)
    private var isDark: Boolean = ColorUtils.calculateLuminance(palette.surface) < 0.5
    private var glowColor: Int = palette.accent
    private var connected: Boolean = false
    private val logoDrawable: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_coplay)?.mutate()

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val collarPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bezelFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bezelStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val highlightRect = RectF()

    fun applyPalette(palette: CoPlayPalette) {
        this.palette = palette
        this.isDark = ColorUtils.calculateLuminance(palette.surface) < 0.5
        invalidate()
    }

    fun updateState(accentColor: Int, isConnected: Boolean) {
        if (glowColor == accentColor && connected == isConnected) return
        glowColor = accentColor
        connected = isConnected
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height).toFloat()
        if (size <= 0f) return
        val cx = width / 2f
        val cy = height / 2f
        val d = resources.displayMetrics.density

        // 1. Multi-stop radial aurora halo
        val maxRadius = size * 0.50f
        val centerAlpha = if (isDark) (if (connected) 92 else 66) else (if (connected) 58 else 42)
        val midAlpha = (centerAlpha * 0.34f).toInt()
        glowPaint.shader = RadialGradient(
            cx,
            cy,
            maxRadius,
            intArrayOf(
                ColorUtils.setAlphaComponent(glowColor, centerAlpha),
                ColorUtils.setAlphaComponent(glowColor, midAlpha),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.54f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, maxRadius, glowPaint)

        // 2. Concentric precision wireless radar rings
        ringPaint.strokeWidth = (1.15f * d).coerceAtLeast(1f)
        val radii = floatArrayOf(size * 0.468f, size * 0.384f, size * 0.300f)
        val alphas = if (isDark) intArrayOf(32, 58, 108) else intArrayOf(26, 48, 84)
        for (i in radii.indices) {
            ringPaint.color = ColorUtils.setAlphaComponent(glowColor, alphas[i])
            canvas.drawCircle(cx, cy, radii[i], ringPaint)
        }

        // 2b. 24 fine precision automotive calibration ticks when hero-sized
        if (size >= 132f * d) {
            val innerR = size * 0.368f
            val outerR = size * 0.400f
            for (step in 0 until 24) {
                val angle = Math.toRadians((step * 15).toDouble())
                val cardinal = step % 6 == 0
                val major = step % 2 == 0
                tickPaint.strokeWidth = ((if (cardinal) 2.0f else if (major) 1.3f else 1.0f) * d).coerceAtLeast(1f)
                val alpha = when {
                    cardinal -> if (isDark) 156 else 118
                    major -> if (isDark) 68 else 50
                    else -> if (isDark) 34 else 24
                }
                tickPaint.color = ColorUtils.setAlphaComponent(glowColor, alpha)
                val r0 = if (cardinal) innerR - 3f * d else innerR
                val r1 = if (cardinal) outerR + 3f * d else outerR
                val cosA = cos(angle).toFloat()
                val sinA = sin(angle).toFloat()
                canvas.drawLine(cx + r0 * cosA, cy + r0 * sinA, cx + r1 * cosA, cy + r1 * sinA, tickPaint)
            }
        }

        // 3. Soft realistic elevation shadow behind the glass bezel
        val bezelRadius = size * 0.236f
        shadowPaint.shader = RadialGradient(
            cx,
            cy + bezelRadius * 0.16f,
            bezelRadius * 1.24f,
            intArrayOf(
                if (isDark) 0x8A000000.toInt() else 0x26101B28,
                Color.TRANSPARENT,
            ),
            floatArrayOf(0.58f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy + bezelRadius * 0.14f, bezelRadius * 1.22f, shadowPaint)

        // 4. Brushed metallic outer collar
        val collarRadius = bezelRadius + 2.4f * d
        collarPaint.shader = LinearGradient(
            cx - collarRadius,
            cy - collarRadius,
            cx + collarRadius,
            cy + collarRadius,
            if (isDark) 0xFF424752.toInt() else 0xFFFFFFFF.toInt(),
            if (isDark) 0xFF1A1C21.toInt() else 0xFFD5DCE6.toInt(),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, collarRadius, collarPaint)

        // 5. Elevated glass medallion core
        val topBezel = if (isDark) 0xFF30353F.toInt() else Color.WHITE
        val bottomBezel = if (isDark) 0xFF17191E.toInt() else 0xFFEBF0F6.toInt()
        bezelFillPaint.shader = LinearGradient(
            cx,
            cy - bezelRadius,
            cx,
            cy + bezelRadius,
            topBezel,
            bottomBezel,
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, bezelRadius, bezelFillPaint)

        bezelStrokePaint.strokeWidth = (1.4f * d).coerceAtLeast(1f)
        bezelStrokePaint.color = ColorUtils.setAlphaComponent(glowColor, if (connected) 210 else 135)
        canvas.drawCircle(cx, cy, bezelRadius, bezelStrokePaint)

        // Top-left specular glass reflection arc
        val innerInset = bezelRadius - (2.4f * d)
        highlightRect.set(cx - innerInset, cy - innerInset, cx + innerInset, cy + innerInset)
        highlightPaint.strokeWidth = (1.5f * d).coerceAtLeast(1f)
        highlightPaint.color = ColorUtils.setAlphaComponent(Color.WHITE, if (isDark) 64 else 190)
        canvas.drawArc(highlightRect, 208f, 124f, false, highlightPaint)

        // 6. Crisp CoPlay vector emblem centered in the medallion
        logoDrawable?.let { drawable ->
            val iconHalf = (bezelRadius * 0.56f).toInt().coerceAtLeast(1)
            drawable.setBounds(
                (cx - iconHalf).toInt(),
                (cy - iconHalf).toInt(),
                (cx + iconHalf).toInt(),
                (cy + iconHalf).toInt(),
            )
            drawable.draw(canvas)
        }
    }
}

/**
 * Real-time CarPlay 0x5204 Lane Guidance strip for the Home Navigation card.
 * Draws precision automotive lane arrow glyphs with recommended lanes illuminated and
 * dashed lane separators.
 */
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

    fun applyPalette(palette: CoPlayPalette) {
        this.palette = palette
        this.isDark = ColorUtils.calculateLuminance(palette.surface) < 0.5
        invalidate()
    }

    fun bind(nextLanes: List<LaneGuidanceLane>) {
        if (lanes == nextLanes) return
        lanes = nextLanes
        visibility = if (nextLanes.isEmpty()) GONE else VISIBLE
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (lanes.isEmpty() || width <= 0 || height <= 0) return
        val d = resources.displayMetrics.density
        val visibleLanes = lanes.take(6)
        val laneW = (36f * d).coerceAtMost(width.toFloat() / visibleLanes.size)
        val totalW = (laneW * visibleLanes.size + 14f * d).coerceAtMost(width.toFloat())
        val startX = 0f
        val r = 10f * d
        pillRect.set(startX, 1f * d, startX + totalW, height - 1f * d)

        bgPaint.color = if (isDark) 0x1AFFFFFF else 0x10000000
        canvas.drawRoundRect(pillRect, r, r, bgPaint)
        borderPaint.strokeWidth = (1f * d).coerceAtLeast(1f)
        borderPaint.color = if (isDark) 0x26FFFFFF else 0x1A000000
        canvas.drawRoundRect(pillRect, r, r, borderPaint)

        dividerPaint.strokeWidth = (1f * d).coerceAtLeast(1f)
        dividerPaint.color = if (isDark) 0x30FFFFFF else 0x24000000
        dividerPaint.pathEffect = DashPathEffect(floatArrayOf(3f * d, 3f * d), 0f)

        val contentLeft = startX + 7f * d
        val cy = height / 2f
        val glyphR = min(laneW, height.toFloat()) * 0.34f

        visibleLanes.forEachIndexed { idx, lane ->
            val cx = contentLeft + laneW * (idx + 0.5f)
            if (idx > 0) {
                val divX = contentLeft + laneW * idx
                canvas.drawLine(divX, 7f * d, divX, height - 7f * d, dividerPaint)
            }
            val mutedColor = if (isDark) 0x55FFFFFF else 0x45000000
            val activeColor = if (lane.recommended) palette.accent else palette.primaryText
            val angles = if (lane.angles.isEmpty()) listOfNotNull(lane.highlightAngle) else lane.angles
            // Draw muted non-highlighted arrows first, then highlighted arrow crisp on top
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
        arrowPaint.strokeWidth = ((if (highlighted) 2.6f else 1.8f) * d).coerceAtLeast(1.5f)
        val stemBottom = cy + r * 0.95f
        val stemMid = cy + r * 0.05f
        val norm = ((angleDeg + 180) % 360 + 360) % 360 - 180
        when {
            norm in -22..22 -> {
                // Straight up
                val top = cy - r * 0.92f
                canvas.drawLine(cx, stemBottom, cx, top, arrowPaint)
                drawArrowHead(canvas, cx, top, -90f, r * 0.45f)
            }
            norm in 23..67 -> {
                // Slight right
                canvas.drawLine(cx, stemBottom, cx, stemMid, arrowPaint)
                val tipX = cx + r * 0.65f
                val tipY = cy - r * 0.72f
                canvas.drawLine(cx, stemMid, tipX, tipY, arrowPaint)
                drawArrowHead(canvas, tipX, tipY, -45f, r * 0.42f)
            }
            norm in -67..-23 -> {
                // Slight left
                canvas.drawLine(cx, stemBottom, cx, stemMid, arrowPaint)
                val tipX = cx - r * 0.65f
                val tipY = cy - r * 0.72f
                canvas.drawLine(cx, stemMid, tipX, tipY, arrowPaint)
                drawArrowHead(canvas, tipX, tipY, -135f, r * 0.42f)
            }
            norm in 68..135 -> {
                // Right turn
                canvas.drawLine(cx, stemBottom, cx, cy - r * 0.15f, arrowPaint)
                val tipX = cx + r * 0.82f
                val tipY = cy - r * 0.15f
                canvas.drawLine(cx, tipY, tipX, tipY, arrowPaint)
                drawArrowHead(canvas, tipX, tipY, 0f, r * 0.42f)
            }
            norm in -135..-68 -> {
                // Left turn
                canvas.drawLine(cx, stemBottom, cx, cy - r * 0.15f, arrowPaint)
                val tipX = cx - r * 0.82f
                val tipY = cy - r * 0.15f
                canvas.drawLine(cx, tipY, tipX, tipY, arrowPaint)
                drawArrowHead(canvas, tipX, tipY, 180f, r * 0.42f)
            }
            else -> {
                // U-turn (left by default unless positive)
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

/**
 * Precision 270-degree circular digital instrument cluster gauge for Vehicle Telemetry tiles.
 * Renders radial inner glow, 19 fine graduation ticks, multi-stop SweepGradient progress arc,
 * luminous leading-edge tip orb, and bold centered readout or tinted vector icon.
 */
internal class VehicleDialGaugeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var palette: CoPlayPalette = resolveDefaultPalette(context)
    private var isDark: Boolean = ColorUtils.calculateLuminance(palette.surface) < 0.5
    private var fraction: Float = 0f
    private var dialColor: Int = palette.accent
    private var dialEndColor: Int = palette.accent
    private var centerText: String? = null
    private var centerDrawable: Drawable? = null
    private var centerIconRes: Int = 0

    private val arcBounds = RectF()
    private val sweepMatrix = Matrix()
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tipHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tipCorePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
    }
    // Cached shaders so onDraw does not allocate gradients every frame (see review M2/perf).
    private var glowShaderKey: Long = Long.MIN_VALUE
    private var sweepShaderKey: Long = Long.MIN_VALUE
    private var glowShader: android.graphics.Shader? = null
    private var sweepShader: android.graphics.Shader? = null

    fun applyPalette(palette: CoPlayPalette) {
        this.palette = palette
        this.isDark = ColorUtils.calculateLuminance(palette.surface) < 0.5
        invalidate()
    }

    fun bind(
        progressFraction: Float,
        semanticColor: Int,
        badgeText: String? = null,
        iconRes: Int = 0,
        endColor: Int = ColorUtils.blendARGB(semanticColor, Color.WHITE, if (isDark) 0.24f else 0.08f),
    ) {
        fraction = progressFraction.coerceIn(0f, 1f)
        dialColor = semanticColor
        dialEndColor = endColor
        centerText = badgeText
        if (iconRes != centerIconRes) {
            centerIconRes = iconRes
            centerDrawable = if (iconRes != 0) ContextCompat.getDrawable(context, iconRes)?.mutate() else null
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height).toFloat()
        if (size <= 0f) return
        val d = resources.displayMetrics.density
        val cx = width / 2f
        val cy = height / 2f
        val stroke = (5.5f * d).coerceAtLeast(3.5f)
        val inset = stroke / 2f + (4f * d)
        val half = size / 2f - inset
        arcBounds.set(cx - half, cy - half, cx + half, cy + half)

        // 1. Subtle inner radial ambient glow
        val glowKey = (width.toLong() shl 33) xor (height.toLong() shl 1) xor
            (dialColor.toLong() and 0xffffffffL) xor (if (isDark) 1L else 0L)
        if (glowKey != glowShaderKey) {
            glowShaderKey = glowKey
            glowShader = RadialGradient(
                cx,
                cy,
                half * 0.96f,
                intArrayOf(
                    ColorUtils.setAlphaComponent(dialColor, if (isDark) 42 else 24),
                    Color.TRANSPARENT,
                ),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        glowPaint.shader = glowShader
        canvas.drawCircle(cx, cy, half * 0.96f, glowPaint)

        // 2. 19 fine radial cockpit graduation ticks inside the 270° sweep
        val tickInner = half - stroke * 0.72f - (3.5f * d)
        val tickOuter = half - stroke * 0.72f
        tickPaint.strokeWidth = (1.1f * d).coerceAtLeast(1f)
        for (i in 0..18) {
            val deg = 135f + (i * 15f)
            val rad = Math.toRadians(deg.toDouble())
            val activeTick = fraction > 0.005f && (i / 18f) <= fraction
            tickPaint.color = when {
                activeTick -> ColorUtils.setAlphaComponent(dialColor, if (isDark) 150 else 120)
                isDark -> 0x26FFFFFF
                else -> 0x1E000000
            }
            val cosA = cos(rad).toFloat()
            val sinA = sin(rad).toFloat()
            val r0 = if (i % 6 == 0) tickInner - 1.5f * d else tickInner
            canvas.drawLine(cx + r0 * cosA, cy + r0 * sinA, cx + tickOuter * cosA, cy + tickOuter * sinA, tickPaint)
        }

        // 3. 270-degree recessed background arc track
        trackPaint.strokeWidth = stroke
        trackPaint.color = if (isDark) 0x24FFFFFF else 0x1A000000
        canvas.drawArc(arcBounds, 135f, 270f, false, trackPaint)

        // 4. Multi-stop SweepGradient foreground progress arc + glowing leading orb
        if (fraction > 0.005f) {
            val sweepDeg = (270f * fraction).coerceAtLeast(8f)
            val sweepKey = (width.toLong() shl 33) xor (height.toLong() shl 3) xor
                (dialColor.toLong() and 0xffffffffL) xor ((dialEndColor.toLong() and 0xffffffffL) shl 1) xor
                (if (isDark) 1L else 0L)
            if (sweepKey != sweepShaderKey) {
                sweepShaderKey = sweepKey
                val gradient = SweepGradient(
                    cx,
                    cy,
                    intArrayOf(
                        ColorUtils.blendARGB(dialColor, if (isDark) Color.BLACK else dialColor, 0.22f),
                        dialColor,
                        dialEndColor,
                        dialEndColor,
                    ),
                    floatArrayOf(0f, 0.35f, 0.75f, 1f),
                )
                sweepMatrix.setRotate(130f, cx, cy)
                gradient.setLocalMatrix(sweepMatrix)
                sweepShader = gradient
            }
            progressPaint.strokeWidth = stroke
            progressPaint.shader = sweepShader
            canvas.drawArc(arcBounds, 135f, sweepDeg, false, progressPaint)

            val tipRad = Math.toRadians((135f + sweepDeg).toDouble())
            val tx = cx + half * cos(tipRad).toFloat()
            val ty = cy + half * sin(tipRad).toFloat()
            tipHaloPaint.color = ColorUtils.setAlphaComponent(dialEndColor, if (isDark) 96 else 64)
            canvas.drawCircle(tx, ty, stroke * 0.92f, tipHaloPaint)
            tipCorePaint.color = if (isDark) Color.WHITE else dialEndColor
            canvas.drawCircle(tx, ty, stroke * 0.36f, tipCorePaint)
        }

        // 5. Center readout: bold tabular percentage/gear or crisp vector icon
        val label = centerText
        if (!label.isNullOrBlank()) {
            textPaint.color = dialColor
            textPaint.textSize = if (label.length <= 1) size * 0.32f else size * 0.205f
            val fm = textPaint.fontMetrics
            val baseline = cy - (fm.ascent + fm.descent) / 2f
            canvas.drawText(label, cx, baseline, textPaint)
        } else {
            centerDrawable?.let { drawable ->
                drawable.setTint(dialColor)
                val iconHalf = (size * 0.165f).toInt().coerceAtLeast(1)
                drawable.setBounds(
                    (cx - iconHalf).toInt(),
                    (cy - iconHalf).toInt(),
                    (cx + iconHalf).toInt(),
                    (cy + iconHalf).toInt(),
                )
                drawable.draw(canvas)
            }
        }
    }
}

/**
 * Sculptural rounded-square album artwork view with realistic elevation drop shadow,
 * specular top glass reflection, and a brushed vinyl-record fallback emblem when idle.
 */
internal class AlbumArtworkView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var palette: CoPlayPalette = resolveDefaultPalette(context)
    private var isDark: Boolean = ColorUtils.calculateLuminance(palette.surface) < 0.5
    private var artworkBitmap: Bitmap? = null
    private var active: Boolean = false
    private val fallbackIcon: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_dp_audio)?.mutate()

    private val clipPath = Path()
    private val shadowRect = RectF()
    private val boundsF = RectF()
    private val srcRect = Rect()
    private val dstRect = Rect()
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    fun applyPalette(palette: CoPlayPalette) {
        this.palette = palette
        this.isDark = ColorUtils.calculateLuminance(palette.surface) < 0.5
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

        // 1. Soft multi-layered drop shadow beneath artwork
        shadowRect.set(boundsF.left + 1f * d, boundsF.top + 4f * d, boundsF.right - 1f * d, boundsF.bottom + 4.5f * d)
        shadowPaint.color = if (isDark) 0x70000000 else 0x22101A28
        canvas.drawRoundRect(shadowRect, radius, radius, shadowPaint)

        // 2. Clipped cover art or brushed vinyl record emblem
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

            // Delicate top-edge specular glass reflection
            sheenPaint.shader = LinearGradient(
                boundsF.left, boundsF.top, boundsF.left, boundsF.top + boundsF.height() * 0.34f,
                0x2AFFFFFF, Color.TRANSPARENT, Shader.TileMode.CLAMP,
            )
            canvas.drawRect(boundsF.left, boundsF.top, boundsF.right, boundsF.top + boundsF.height() * 0.34f, sheenPaint)
        } else {
            val topCol = if (isDark) {
                if (active) ColorUtils.blendARGB(palette.surface, palette.accent, 0.20f) else 0xFF282B32.toInt()
            } else {
                if (active) ColorUtils.blendARGB(Color.WHITE, palette.accent, 0.12f) else 0xFFF2F4F8.toInt()
            }
            val botCol = if (isDark) 0xFF15171B.toInt() else 0xFFE2E7F0.toInt()
            bgPaint.shader = LinearGradient(0f, boundsF.top, 0f, boundsF.bottom, topCol, botCol, Shader.TileMode.CLAMP)
            canvas.drawRect(boundsF, bgPaint)

            // Subtle diagonal brushed light sheen across vinyl surface
            sheenPaint.shader = LinearGradient(
                boundsF.left, boundsF.top, boundsF.right, boundsF.bottom,
                intArrayOf(Color.TRANSPARENT, if (isDark) 0x16FFFFFF else 0x44FFFFFF, Color.TRANSPARENT),
                floatArrayOf(0.15f, 0.5f, 0.85f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(boundsF, sheenPaint)

            val cx = boundsF.centerX()
            val cy = boundsF.centerY()
            val minSide = min(boundsF.width(), boundsF.height())
            val tint = if (active) palette.accent else palette.secondaryText
            groovePaint.strokeWidth = (1.05f * d).coerceAtLeast(1f)
            val grooveRadii = floatArrayOf(minSide * 0.42f, minSide * 0.34f, minSide * 0.26f, minSide * 0.19f)
            val grooveAlphas = if (active) intArrayOf(34, 54, 76, 118) else intArrayOf(20, 32, 44, 64)
            for (i in grooveRadii.indices) {
                groovePaint.color = ColorUtils.setAlphaComponent(tint, grooveAlphas[i])
                canvas.drawCircle(cx, cy, grooveRadii[i], groovePaint)
            }

            fallbackIcon?.let { icon ->
                icon.setTint(tint)
                val iconHalf = (minSide * 0.145f).toInt().coerceAtLeast(1)
                icon.setBounds(
                    (cx - iconHalf).toInt(),
                    (cy - iconHalf).toInt(),
                    (cx + iconHalf).toInt(),
                    (cy + iconHalf).toInt(),
                )
                icon.draw(canvas)
            }
        }
        canvas.restoreToCount(saveCount)

        // 3. Crisp specular chamfer rim
        val stroke = (1.1f * d).coerceAtLeast(1f)
        rimPaint.strokeWidth = stroke
        rimPaint.color = when {
            bmp != null -> if (isDark) 0x3CFFFFFF else 0x24000000
            active -> ColorUtils.setAlphaComponent(palette.accent, if (isDark) 0x77 else 0x5A)
            isDark -> 0x22FFFFFF
            else -> 0x18000000
        }
        boundsF.inset(stroke / 2f, stroke / 2f)
        canvas.drawRoundRect(boundsF, radius, radius, rimPaint)
    }
}

/**
 * Miniature 3-bar acoustic equalizer indicator for the Music Card header.
 * Subtly animates while playing on real devices, stays deterministic under Robolectric.
 */
internal class AudioEqualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var barColor: Int = resolveDefaultPalette(context).accent
    private var playing: Boolean = false
    private var phase: Float = 0.7f
    private var animator: ValueAnimator? = null
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    fun bind(isPlaying: Boolean, color: Int) {
        barColor = color
        val changed = playing != isPlaying
        playing = isPlaying
        visibility = if (isPlaying) VISIBLE else GONE
        if (changed) {
            if (isPlaying && isAttachedToWindow) startAnimationIfEligible() else stopAnimation()
        }
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (playing) startAnimationIfEligible()
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    private fun startAnimationIfEligible() {
        if (isRobolectricEnvironment() || animator != null) return
        animator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
            duration = 1_100L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                phase = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopAnimation() {
        animator?.cancel()
        animator = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!playing || width <= 0 || height <= 0) return
        val d = resources.displayMetrics.density
        val barCount = 3
        val gap = 2.2f * d
        val barW = ((width - gap * (barCount - 1)) / barCount).coerceAtLeast(2f * d)
        val r = barW / 2f
        val heights = if (isRobolectricEnvironment()) {
            floatArrayOf(0.55f, 1.0f, 0.72f)
        } else {
            floatArrayOf(
                0.35f + 0.65f * ((sin(phase.toDouble()).toFloat() + 1f) * 0.5f),
                0.35f + 0.65f * ((sin(phase.toDouble() + 2.1).toFloat() + 1f) * 0.5f),
                0.35f + 0.65f * ((sin(phase.toDouble() + 4.2).toFloat() + 1f) * 0.5f),
            )
        }
        barPaint.color = barColor
        for (i in 0 until barCount) {
            val x = i * (barW + gap)
            val bh = (height * heights[i]).coerceAtLeast(barW)
            rect.set(x, height - bh, x + barW, height.toFloat())
            canvas.drawRoundRect(rect, r, r, barPaint)
        }
    }
}

/**
 * Sleek automotive playback progress track with luminous gradient fill and glowing playhead orb.
 */
internal class MediaProgressBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var palette: CoPlayPalette = resolveDefaultPalette(context)
    private var isDark: Boolean = ColorUtils.calculateLuminance(palette.surface) < 0.5
    private var progress: Float = 0f
    private var active: Boolean = false
    private var accentOverride: Int? = null

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbCorePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    fun applyPalette(palette: CoPlayPalette) {
        this.palette = palette
        this.isDark = ColorUtils.calculateLuminance(palette.surface) < 0.5
        invalidate()
    }

    fun bind(fraction: Float, isActive: Boolean, accentColor: Int? = null) {
        val clamped = fraction.coerceIn(0f, 1f)
        if (progress == clamped && active == isActive && accentOverride == accentColor) return
        progress = clamped
        active = isActive
        accentOverride = accentColor
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val d = resources.displayMetrics.density
        val barH = (5f * d).coerceAtLeast(3.5f)
        val haloR = (7f * d).coerceAtLeast(5f)
        val thumbR = (4.2f * d).coerceAtLeast(3f)
        val padX = haloR
        val usableW = (w - padX * 2f).coerceAtLeast(1f)
        val cy = h / 2f
        val barTop = cy - barH / 2f
        val barBottom = cy + barH / 2f
        val barRadius = barH / 2f

        trackPaint.color = if (isDark) 0x26FFFFFF else 0x1C000000
        rect.set(padX, barTop, padX + usableW, barBottom)
        canvas.drawRoundRect(rect, barRadius, barRadius, trackPaint)

        if (active && progress > 0f) {
            val baseAccent = accentOverride ?: palette.accent
            val fillEnd = padX + usableW * progress
            val startColor = ColorUtils.blendARGB(baseAccent, if (isDark) Color.BLACK else baseAccent, 0.24f)
            val endColor = ColorUtils.blendARGB(baseAccent, Color.WHITE, if (isDark) 0.22f else 0.08f)
            fillPaint.shader = LinearGradient(padX, 0f, fillEnd.coerceAtLeast(padX + 1f), 0f, startColor, endColor, Shader.TileMode.CLAMP)
            rect.set(padX, barTop, fillEnd, barBottom)
            canvas.drawRoundRect(rect, barRadius, barRadius, fillPaint)

            thumbHaloPaint.color = ColorUtils.setAlphaComponent(baseAccent, if (isDark) 96 else 56)
            canvas.drawCircle(fillEnd, cy, haloR, thumbHaloPaint)
            thumbCorePaint.color = if (isDark) Color.WHITE else baseAccent
            canvas.drawCircle(fillEnd, cy, thumbR, thumbCorePaint)
        }
    }
}
