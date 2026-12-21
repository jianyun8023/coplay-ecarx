package run.jianyun.coplay.hud

import android.content.Context
import run.jianyun.coplay.iap2.wire.Iap2Frame
import java.nio.ByteBuffer

enum class ClusterMapIntent { NO_ROUTE, HIDDEN, SHOWN }

internal data class LaneVisionFrameTiming(
    val pixelsReadyAtNanos: Long,
    val convertedAtNanos: Long,
    val analysisStartedAtNanos: Long = convertedAtNanos,
    val analyzedAtNanos: Long = analysisStartedAtNanos,
    val analysis: LaneFrameAnalysis.Kind = LaneFrameAnalysis.Kind.NONE,
)

object NavigationOutputs {
    @Volatile private var useEcarx = false
    @Volatile private var currentSession: (() -> Boolean)? = null

    @Volatile internal var debugLogsEnabled: () -> Boolean = { false }

    @Volatile internal var requestNavigationExit: ((Long) -> Boolean)? = null

    private val diagnosticLock = Any()
    private val diagnosticBacklog = ArrayDeque<String>()
    private var diagnosticSink: ((String) -> Unit)? = null
    private var sessionNumber = 0L
    private var requestNumber = 0L
    private var requestId: Long? = null
    private val requests = linkedMapOf<Long, Pair<Long, Long>>()
    private var terminalSeen = false
    private data class CleanupContext(val session: Long, val requestId: Long?)
    private val cleanupContext = ThreadLocal<CleanupContext>()
    private val processStartedNanos = System.nanoTime()

    fun diagnostic(event: String, id: Long? = null) = synchronized(diagnosticLock) {
        val elapsedMs = (System.nanoTime() - processStartedNanos) / 1_000_000
        val context = cleanupContext.get()
        val request = id ?: if (context != null) context.requestId else requestId
        val origin = requests[request]
        val age = if (origin != null) " requestAgeMs=${(System.nanoTime() - origin.second) / 1_000_000} association=${if (request == requestId) "active" else "ended"}" else ""
        val line = "navigation session=${origin?.first ?: context?.session ?: sessionNumber} request=${request ?: "none"} tMs=$elapsedMs$age $event"
        val sink = diagnosticSink
        if (sink != null) sink(line) else {
            if (diagnosticBacklog.size >= 128) diagnosticBacklog.removeFirst()
            diagnosticBacklog.addLast(line)
        }
    }

    internal fun navigationExitAction(): Long = synchronized(diagnosticLock) {
        if (requestId != null) diagnostic("exit association replaced")
        requestId = ++requestNumber
        if (requests.size >= 128) requests.remove(requests.keys.first())
        requests[requestNumber] = sessionNumber to System.nanoTime()
        terminalSeen = false
        diagnostic("exit action=2")
        requestNumber
    }

    internal fun navigationExitTerminal(state: Int) = synchronized(diagnosticLock) {
        if (requestId != null && !terminalSeen) {
            terminalSeen = true
            diagnostic("exit phoneState=$state")
        }
    }

    internal fun navigationExitFinished(reason: String) = synchronized(diagnosticLock) {
        val context = cleanupContext.get()
        if (requestId != null && (context == null || context.requestId == requestId)) {
            diagnostic("exit association finished reason=$reason terminalSeen=$terminalSeen")
            requestId = null
        }
    }

    private val mqtt = EcarxNavigationMqttObserver({ diagnostic(it) }, debugLogsEnabled = { debugLogsEnabled() })
    private val ecarx = NavigationOutputWorker("coplay-ecarx-output", EcarxHudBridge::clear)
    private val laneFrameAnalysis = LaneFrameAnalysis()
    private val laneAnalysis = NavigationOutputWorker("coplay-lane-analysis") {}

    internal fun scopedClear(clear: () -> Unit = EcarxHudBridge::clear): () -> Unit {
        val context = synchronized(diagnosticLock) { CleanupContext(sessionNumber, requestId) }
        return {
            cleanupContext.set(context)
            try { clear() } finally { cleanupContext.remove() }
        }
    }

    fun recoverFactoryNavigationIfIdle(context: Context, onSettled: (() -> Unit)? = null) =
        EcarxHudBridge.recoverFactoryNavigationIfIdle(context.applicationContext, onSettled)

    fun onAppOpened(context: Context) {
        val app = context.applicationContext
        recoverFactoryNavigationIfIdle(app)
        if (!EcarxCapabilities.detect(app).identified) return
        EcarxHudBridge.initialize(app)
    }

    fun start(context: Context) {
        val app = context.applicationContext
        useEcarx = EcarxCapabilities.detect(app).identified
        if (useEcarx) {
            laneAnalysis.start {}
            ecarx.start(clear = scopedClear()) {
                mqtt.start()
                recoverFactoryNavigationIfIdle(app)
                EcarxHudBridge.initialize(app)
                EcarxHudBridge.setCurrentSession(currentSession)
            }
        }
    }

