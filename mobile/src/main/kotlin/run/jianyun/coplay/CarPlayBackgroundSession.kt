package run.jianyun.coplay

import android.content.Context
import run.jianyun.coplay.media.AndroidMediaSink
import run.jianyun.coplay.orchestration.CarPlayController
import run.jianyun.coplay.orchestration.CarPlayStatus

internal data class CarPlaySessionDisplay(
    val width: Int,
    val height: Int,
    val rotation: Int,
    val hideTopBar: Boolean,
    val hideBottomBar: Boolean,
    // Compare unscaled startup window dimensions, not the scaled video canvas.
    val windowWidth: Int,
    val windowHeight: Int,
    /** The view areas this session declared, or null for the whole screen as one area. */
    val viewAreas: CarPlayViewAreas? = null,
    /** Whether the status bar was on screen when the session started, or null when unknown. */
    val statusBarShown: Boolean? = null,
)

/**
 * The driver keeps the status bar, and another window (the head unit's reversing camera) hid it: the window
 * grew by the bar only for a while. A new session at that size stayed scaled down below the returning bar (#643).
 */
internal fun statusBarHiddenByAnotherWindow(display: CarPlaySessionDisplay, width: Int, height: Int,
    statusBarShown: Boolean?): Boolean =
    !display.hideTopBar && display.statusBarShown == true && statusBarShown == false &&
        width == display.windowWidth && height > display.windowHeight

/** Process-local hand-off for keeping the CarPlay session alive while no Activity is visible. */
internal object CarPlayBackgroundSession {
    /** USB temporarily takes over; the saved wireless preference belongs to the driver. */
    @Volatile var usbTakeover = false
    @Volatile var active = false
    @Volatile var callPopupReady = false
    /** The running session's hotspot: a host that adopts the session never saw its HotspotReady. */
    @Volatile var hotspotReady: CarPlayStatus.HotspotReady? = null
    /** Platform registration only; controller/run/attachment generations remain in the core. */
    private class SessionHandle(val controller: CarPlayController, var stopAction: (() -> Unit) -> Unit) {
        var stopping = false
        var stopped = false
        val waiters = mutableListOf<() -> Unit>()
    }
    private var handle: SessionHandle? = null
    // Keep an in-flight registration reachable across clear and same-controller Host adoption.
    private val stoppingHandles = mutableListOf<SessionHandle>()
    private var owner: Any? = null
    @Synchronized fun isOwner(candidate: Any): Boolean = owner === candidate
    @Synchronized fun isOwner(candidate: Any, expected: CarPlayController): Boolean =
        owner === candidate && controller === expected
    @Synchronized fun hasSession(): Boolean = handle != null || stoppingHandles.isNotEmpty()

    fun stop(completion: () -> Unit = {}) {
        // A stop is the driver ending CarPlay (the host's own rebuild does not come here): a later
        // connect with Bluetooth off must say so instead of waiting for the car's radios.
        run.jianyun.coplay.network.CarRadioOutage.clear()
        val target: SessionHandle?
        val action: ((() -> Unit) -> Unit)?
        synchronized(this) {
            val current = handle ?: stoppingHandles.lastOrNull()
            // A completed batch cannot absorb another stop or its waiters: its callback may repeat.
            target = if (current?.stopped == true) {
                SessionHandle(current.controller, current.stopAction).also { handle = it }
            } else current
            action = target?.stopAction
            if (target != null && action != null) {
                target.waiters.add(completion)
                if (target.stopping) return
                target.stopping = true
                stoppingHandles.add(target)
            }
        }
        if (action == null || target == null) { completion(); return }
        action.invoke {
            val callbacks = synchronized(this) {
                if (target.stopped) return@invoke
                target.stopped = true
                target.stopping = false
                stoppingHandles.remove(target)
                target.waiters.toList().also { target.waiters.clear() }
            }
            callbacks.forEach { it() }
        }
    }

    data class Snapshot(
        val controller: CarPlayController,
        val sink: AndroidMediaSink,
        val width: Int,
        val height: Int,
        val display: CarPlaySessionDisplay,
    )

    private var controller: CarPlayController? = null
    private var sink: AndroidMediaSink? = null
    private var clusterOutput: EcarxClusterSession? = null
    private var width = 0
    private var height = 0
    private var display: CarPlaySessionDisplay? = null

    @Synchronized
    fun snapshot(): Snapshot? {
        val currentController = controller ?: return null
        val currentSink = sink ?: return null
        val currentDisplay = display ?: return null
        return Snapshot(currentController, currentSink, width, height, currentDisplay)
    }

    @Synchronized
    fun store(controller: CarPlayController, sink: AndroidMediaSink, width: Int, height: Int,
        owner: Any, display: CarPlaySessionDisplay, stop: (() -> Unit) -> Unit) {
        if (this.controller !== controller || this.sink !== sink) {
            clusterOutput?.close()
            clusterOutput = null
        }
        if (this.controller !== controller) {
            callPopupReady = false
            hotspotReady = null
        }
        handle = (handle?.takeIf { it.controller === controller }
            ?: stoppingHandles.firstOrNull { it.controller === controller }
            ?: SessionHandle(controller, stop)).also { it.stopAction = stop }
        this.owner = owner
        this.controller = controller
        this.sink = sink
        this.width = width
        this.height = height
        this.display = display
    }

    @Synchronized
    fun bindClusterOutput(context: Context, expected: CarPlayController) {
        if (controller !== expected) return
        if (clusterOutput != null) return
        if (!run.jianyun.coplay.hud.EcarxCapabilities.detect(context).identified) return
        clusterOutput = EcarxClusterSession(context.applicationContext, expected, sink ?: return)
    }

    @Synchronized
    fun clusterDiagnostics(expected: CarPlayController?): String =
        if (controller === expected) clusterOutput?.diagnostics() ?: "clusterOwner=false" else "clusterOwner=another-session"

    @Synchronized
    fun clear(expected: CarPlayController? = null, keepOwner: Boolean = false) {
        if (expected != null && controller !== expected) return
        clusterOutput?.close()
        clusterOutput = null
        controller = null
        sink = null
        if (!keepOwner) { handle = null; owner = null; usbTakeover = false }
        active = false
        callPopupReady = false
        hotspotReady = null
        width = 0
        height = 0
        display = null
    }
}

/**
 * Appends one line to the session report, for producers that are not the media sink — currently the
 * instrument-cluster bridge, which otherwise exists only in logcat.
 *
 * A named class rather than a lambda on purpose. Kotlin numbers `CarPlayHostActivity`'s lambda
 * classes by their position in the file, so one more lambda in there renames an unrelated one and
 * the class-set regression check lights up; named classes sit outside that numbering. It also gets
 * the bounded, serialised writer in [AsyncDiagnosticLog], which the bridge's own ticker thread needs.
 */
internal class HudReportSink(private val target: SessionLogFile?) : (String) -> Unit {
    override fun invoke(message: String) {
        AsyncDiagnosticLog.append(target, message)
    }
}
