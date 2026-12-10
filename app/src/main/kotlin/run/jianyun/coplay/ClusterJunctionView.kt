package run.jianyun.coplay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import android.view.View
import run.jianyun.coplay.airplay.SafeAreaRect
import run.jianyun.coplay.hud.NavigationOutputs

internal val DEFAULT_CLUSTER_JUNCTION_RECT = SafeAreaRect(1249, 246, 1727, 652)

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
            invalidate()
        }

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val destination = RectF()

    override fun onDraw(canvas: Canvas) {
        val crop = image ?: return
        val panelWidth = EcarxClusterSession.WIDTH.toFloat()
        val panelHeight = EcarxClusterSession.HEIGHT.toFloat()
        val unit = minOf(width / panelWidth, height / panelHeight)
        if (unit <= 0f) return
        val base = canvas.save()
        canvas.translate((width - panelWidth * unit) / 2f, (height - panelHeight * unit) / 2f)
        canvas.scale(unit, unit)
        canvas.drawBitmap(crop, null, clusterJunctionBounds(crop.width, crop.height, destination,
            layoutOverride ?: DEFAULT_CLUSTER_JUNCTION_RECT), paint)
        canvas.restoreToCount(base)
        if (firstDrawPending) {
            firstDrawPending = false
            NavigationOutputs.diagnostic("junction image first draw atNs=${System.nanoTime()}")
        }
    }
}