    fun requestPresentation(context: Context, show: Boolean, origin: String = ""): Boolean {
        EcarxHudBridge.initialize(context)
        return EcarxHudBridge.applyPresentation(show, origin).ok
    }

    fun diagnosticReport(context: Context): String = EcarxHudBridge.diagnostics(context) + "\n" + mqtt.diagnosticReport()

    fun hasActiveAmapGuidance(): Boolean = useEcarx && EcarxHudBridge.hasActiveAmapGuidance()

    fun laneVisionTicket(host: Any, observer: LaneVisionObserver? = null): Long? =
        if (useEcarx) EcarxHudBridge.laneVisionTicket(host, observer) else null

    fun laneVisionStatus(): LaneVisionStatus? = if (useEcarx) EcarxHudBridge.laneVisionStatus() else null

    fun laneVisionCaptureUnavailable(host: Any) {
        if (useEcarx) EcarxHudBridge.laneVisionCaptureUnavailable(host)
    }

    fun detachLaneVision(host: Any) {
        if (useEcarx) EcarxHudBridge.detachLaneVision(host)
    }

    fun submitLaneVisionFrame(host: Any, capturedAt: Long, width: Int, height: Int, rowStride: Int = 0, rgba: ByteBuffer? = null) {
        val pixelsReady = System.nanoTime()
        if (!useEcarx) return
        val binding = EcarxHudBridge.laneVisionBinding(host) ?: return
        val ticket = binding.ticket
        val frame = if (rgba == null) 0L else NativeHudPublication.captureLaneFrame(
            rgba, width, height, rowStride, collectMaterials = binding.observer != null,
        )
        val converted = System.nanoTime()
        val release = if (frame == 0L) null else ({ NativeHudPublication.releaseLaneFrame(frame) })
        var timing = LaneVisionFrameTiming(pixelsReady, converted)
        laneAnalysis.handOffLatest(ecarx, release, prepare = {
            val started = System.nanoTime()
            val kind = if (EcarxHudBridge.laneVisionSampleTicket(host) == ticket) {
                laneFrameAnalysis.analyze(ticket, frame, capturedAt)
            } else LaneFrameAnalysis.Kind.NONE
            timing = LaneVisionFrameTiming(pixelsReady, converted, started, System.nanoTime(), kind)
        }) { EcarxHudBridge.laneVisionFrame(ticket, capturedAt, frame, timing) }
    }

    fun ecarxChanged() {
        if (useEcarx) ecarx.submit { EcarxHudBridge.settingsChanged() }
    }

    fun mapModeChanged() {
        if (useEcarx) ecarx.submit { EcarxHudBridge.mapModeChanged() }
    }

    fun attachReport(sink: (String) -> Unit) {
        synchronized(diagnosticLock) {
            diagnosticSink = sink
            diagnosticBacklog.forEach(sink)
            diagnosticBacklog.clear()
        }
        EcarxHudBridge.attachReport(sink)
    }

    fun setClusterPanelOwner(owner: ((ClusterMapIntent) -> Unit)?) {
        EcarxHudBridge.setClusterPanelOwner(owner)
    }

    fun clearClusterPanelOwner(expected: (ClusterMapIntent) -> Unit) {
        EcarxHudBridge.clearClusterPanelOwner(expected)
    }

    internal fun onFrame(frame: Iap2Frame, source: String = "unspecified") {
        if (frame.messageId != RouteGuidanceState.ROUTE_GUIDANCE_UPDATE &&
            frame.messageId != RouteGuidanceState.ROUTE_GUIDANCE_MANEUVER_UPDATE &&
            frame.messageId != 0x5204
        ) {
            return
        }
        val owned = frame
        if (useEcarx) ecarx.submit { EcarxHudBridge.onFrame(owned, source) }
    }

    internal fun onSessionActive(debugLogs: () -> Boolean = { false }, requestExit: ((Long) -> Boolean)? = null, newSession: Boolean = true, replacePrevious: Boolean = false, isCurrent: () -> Boolean) {
        val clearPrevious = if (replacePrevious) scopedClear() else null
        if (newSession) synchronized(diagnosticLock) {
            navigationExitFinished("session-replaced")
            sessionNumber++
            diagnostic("session active")
        }
        debugLogsEnabled = debugLogs
        requestNavigationExit = requestExit
        currentSession = isCurrent
        if (useEcarx) ecarx.submit {
            clearPrevious?.invoke()
            EcarxHudBridge.setCurrentSession(isCurrent)
        }
    }

    fun endNow() {
        diagnostic("session closing")
        requestNavigationExit = null
        debugLogsEnabled = { false }
        currentSession = null
        laneAnalysis.clear(laneFrameAnalysis::close)
        ecarx.clear(scopedClear { try { EcarxHudBridge.clear() } finally { mqtt.stop() } })
    }
}
