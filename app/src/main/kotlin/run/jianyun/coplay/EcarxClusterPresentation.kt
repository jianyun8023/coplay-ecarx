package run.jianyun.coplay

import android.app.Presentation
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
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
    private val prefs = AirPlayPersistence.preferences(context)
    private val junctionLayoutListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == AirPlayPersistence.KEY_CLUSTER_JUNCTION_RECT) {
            junction?.layoutOverride = AirPlayPersistence.loadClusterJunctionRect(context)
            updateLanePreviewLayout()
        }
    }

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
        updateLanePreviewLayout()
    }

    private fun updateLanePreviewLayout() {
        val crop = junction?.takeIf { it.layoutOverride == null }?.image
        lanePreview?.setJunctionBottom(crop?.let { clusterJunctionBounds(it.width, it.height, RectF()).bottom })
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
            addView(overlay, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(preview, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(junctionView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        })
    }

    override fun onStart() {
        super.onStart()
        prefs.registerOnSharedPreferenceChangeListener(junctionLayoutListener)
        junction?.layoutOverride = AirPlayPersistence.loadClusterJunctionRect(context)
        updateLanePreviewLayout()
    }

    override fun onStop() {
        prefs.unregisterOnSharedPreferenceChangeListener(junctionLayoutListener)
        texture?.close()
        texture = null
        strip = null
        lanePreview = null
        junction = null
        super.onStop()
    }
}
