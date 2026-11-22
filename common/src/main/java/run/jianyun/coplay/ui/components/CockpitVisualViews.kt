package run.jianyun.coplay.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.host.R
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Custom hardware-accelerated Canvas medallion for the Home CarPlay Hero Stage:
 * renders an ambient radial aurora glow, concentric wireless readiness rings with
 * precision cockpit calibration ticks, and an elevated glass-bezel CoPlay emblem.
 */
internal class CockpitHeroMedallionView(
    context: Context,
    private val palette: CoPlayPalette,
) : View(context) {

    private val isDark = ColorUtils.calculateLuminance(palette.surface) < 0.5
    private var glowColor: Int = palette.accent
    private var connected: Boolean = false
    private val logoDrawable: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_coplay)?.mutate()

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val bezelFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bezelStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val bezelHighlightRect = RectF()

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

        // 1. Soft radial aurora halo
        val maxRadius = size * 0.50f
        val centerAlpha = if (isDark) (if (connected) 78 else 58) else (if (connected) 50 else 38)
        val midAlpha = if (isDark) (if (connected) 28 else 18) else (if (connected) 18 else 11)
        glowPaint.shader = RadialGradient(
            cx,
            cy,
            maxRadius,
            intArrayOf(
                ColorUtils.setAlphaComponent(glowColor, centerAlpha),
                ColorUtils.setAlphaComponent(glowColor, midAlpha),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.56f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, maxRadius, glowPaint)

        // 2. Concentric precision wireless radar rings
        ringPaint.strokeWidth = (1.15f * d).coerceAtLeast(1f)
        val radii = floatArrayOf(size * 0.465f, size * 0.38f, size * 0.295f)
        val alphas = if (isDark) intArrayOf(28, 52, 92) else intArrayOf(24, 44, 76)
        for (i in radii.indices) {
            ringPaint.color = ColorUtils.setAlphaComponent(glowColor, alphas[i])
            canvas.drawCircle(cx, cy, radii[i], ringPaint)
        }

        // 2b. Subtle 12-point cockpit calibration ticks on the middle ring when medallion is hero-sized
        if (size >= 130f * d) {
            val innerR = size * 0.362f
            val outerR = size * 0.398f
            tickPaint.strokeWidth = (1.5f * d).coerceAtLeast(1f)
            for (step in 0 until 12) {
                val angle = Math.toRadians((step * 30).toDouble())
                val cardinal = step % 3 == 0
                val alpha = if (cardinal) (if (isDark) 128 else 96) else (if (isDark) 52 else 40)
                tickPaint.color = ColorUtils.setAlphaComponent(glowColor, alpha)
                val r0 = if (cardinal) innerR - 2f * d else innerR
                val r1 = if (cardinal) outerR + 2f * d else outerR
                val cosA = cos(angle).toFloat()
                val sinA = sin(angle).toFloat()
                canvas.drawLine(cx + r0 * cosA, cy + r0 * sinA, cx + r1 * cosA, cy + r1 * sinA, tickPaint)
            }
        }

        // 3. Elevated glass medallion bezel with specular top highlight
        val bezelRadius = size * 0.235f
        val topBezel = if (isDark) 0xFF2D3139.toInt() else Color.WHITE
        val bottomBezel = if (isDark) 0xFF191B20.toInt() else 0xFFEEF2F7.toInt()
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

        bezelStrokePaint.strokeWidth = (1.5f * d).coerceAtLeast(1f)
        bezelStrokePaint.color = ColorUtils.setAlphaComponent(glowColor, if (connected) 195 else 125)
        canvas.drawCircle(cx, cy, bezelRadius, bezelStrokePaint)

        val innerInset = bezelRadius - (2.2f * d)
        bezelHighlightRect.set(cx - innerInset, cy - innerInset, cx + innerInset, cy + innerInset)
        highlightPaint.strokeWidth = (1.2f * d).coerceAtLeast(1f)
        highlightPaint.color = ColorUtils.setAlphaComponent(Color.WHITE, if (isDark) 42 else 160)
        canvas.drawArc(bezelHighlightRect, 215f, 110f, false, highlightPaint)

        // 4. Crisp CoPlay vector emblem centered in the medallion
        logoDrawable?.let { drawable ->
            val iconHalf = (bezelRadius * 0.58f).toInt().coerceAtLeast(1)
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
 * Precision 270-degree circular digital instrument cluster gauge for Vehicle Telemetry tiles.
 * Renders a rounded arc track, semantic progress sweep, subtle radial center glow,
 * and either a bold centered label (e.g. gear letter "P"/"D" or "73%") or a tinted vector icon.
 */
internal class VehicleDialGaugeView(
    context: Context,
    private val palette: CoPlayPalette,
) : View(context) {

    private val isDark = ColorUtils.calculateLuminance(palette.surface) < 0.5
    private var fraction: Float = 0f
    private var dialColor: Int = palette.accent
    private var centerText: String? = null
    private var centerDrawable: Drawable? = null
    private var centerIconRes: Int = 0

    private val arcBounds = RectF()
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun bind(
        progressFraction: Float,
        semanticColor: Int,
        badgeText: String? = null,
        iconRes: Int = 0,
    ) {
        fraction = progressFraction.coerceIn(0f, 1f)
        dialColor = semanticColor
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
        val stroke = (5.2f * d).coerceAtLeast(3f)
        val inset = stroke / 2f + (3f * d)
        val half = size / 2f - inset
        arcBounds.set(cx - half, cy - half, cx + half, cy + half)

        // Subtle inner ambient disc
        glowPaint.shader = RadialGradient(
            cx,
            cy,
            half * 0.92f,
            intArrayOf(
                ColorUtils.setAlphaComponent(dialColor, if (isDark) 34 else 22),
                Color.TRANSPARENT,
            ),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, half * 0.92f, glowPaint)

        // 270-degree background instrument arc (135° to 405°)
        trackPaint.strokeWidth = stroke
        trackPaint.color = if (isDark) 0x22FFFFFF else 0x18000000
        canvas.drawArc(arcBounds, 135f, 270f, false, trackPaint)

        // Foreground semantic arc sweep
        if (fraction > 0.005f) {
            progressPaint.strokeWidth = stroke
            progressPaint.color = dialColor
            canvas.drawArc(arcBounds, 135f, (270f * fraction).coerceAtLeast(6f), false, progressPaint)
        }

        // Center content: bold gear / percentage text or crisp vector icon
        val label = centerText
        if (!label.isNullOrBlank()) {
            textPaint.color = dialColor
            textPaint.textSize = if (label.length <= 1) size * 0.34f else size * 0.22f
            val fm = textPaint.fontMetrics
            val baseline = cy - (fm.ascent + fm.descent) / 2f
            canvas.drawText(label, cx, baseline, textPaint)
        } else {
            centerDrawable?.let { drawable ->
                drawable.setTint(dialColor)
                val iconHalf = (size * 0.17f).toInt().coerceAtLeast(1)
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
 * Sculptural rounded-square album art view for the Home Music card.
 * Draws center-cropped rounded album artwork when available, or a refined automotive
 * concentric vinyl-disc emblem when idle or waiting for cover transfer.
 */
internal class AlbumArtworkView(
    context: Context,
    private val palette: CoPlayPalette,
) : View(context) {

    private val isDark = ColorUtils.calculateLuminance(palette.surface) < 0.5
    private var artworkBitmap: Bitmap? = null
    private var active: Boolean = false
    private val fallbackIcon: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_dp_audio)?.mutate()

    private val clipPath = Path()
    private val boundsF = RectF()
    private val srcRect = Rect()
    private val dstRect = Rect()
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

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
        val radius = 16f * d
        boundsF.set(0f, 0f, w, h)

        val saveCount = canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(boundsF, radius, radius, Path.Direction.CW)
        canvas.clipPath(clipPath)

        val bmp = artworkBitmap?.takeUnless { it.isRecycled }
        if (bmp != null && bmp.width > 0 && bmp.height > 0) {
            val scale = maxOf(w / bmp.width, h / bmp.height)
            val cropW = (w / scale).toInt().coerceIn(1, bmp.width)
            val cropH = (h / scale).toInt().coerceIn(1, bmp.height)
            val sx = (bmp.width - cropW) / 2
            val sy = (bmp.height - cropH) / 2
            srcRect.set(sx, sy, sx + cropW, sy + cropH)
            dstRect.set(0, 0, width, height)
            canvas.drawBitmap(bmp, srcRect, dstRect, bitmapPaint)
        } else {
            val topCol = if (isDark) {
                if (active) ColorUtils.blendARGB(palette.surface, palette.accent, 0.16f) else 0xFF23252A.toInt()
            } else {
                if (active) ColorUtils.blendARGB(Color.WHITE, palette.accent, 0.10f) else 0xFFEDEFF3.toInt()
            }
            val botCol = if (isDark) 0xFF17181C.toInt() else 0xFFE3E7EE.toInt()
            bgPaint.shader = LinearGradient(0f, 0f, 0f, h, topCol, botCol, Shader.TileMode.CLAMP)
            canvas.drawRect(boundsF, bgPaint)

            val cx = w / 2f
            val cy = h / 2f
            val minSide = min(w, h)
            val tint = if (active) palette.accent else palette.secondaryText
            groovePaint.strokeWidth = (1f * d).coerceAtLeast(1f)
            val grooveRadii = floatArrayOf(minSide * 0.40f, minSide * 0.31f, minSide * 0.22f)
            val grooveAlphas = if (active) intArrayOf(34, 58, 92) else intArrayOf(22, 34, 48)
            for (i in grooveRadii.indices) {
                groovePaint.color = ColorUtils.setAlphaComponent(tint, grooveAlphas[i])
                canvas.drawCircle(cx, cy, grooveRadii[i], groovePaint)
            }

            fallbackIcon?.let { icon ->
                icon.setTint(tint)
                val iconHalf = (minSide * 0.165f).toInt().coerceAtLeast(1)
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

        // Subtle specular border rim
        val stroke = (1f * d).coerceAtLeast(1f)
        rimPaint.strokeWidth = stroke
        rimPaint.color = when {
            bmp != null -> if (isDark) 0x2EFFFFFF else 0x1F000000
            active -> ColorUtils.setAlphaComponent(palette.accent, if (isDark) 0x66 else 0x55)
            isDark -> 0x1AFFFFFF
            else -> 0x16000000
        }
        boundsF.inset(stroke / 2f, stroke / 2f)
        canvas.drawRoundRect(boundsF, radius, radius, rimPaint)
    }
}

/**
 * Sleek automotive playback progress track with luminous fill and subtle playhead dot.
 */
internal class MediaProgressBarView(
    context: Context,
    private val palette: CoPlayPalette,
) : View(context) {

    private val isDark = ColorUtils.calculateLuminance(palette.surface) < 0.5
    private var progress: Float = 0f
    private var active: Boolean = false

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    fun bind(fraction: Float, isActive: Boolean) {
        val clamped = fraction.coerceIn(0f, 1f)
        if (progress == clamped && active == isActive) return
        progress = clamped
        active = isActive
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val d = resources.displayMetrics.density
        val barH = (4.5f * d).coerceAtLeast(3f)
        val thumbR = (4.5f * d).coerceAtLeast(3f)
        val padX = thumbR
        val usableW = (w - padX * 2f).coerceAtLeast(1f)
        val cy = h / 2f
        val barTop = cy - barH / 2f
        val barBottom = cy + barH / 2f
        val barRadius = barH / 2f

        trackPaint.color = if (isDark) 0x26FFFFFF else 0x1A000000
        rect.set(padX, barTop, padX + usableW, barBottom)
        canvas.drawRoundRect(rect, barRadius, barRadius, trackPaint)

        if (active && progress > 0f) {
            val fillEnd = padX + usableW * progress
            val startColor = if (isDark) ColorUtils.blendARGB(palette.accent, 0xFF00998C.toInt(), 0.30f) else palette.accent
            val endColor = if (isDark) ColorUtils.blendARGB(palette.accent, Color.WHITE, 0.16f) else palette.accent
            fillPaint.shader = LinearGradient(padX, 0f, fillEnd.coerceAtLeast(padX + 1f), 0f, startColor, endColor, Shader.TileMode.CLAMP)
            rect.set(padX, barTop, fillEnd, barBottom)
            canvas.drawRoundRect(rect, barRadius, barRadius, fillPaint)

            thumbPaint.color = palette.accent
            canvas.drawCircle(fillEnd, cy, thumbR, thumbPaint)
        }
    }
}
