package run.jianyun.coplay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import android.view.View

internal const val CLUSTER_JUNCTION_LEFT = 1340f
internal const val CLUSTER_JUNCTION_TOP = 100f
internal const val CLUSTER_JUNCTION_RIGHT = 1712f
internal const val CLUSTER_JUNCTION_BOTTOM = 432f

internal fun clusterJunctionBounds(imageWidth: Int, imageHeight: Int, out: RectF): RectF {
    val scale = minOf((CLUSTER_JUNCTION_RIGHT - CLUSTER_JUNCTION_LEFT) / imageWidth,
        (CLUSTER_JUNCTION_BOTTOM - CLUSTER_JUNCTION_TOP) / imageHeight)
    val halfWidth = imageWidth * scale / 2f
    val centerX = (CLUSTER_JUNCTION_LEFT + CLUSTER_JUNCTION_RIGHT) / 2f
    out.set(centerX - halfWidth, CLUSTER_JUNCTION_TOP, centerX + halfWidth, CLUSTER_JUNCTION_TOP + imageHeight * scale)
    return out
}

internal class ClusterJunctionView(context: Context) : View(context) {
    var image: Bitmap? = null
        set(value) {
            if (field === value) return
            if ((field == null) != (value == null)) Log.i("CoPlay-Junction", "visible=${value != null}")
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
        canvas.drawBitmap(crop, null, clusterJunctionBounds(crop.width, crop.height, destination), paint)
        canvas.restoreToCount(base)
    }
}
