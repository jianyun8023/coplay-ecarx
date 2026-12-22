package run.jianyun.coplay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.Log
import android.view.View
import run.jianyun.coplay.airplay.SafeAreaRect
import run.jianyun.coplay.hud.NavigationOutputs

internal val DEFAULT_CLUSTER_JUNCTION_RECT = SafeAreaRect(1249, 246, 1727, 652)

private val ABOVE_GUIDANCE_RECT = DEFAULT_CLUSTER_JUNCTION_RECT.copy(bottom = CLUSTER_GUIDANCE_TOP.toInt() - 16)

internal fun clusterJunctionBounds(
    imageWidth: Int,
    imageHeight: Int,
    out: RectF,
    frame: SafeAreaRect = DEFAULT_CLUSTER_JUNCTION_RECT,
): RectF {
    val scale = minOf(frame.width.toFloat() / imageWidth, frame.height.toFloat() / imageHeight)
    val halfWidth = imageWidth * scale / 2f
    val centerX = (frame.left + frame.right) / 2f
    out.set(centerX - halfWidth, frame.top.toFloat(), centerX + halfWidth, frame.top + imageHeight * scale)
    return out
}

internal class ClusterJunctionView(context: Context) : View(context) {
    private var firstDrawPending = false

    var layoutOverride: SafeAreaRect? = null
        set(value) {
            if (field == value) return
            field = value
            rebuild()
            invalidate()
        }

    var image: Bitmap? = null
        set(value) {
            if (field === value) return
            if ((field == null) != (value == null)) {
                firstDrawPending = value != null
                Log.i("CoPlay-Junction", "visible=${value != null}")
            }
            field = value
            paint.shader = value?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
            rebuild()
            invalidate()
        }

    private var night = false
    private var defaultFrame = DEFAULT_CLUSTER_JUNCTION_RECT

    fun setGuidance(night: Boolean, stripVisible: Boolean) {
        val frame = if (stripVisible) ABOVE_GUIDANCE_RECT else DEFAULT_CLUSTER_JUNCTION_RECT
        if (night == this.night && frame == defaultFrame) return
        this.night = night
        defaultFrame = frame
        rebuild()
        invalidate()
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f
    }
    private val outline = Path()
    private val destination = RectF()
    private val transform = Matrix()

    private fun rebuild() {
        val crop = image ?: return
        val bounds = clusterJunctionBounds(crop.width, crop.height, destination,
            layoutOverride ?: defaultFrame)
        transform.setScale(bounds.width() / crop.width, bounds.height() / crop.height)
        transform.postTranslate(bounds.left, bounds.top)
        paint.shader.setLocalMatrix(transform)
        bounds.inset(rim.strokeWidth / 2f, rim.strokeWidth / 2f)
        outline.continuousRect(bounds)
        val colors = if (night) NIGHT_RIM else DAY_RIM
        rim.shader = LinearGradient(bounds.left, bounds.top, bounds.right, bounds.bottom,
            colors, RIM_STOPS, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        if (image == null) return
        val panelWidth = EcarxClusterSession.WIDTH.toFloat()
        val panelHeight = EcarxClusterSession.HEIGHT.toFloat()
        val unit = minOf(width / panelWidth, height / panelHeight)
        if (unit <= 0f) return
        val base = canvas.save()
        canvas.translate((width - panelWidth * unit) / 2f, (height - panelHeight * unit) / 2f)
        canvas.scale(unit, unit)
        canvas.drawPath(outline, paint)
        canvas.drawPath(outline, rim)
        canvas.restoreToCount(base)
        if (firstDrawPending) {
            firstDrawPending = false
            NavigationOutputs.diagnostic("junction image first draw atNs=${System.nanoTime()}")
        }
    }

    private companion object {
        val RIM_STOPS = floatArrayOf(0f, 0.28f, 0.7f, 1f)
        val DAY_RIM = intArrayOf(0xF5FFFFFF.toInt(), 0xAEDFF5FF.toInt(), 0x55182D43, 0x882A4054.toInt())
        val NIGHT_RIM = intArrayOf(0xADF2FCFF.toInt(), 0x65E1F6FF, 0x37BDDEFF, 0x83E6FAFF.toInt())
    }
}

private fun Path.continuousRect(rect: RectF) {
    val r = minOf(rect.width(), rect.height()) * 0.137f
    val reach = 1.529f * r
    val shoulder = 1.089f * r
    val tangent = 0.868f * r
    val near = 0.075f * r
    val far = 0.6315f * r
    val a = 0.169f * r
    val b = 0.373f * r
    val left = rect.left
    val right = rect.right
    val top = rect.top
    val bottom = rect.bottom
    rewind()
    moveTo(left + reach, top)
    lineTo(right - reach, top)
    cubicTo(right - shoulder, top, right - tangent, top, right - far, top + near)
    cubicTo(right - b, top + a, right - a, top + b, right - near, top + far)
    cubicTo(right, top + tangent, right, top + shoulder, right, top + reach)
    lineTo(right, bottom - reach)
    cubicTo(right, bottom - shoulder, right, bottom - tangent, right - near, bottom - far)
    cubicTo(right - a, bottom - b, right - b, bottom - a, right - far, bottom - near)
    cubicTo(right - tangent, bottom, right - shoulder, bottom, right - reach, bottom)
    lineTo(left + reach, bottom)
    cubicTo(left + shoulder, bottom, left + tangent, bottom, left + far, bottom - near)
    cubicTo(left + b, bottom - a, left + a, bottom - b, left + near, bottom - far)
    cubicTo(left, bottom - tangent, left, bottom - shoulder, left, bottom - reach)
    lineTo(left, top + reach)
    cubicTo(left, top + shoulder, left, top + tangent, left + near, top + far)
    cubicTo(left + a, top + b, left + b, top + a, left + far, top + near)
    cubicTo(left + tangent, top, left + shoulder, top, left + reach, top)
    close()
}
