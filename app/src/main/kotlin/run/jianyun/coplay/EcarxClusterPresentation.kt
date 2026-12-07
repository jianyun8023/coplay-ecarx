package run.jianyun.coplay

import android.app.Presentation
import android.content.Context
import android.os.Bundle
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import run.jianyun.coplay.hud.LaneVisionStatus

internal class EcarxClusterPresentation(
    context: Context,
    display: Display,
    private val onSurface: (Surface?) -> Unit,
    private val onPresented: (Surface) -> Unit = {},
) : Presentation(context, display) {

    private var texture: ClusterVideoTexture? = null
    private var strip: ClusterGuidanceStripView? = null
    private var lanePreview: ClusterLanePreviewView? = null
    private var junction: ClusterJunctionView? = null
    private var stripContent: ClusterGuidanceStrip.Line? = null
    private var stripNight = false
    private var videoSize = 1920 to 720

    fun setVideoSize(width: Int, height: Int) {
        if (videoSize.first == width && videoSize.second == height) return
        videoSize = width to height
        texture?.setVideoSize(width, height)
    }

    fun setGuidance(line: ClusterGuidanceStrip.Line?, night: Boolean) {
        if (stripContent == line && stripNight == night) return
        stripContent = line
        stripNight = night
        strip?.apply {
            content = line
            this.night = night
        }
    }

    fun setLanePreview(preview: LaneVisionStatus?) { lanePreview?.setPreview(preview) }

    fun setJunctionImage(image: Bitmap?) {
        val junction = junction ?: return
        if (junction.image === image) return
        junction.image = image
        lanePreview?.setJunctionBottom(image?.let { clusterJunctionBounds(it.width, it.height, RectF()).bottom })
    }

    fun guidanceText(): String = stripContent?.text ?: "none"

    fun videoGeometryDiagnostics(): String {
        val mode = display.mode
        val decor = window?.peekDecorView()
        val content = texture?.parent as? View
        val sizes = listOf(
            "displayMode" to (mode.physicalWidth to mode.physicalHeight),
            "windowDecor" to (decor?.width to decor?.height),
            "contentLayout" to (content?.width to content?.height),
            "textureLayout" to (texture?.width to texture?.height),
            "surfaceCallback" to (texture?.surfaceCallbackSize?.first to texture?.surfaceCallbackSize?.second),
            "expectedVideo" to videoSize,
        )
        return sizes.joinToString(" ") { (name, size) ->
            val (width, height) = size
            "$name=" + if (width != null && height != null && width > 0 && height > 0) "${width}x$height" else "unknown"
        } + " decodedVideo=unobserved"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        val view = ClusterVideoTexture(context, onPresented = onPresented, onSurface = onSurface)
        texture = view
        view.setVideoSize(videoSize.first, videoSize.second)
        val overlay = ClusterGuidanceStripView(context).apply {
            content = stripContent
            night = stripNight
        }
        strip = overlay
        val preview = ClusterLanePreviewView(context).also { lanePreview = it }
        val junctionView = ClusterJunctionView(context).also { junction = it }
        setContentView(FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
            addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(junctionView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(overlay, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(preview, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        })
    }

    override fun onStop() {
        texture?.close()
        texture = null
        strip = null
        lanePreview = null
        junction = null
        super.onStop()
    }
}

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
