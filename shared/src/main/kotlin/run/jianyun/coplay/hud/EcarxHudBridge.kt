package run.jianyun.coplay.hud


import android.content.Context
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import run.jianyun.coplay.glance.CarPlayGlance
import run.jianyun.coplay.shared.R
import run.jianyun.coplay.iap2.message.Iap2LaneGuidance
import run.jianyun.coplay.iap2.wire.Iap2Frame
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal object EcarxHudBridge {
    private val dimHandler by lazy {
        Handler(HandlerThread("coplay-ecarx-dim").apply { start() }.looper)
    }
    private const val TAG = "CoPlay-ECARX-HUD"

    private const val REPORT_BACKLOG = 24

    private const val NAVI_STATUS_ACTIVE = EcarxDimApi.NAVIGATION_SNAPSHOT_ACTIVE
    private const val NAVI_STATUS_IDLE = EcarxDimApi.NAVIGATION_SNAPSHOT_IDLE

    private const val DRIVING_DIRECTION_UNKNOWN = 0

    private const val SVG_DOC =
        "<svg width=\"%s\" height=\"%s\" xmlns=\"http://www.w3.org/2000/svg\">\n   %s   %s</svg>"
    private const val SVG_PATH = "<path  d=\"%sZ\" stroke-width=\"%s\" stroke=\"%s\" fill=\"%s\"/>\n"
    private const val SVG_SIZE = 255
    private const val SVG_EDGE = "rgb(88,90,102)"
    private const val SVG_CORE = "rgb(255,255,255)"
    private const val SVG_EDGE_WIDTH = "28.235294"
    private const val SVG_CORE_WIDTH = "3"
    private const val SVG_HALF = SVG_SIZE / 2f
    private const val SVG_RADIUS = SVG_SIZE * 0.34f
    private const val SVG_SCALE = SVG_RADIUS / 100f

    private const val STEM_X = 28
    private const val STEM_BOTTOM = 112
    private const val ARM_LENGTH = 74
    private const val HEAD_LENGTH = 52
    private const val HEAD_HALF = 38
    private const val SLIGHT_CORNER_Y = -6
    private const val TURN_CORNER_Y = -26
    private const val SHARP_CORNER_Y = -54
    private const val UTURN_LEG = 46
    private const val UTURN_CORNER_Y = -30
    private const val UTURN_ARM_Y = 30
    private const val RING_CENTRE_Y = 26
    private const val RING_RADIUS = 72
    private const val PIN_CENTRE_Y = -24
    private const val PIN_RADIUS = 48
    private const val PIN_SHOULDER = 34
    private const val PIN_TIP_Y = 78

    private const val ARC_STEPS = 12

    private const val ARROW_OFF = "off"


    private val lock = Any()
    private var epochSeconds: () -> Long = { System.currentTimeMillis() / 1000 }
    private var currentSession: (() -> Boolean)? = null
    private val route = RouteGuidanceState(liveSession = { currentSession?.invoke() == true })
    private var context: Context? = null
    private var ecarxDetected = false
    private var dim: EcarxDimApi.DimHandle? = null
    private var navi: EcarxDimApi.NaviHandle? = null
    private var protocol: Any? = null
    private var dimCallback: Any? = null
    private var naviCallback: Any? = null
    private var reportSink: ((String) -> Unit)? = null
    private val unreported = ArrayDeque<String>()
    private var tickerStarted = false
    private var displayWatchRegistered = false

    private val publication = HudPublicationState()
    data class LaneVisionCaptureBinding(val host: Any, val ticket: Long, val observer: LaneVisionObserver?)
    @Volatile private var laneVisionCapture: LaneVisionCaptureBinding? = null
    private var laneVisionEpoch = 0L
    private var laneVisionProtocolSeen = false
    private var laneVisionActive = false
    private var laneVisionNotBeforeNanos = System.nanoTime()
    private var laneVisionLastFrameNanos: Long? = null
    private var laneVisionCaptureFailure: LaneVisionStatus.Reason? = null
    private var lastLaneVisionStatus = ""
    private var lastLaneVisionDrop = ""
    private var lastLaneVisionReset = "not-started"
    private val expireLaneVision = Runnable {
        synchronized(lock) {
            pushLaneLocked(false)
            reportLaneVisionStatus()
            scheduleLaneVisionExpiry()
        }
    }
    private var startupReleaseOrigin = "none"

    private var presentedPackage: String? = null

    private var routeNumber = 0L
    private enum class Phase { Idle, Waiting, Guiding, Gap }
    private var phase = Phase.Idle
    private var routeSinceMs = 0L
    private var lastInputShape = ""
    private var lastLaneInput = ""
    private var reassertCount = 0L
    private var visibilityCount = 0L
    private var lastReassertOutcome = ""
    private var lastProjectionOutcome = ""
    private var lastLaneOutcome = ""
    private var lastWithdrawalOutcome = ""
    private var lastDestinationOutcome = ""
    private var lastRawOption: Int? = null
    private var lastArrowChannel: String? = null
    private var lastNavigationRefreshOutcome: String? = null
    private var lastGuidanceEnd = "none"

    private var clusterPresentationRequested: ((ClusterMapIntent) -> Unit)? = null

    private val mapIntent: ClusterMapIntent get() =
        if (context?.let(EcarxOutputSettings::mapMode) == EcarxOutputSettings.MapMode.OFF) ClusterMapIntent.HIDDEN
        else publication.mapIntent(cruiseShown, true)

    private val cruiseShown: Boolean get() {
        if (!publication.cruiseShown(true, true)) return false
        val enabled = context?.let(EcarxOutputSettings::cruiseMap) == true
        return publication.cruiseShown(enabled, enabled && currentSession?.invoke() == true)
    }

    private fun idleWanted(app: Context) = EcarxOutputSettings.cruiseMap(app)

    fun setClusterPanelOwner(owner: ((ClusterMapIntent) -> Unit)?) = synchronized(lock) {
        clusterPresentationRequested = owner
        owner?.invoke(mapIntent)
    }

    fun clearClusterPanelOwner(expected: (ClusterMapIntent) -> Unit) = synchronized(lock) {
        if (clusterPresentationRequested === expected) clusterPresentationRequested = null
    }

    private val displayWatch = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            nudgeProjection("display $displayId added")
        }

        override fun onDisplayRemoved(displayId: Int) {
            nudgeProjection("display $displayId removed")
        }

        override fun onDisplayChanged(displayId: Int) = Unit
    }

    fun recoverFactoryNavigationIfIdle(app: Context, onSettled: (() -> Unit)? = null) = synchronized(lock) {
        if (publication.guidanceActive || publication.hudActive) {
            onSettled?.invoke()
            return@synchronized
        }
        report(EcarxFactoryNavigationRestore.restoreIfPausedByUs(app, onSettled))
    }

    fun initialize(appContext: Context) = synchronized(lock) {
        if (context != null) return@synchronized
        val app = appContext.applicationContext
        context = app
        ecarxDetected = EcarxCapabilities.detect(app).identified
        if (!ecarxDetected) {
            report("ECARX identity absent, output disabled: ${EcarxCapabilities.describe(app)}")
            return@synchronized
        }
        publication.clusterVisibleWanted = idleWanted(app)
        publication.presentationOption = 0
        val pending = EcarxOutputSettings.presentationReleasePending(app)
        publication.releaseStalePresentation = pending
        startupReleaseOrigin = if (pending) "pending" else "none"
        publication.startupReleaseAttempts = 0
        publication.startupReleaseCountdown = 0
        if (publication.releaseStalePresentation) EcarxOutputSettings.setPresentationReleasePending(app, true)
        reclaimLocked()
        watchDisplaysLocked(app)
        report(
            "DIM ready navi=${navi != null} protocol=${protocol != null} " +
                "dimCb=${dimCallback != null} naviCb=${naviCallback != null} " +
                "projection=${publication.presentationWanted} ${EcarxCapabilities.describe(app)}",
        )
        report("cluster visibility default wanted=${publication.clusterVisibleWanted} platformOption=unknown")
        startTickerLocked()
    }

    fun attachReport(sink: (String) -> Unit) = synchronized(lock) {
        reportSink = sink
        EcarxDimApi.attachReport(sink)
        EcarxProjectionChannel.attachReport(sink)
        unreported.forEach(sink)
        unreported.clear()
    }

    private fun report(line: String) {
        Log.i(TAG, line)
        val sink = reportSink
        if (sink != null) {
            sink(line)
            return
        }
        while (unreported.size >= REPORT_BACKLOG) unreported.removeFirst()
        unreported.addLast(line)
    }

    private fun reclaimLocked(): Boolean {
        val app = context ?: return false
        val hadNavi = navi != null
        if (dim == null && Looper.myLooper() == null) {
            dimHandler.post { synchronized(lock) { reclaimLocked() } }
            return false
        }
        if (dim == null) dim = EcarxDimApi.createDimInteraction(app)
        val interaction = dim ?: return false
        if (navi == null) navi = EcarxDimApi.naviInteraction(interaction)
        if (protocol == null) protocol = EcarxDimApi.dimProtocolManager(app)
        if (dimCallback == null) {
            val main = Handler(Looper.getMainLooper())
            dimCallback = EcarxDimApi.registerInteractionCallback(interaction, "coplay") { option ->
                main.post {
                    synchronized(lock) {
                        if (lastRawOption != option) {
                            NavigationOutputs.diagnostic("map option=$option firstSinceBoundary=${lastRawOption == null} source=platform driverInput=unknown")
                            lastRawOption = option
                        }
                        val show = publication.platformOption(option, idleWanted(app)) ?: return@synchronized
                        setVisibilityIntent(show, "platform option=$option")
                    }
                }
            }
        }
        val naviRef = navi
        if (naviRef != null && naviCallback == null) {
            naviCallback = EcarxDimApi.registerNavigationInteractionCallback(naviRef, "coplay") { action ->
                if (action == 2) Handler(Looper.getMainLooper()).post {
                    val id = NavigationOutputs.navigationExitAction()
                    val queued = NavigationOutputs.requestNavigationExit?.invoke(id) == true
                    if (!queued) NavigationOutputs.diagnostic("exit queue failed", id)
                    report("navigation exit requested action=2 queued=$queued awaitingPhoneRouteEnd=true")
                    if (!queued) Toast.makeText(app, R.string.carapp_navigation_exit_unavailable, Toast.LENGTH_LONG).show()
                }
            }
        }
        if (navi != null && !hadNavi) {
            report(
                "DIM navi acquired dimCb=${dimCallback != null} naviCb=${naviCallback != null} " +
                    "arrow=${EcarxDimApi.arrowOverloads(navi)} protocol=${protocol != null}",
            )
        }
        return true
    }

    private fun watchDisplaysLocked(app: Context) {
        if (displayWatchRegistered) return
        displayWatchRegistered = runCatching {
            val manager = app.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            manager.registerDisplayListener(displayWatch, Handler(Looper.getMainLooper()))
            true
        }.getOrElse {
            report("display watch unavailable: ${it.javaClass.simpleName}")
            false
        }
    }

    private fun nudgeProjection(reason: String) = synchronized(lock) {
        if (!publication.presentationWanted) return@synchronized
        report("projection watch: $reason")
        publication.presentationCountdown = 0
    }

    private fun startTickerLocked() {
        if (tickerStarted) return
        tickerStarted = true
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "coplay-ecarx-hud").apply { isDaemon = true }
        }.scheduleAtFixedRate(::tick, 1, 1, TimeUnit.SECONDS)
    }

    fun onFrame(frame: Iap2Frame, source: String = "unspecified") = synchronized(lock) {
        if (!ecarxDetected) return@synchronized
        if (frame.messageId == 0x5204) {
            val update = Iap2LaneGuidance.parseUpdate(frame.payload) ?: run {
                if (lastLaneInput != "invalid") NavigationOutputs.diagnostic("route=$routeNumber lane input=invalid")
                lastLaneInput = "invalid"
                return@synchronized
            }
            if (update.lanes.isNotEmpty()) {
                laneVisionProtocolSeen = true
                invalidateLaneVision("native-lanes")
            }
            val shape = "index=${update.index} count=${update.lanes.size}"
            if (lastLaneInput != shape) NavigationOutputs.diagnostic("route=$routeNumber lane input $shape")
            lastLaneInput = shape
            val app = context
            if (update.lanes.isEmpty() || app == null) {
                if (laneVisionProtocolSeen || app == null) publication.clearCache(false)
            } else {
                val mapped = update.lanes.map { lane ->
                    EcarxLaneIcon.forLane(lane)?.let { EcarxDimApi.Lane(lane.index + 1, it) }
                }
                val index = requireNotNull(update.index)
                val group = if (mapped.all { it != null }) mapped.filterNotNull() else null
                publication.cacheLanes(index, group, route.activeIndex, route.laneGuidanceIndex)
                if (NavigationOutputs.debugLogsEnabled()) report("DIM lane cached index=${update.index} count=${update.lanes.size} " +
                    "current=${route.laneGuidanceIndex ?: "none"} guidance=${route.currentForDim() != null}")
            }
            pushLaneLocked(false)
            return@synchronized
        }
        val hadAnnouncement = route.announced
        val previousLaneIndex = route.laneGuidanceIndex
        val previousTurn = route.activeIndex
        val previousSource = route.sourceApp
        val change = route.accept(frame.messageId, frame.payload)
        val laneIndex = route.laneGuidanceIndex
        val laneReset = when {
            route.sourceApp != previousSource -> "source-changed"
            laneIndex != previousLaneIndex -> "cursor-changed"
            route.activeIndex != previousTurn -> "turn-changed"
            else -> null
        }
        if (laneReset != null) {
            invalidateLaneVision(laneReset)
        }
        if (frame.messageId == 0x5201 && laneIndex != null && laneIndex != previousLaneIndex) {
            publication.retireLanesBefore(laneIndex)
        }
        if (NavigationOutputs.debugLogsEnabled()) report("DIM input source=$source id=0x${frame.messageId.toString(16)} ${route.diagnosticInput} " +
            "change=$change currentNext=${route.currentForDim()?.distanceMeters ?: "none"} " +
            "elapsedMs=${SystemClock.elapsedRealtime()} ${route.diagnosticState()}")
        if (phase == Phase.Idle && !publication.guidanceActive && !route.expired && (route.announced || route.currentForDim() != null)) {
            NavigationOutputs.navigationExitFinished("new-route")
            routeNumber++
            routeSinceMs = SystemClock.elapsedRealtime()
            phase = Phase.Waiting
            lastRawOption = null
        }
        val terminal = route.inputState
        if (terminal == 0 || terminal == 2) {
            val keepPrefetched = terminal == 2
            if (keepPrefetched && previousLaneIndex != null) publication.retireLanesBefore(previousLaneIndex + 1)
            NavigationOutputs.navigationExitTerminal(terminal)
            if (publication.guidanceActive) endLocked(route.diagnosticState(), keepPrefetched) else {
                if (keepPrefetched || hadAnnouncement || change == RouteGuidanceChange.CLEAR) {
                    if (!keepPrefetched) laneVisionProtocolSeen = false
                    clearLanesLocked(keepPrefetched = keepPrefetched)
                }
                NavigationOutputs.navigationExitFinished("no-owned-output")
            }
        } else if (change == RouteGuidanceChange.GUIDANCE || publication.guidanceActive) {
            pushLocked(force = false)
            pushLaneLocked(false)
        }
        reportRouteChange(source)
    }

    private fun reportRouteChange(source: String) {
        val nextPhase = when {
            publication.guidanceActive -> if (route.currentForDim() == null) Phase.Gap else Phase.Guiding
            route.announced && !route.expired -> Phase.Waiting
            else -> Phase.Idle
        }
        val now = SystemClock.elapsedRealtime()
        val firstTurn = if (phase != Phase.Guiding && phase != Phase.Gap && nextPhase == Phase.Guiding) " firstTurnMs=${now - routeSinceMs}" else ""
        phase = nextPhase
        val shape = "phase=${phase.name.lowercase()} phoneState=${route.lastPhoneState} turn=${route.activeIndex} matched=${route.current() != null} " +
            "laneIndex=${route.laneGuidanceIndex} laneShowing=${route.laneGuidanceShowing} destinationPresent=${route.destinationName.isNotEmpty()}"
        if (shape != lastInputShape) {
            lastInputShape = shape
            NavigationOutputs.diagnostic("route=$routeNumber source=$source $shape$firstTurn")
        }
    }

    fun setCurrentSession(isCurrent: (() -> Boolean)?) = synchronized(lock) {
        lastRawOption = null
        currentSession = isCurrent
        if (context?.let(EcarxOutputSettings::cruiseMap) == true) clusterPresentationRequested?.invoke(mapIntent)
    }

    fun mapModeChanged() = synchronized(lock) {
        val app = context ?: return@synchronized
        val mode = EcarxOutputSettings.mapMode(app)
        if (publication.guidanceActive) publication.visibility(mode != EcarxOutputSettings.MapMode.OFF)
        else publication.idleVisibility(mode == EcarxOutputSettings.MapMode.ALWAYS)
        report("cluster map mode=$mode routeActive=${publication.guidanceActive} panel=$mapIntent")
        clusterPresentationRequested?.invoke(mapIntent)
    }

    fun clear() = synchronized(lock) {
        invalidateLaneVision("session-ended")
        laneVisionCapture = null
        laneVisionProtocolSeen = false
        currentSession = null
        route.clear()
        if (publication.guidanceActive || publication.hudActive) endLocked("reason=clear-or-session-stop") else {
            clearLanesLocked()
            context?.let { report(EcarxFactoryNavigationRestore.restoreIfPausedByUs(it)) }
            NavigationOutputs.navigationExitFinished("session-closed")
        }
        reportRouteChange("session-close")
    }

    fun isActive(): Boolean = synchronized(lock) { publication.guidanceActive }

    fun settingsChanged() = synchronized(lock) {
        val publish = canUseLaneVision()
        val preview = canPreviewLaneVision()
        publication.setLaneVisionOutputs(preview, publish)
        if (!publish && !preview) invalidateLaneVision("outputs-disabled")
        pushLocked(force = true)
        pushLaneLocked(force = true)
    }


    fun hasActiveAmapGuidance(): Boolean = synchronized(lock) {
        publication.guidanceActive && laneVisionRouteReady()
    }

    private fun laneVisionRouteReady(): Boolean {
        if (!ecarxDetected || currentSession?.invoke() != true || route.expired ||
            route.currentForDim() == null) return false
        return route.supportsLaneVision
    }

    private fun canUseLaneVision(): Boolean {
        val app = context ?: return false
        return !laneVisionProtocolSeen && publication.guidanceActive && publication.hudActive &&
            EcarxOutputSettings.enabled(app) && EcarxOutputSettings.laneVisionFallbackEnabled(app) &&
            laneVisionRouteReady()
    }

    private fun canPreviewLaneVision(observer: LaneVisionObserver? = laneVisionCapture?.observer): Boolean {
        val app = context ?: return false
        return (observer != null || EcarxOutputSettings.clusterLanePreviewEnabled(app)) && laneVisionRouteReady()
    }

    fun laneVisionStatus(): LaneVisionStatus? = synchronized(lock) {
        val app = context ?: return@synchronized null
        if (!EcarxOutputSettings.clusterLanePreviewEnabled(app)) return@synchronized null
        val state = when {
            currentSession?.invoke() != true -> LaneVisionStatus.State.WAITING_SESSION
            route.expired || route.currentForDim() == null -> LaneVisionStatus.State.WAITING_ROUTE
            !route.supportsLaneVision -> LaneVisionStatus.State.UNSUPPORTED_SOURCE
            laneVisionCapture == null -> LaneVisionStatus.State.WAITING_VIDEO
            laneVisionCaptureFailure != null -> LaneVisionStatus.State.CAPTURE_UNAVAILABLE
            !laneVisionActive -> LaneVisionStatus.State.WAITING_SAMPLE
            else -> null
        }
        if (state != null) LaneVisionStatus(state, laneVisionCaptureFailure ?: LaneVisionStatus.Reason.NONE)
        else publication.laneVisionStatus(includePreview = true)
    }

    fun laneVisionBinding(host: Any): LaneVisionCaptureBinding? = laneVisionCapture?.takeIf { it.host === host }

    fun laneVisionSampleTicket(host: Any): Long? = laneVisionBinding(host)?.ticket

    fun laneVisionCaptureUnavailable(host: Any) = synchronized(lock) {
        if (host === laneVisionCapture?.host) laneVisionCaptureFailure = LaneVisionStatus.Reason.IMAGE_READER
    }

    fun laneVisionTicket(host: Any, observer: LaneVisionObserver? = null): Long? = synchronized(lock) {
        if (!canUseLaneVision() && !canPreviewLaneVision(observer)) {
            if (laneVisionActive) {
                invalidateLaneVision("route-unavailable")
                dimHandler.post { synchronized(lock) { pushLaneLocked(false) } }
            }
            return@synchronized null
        }
        if (host !== laneVisionCapture?.host) invalidateLaneVision("host-changed")
        laneVisionCapture = LaneVisionCaptureBinding(host, laneVisionEpoch, observer)
        laneVisionEpoch
    }

    fun detachLaneVision(host: Any) = synchronized(lock) {
        if (host === laneVisionCapture?.host) {
            invalidateLaneVision("capture-stopped")
            laneVisionCapture = null
            dimHandler.post { synchronized(lock) { pushLaneLocked(false) } }
        }
    }

    fun laneVisionFrame(ticket: Long, atNanos: Long, frame: Long, timing: LaneVisionFrameTiming? = null) = synchronized(lock) {
        if (ticket != laneVisionEpoch) return@synchronized
        val publish = canUseLaneVision()
        val preview = canPreviewLaneVision()
        if (laneVisionCapture == null || (!publish && !preview)) {
            invalidateLaneVision("route-unavailable")
            pushLaneLocked(false)
            return@synchronized
        }
        val now = System.nanoTime()
        val dropped = when {
            atNanos <= 0 || atNanos - now > 0 -> "invalid-timestamp"
            atNanos - laneVisionNotBeforeNanos < 0 -> "before-reset"
            laneVisionLastFrameNanos?.let { atNanos - it <= 0 } == true -> "duplicate-or-out-of-order"
            publication.laneFrameDeadlineNanos(atNanos) - now <= 0 -> "stale-frame"
            else -> null
        }
        if (dropped != null) {
            if (dropped != lastLaneVisionDrop) NavigationOutputs.diagnostic(
                "route=$routeNumber lane vision sample dropped reason=$dropped ticket=$ticket ageMs=${(now - atNanos) / 1_000_000}")
            lastLaneVisionDrop = dropped
            if (dropped == "invalid-timestamp") laneVisionCaptureFailure = LaneVisionStatus.Reason.INVALID_TIMESTAMP
            return@synchronized
        }
        val gapMs = laneVisionLastFrameNanos?.let { (atNanos - it) / 1_000_000 } ?: 0L
        laneVisionLastFrameNanos = atNanos
        laneVisionCaptureFailure = null
        lastLaneVisionDrop = ""
        if (!laneVisionActive) {
            laneVisionActive = true
            publication.setLaneVisionActive(true)
            NavigationOutputs.diagnostic("route=$routeNumber lane vision first sample ticket=$ticket fresh=${frame != 0L} publish=$publish ageMs=${(now - atNanos) / 1_000_000}")
        }
        publication.setLaneVisionOutputs(preview, publish)
        val applyStarted = System.nanoTime()
        publication.recognizeLaneFrame(atNanos, route.sourceApp, frame)
        val applied = System.nanoTime()
        pushLaneLocked(false)
        val published = System.nanoTime()
        val changed = reportLaneVisionStatus(atNanos)
        if (timing != null && (changed || gapMs >= 500 || NavigationOutputs.debugLogsEnabled())) NavigationOutputs.diagnostic(
            "route=$routeNumber lane vision timing ticket=$ticket sampleNs=$atNanos gapMs=$gapMs " +
                "captureMs=${(timing.pixelsReadyAtNanos - atNanos) / 1_000_000} " +
                "convertMs=${(timing.convertedAtNanos - timing.pixelsReadyAtNanos) / 1_000_000} " +
                "queueMs=${(timing.analysisStartedAtNanos - timing.convertedAtNanos) / 1_000_000} " +
                "recognizeMs=${(timing.analyzedAtNanos - timing.analysisStartedAtNanos) / 1_000_000} " +
                "analysis=${timing.analysis.name.lowercase()} " +
                "handoffMs=${(now - timing.analyzedAtNanos) / 1_000_000} " +
                "applyMs=${(applied - applyStarted) / 1_000_000} " +
                "publishMs=${(published - applied) / 1_000_000} totalMs=${(published - atNanos) / 1_000_000}")
        scheduleLaneVisionExpiry()
    }

    private fun reportLaneVisionStatus(sampleNs: Long? = null): Boolean {
        if (!laneVisionActive) return false
        val status = publication.laneVisionStatus()
        laneVisionCapture?.observer?.let { observer ->
            val turn = route.currentForDim()?.let {
                LaneVisionStatus.Maneuver(routeNumber, route.activeIndex, it.distanceMeters)
            }
            observer.onResult(laneVisionEpoch, sampleNs, status.copy(maneuver = turn), publication.laneVisionGuidance())
        }
        val shape = "state=${status.state} reason=${status.reason} matching=${status.matchingFrames}/${status.requiredFrames} candidates=${status.candidateLanes} confirmed=${status.confirmedLanes}"
        val changed = shape != lastLaneVisionStatus
        if (changed) NavigationOutputs.diagnostic(
            "route=$routeNumber lane vision $shape ticket=$laneVisionEpoch ageMs=${status.frameAgeMs}")
        lastLaneVisionStatus = shape
        return changed
    }

    private fun scheduleLaneVisionExpiry() {
        dimHandler.removeCallbacks(expireLaneVision)
        val remaining = publication.laneVisionExpiryDelayNanos() ?: return
        dimHandler.postDelayed(expireLaneVision, remaining / 1_000_000 + 1)
    }

    private fun invalidateLaneVision(reason: String) {
        if (laneVisionCapture != null || laneVisionActive) NavigationOutputs.diagnostic(
            "route=$routeNumber lane vision reset reason=$reason ticket=$laneVisionEpoch")
        lastLaneVisionReset = reason
        laneVisionEpoch++
        laneVisionNotBeforeNanos = System.nanoTime()
        laneVisionLastFrameNanos = null
        laneVisionCaptureFailure = null
        lastLaneVisionStatus = ""
        lastLaneVisionDrop = ""
        if (laneVisionActive) {
            laneVisionActive = false
            publication.setLaneVisionActive(false)
            CarPlayGlance.publishVisualLanes(emptyList())
            dimHandler.removeCallbacks(expireLaneVision)
        }
    }

    private fun setVisibilityIntent(show: Boolean, origin: String) = synchronized(lock) {
        visibilityCount++
        publication.visibility(show)
        report("cluster visibility intent show=$show origin=$origin routeActive=${publication.guidanceActive} panel=$mapIntent")
        clusterPresentationRequested?.invoke(mapIntent)
    }

    fun applyPresentation(show: Boolean, origin: String): EcarxDimApi.EcarxResult = synchronized(lock) {
        report("presentation request show=$show origin=$origin")
        if (context == null) return EcarxDimApi.EcarxResult.failed("DIM not initialized")
        if (show && mapIntent != ClusterMapIntent.SHOWN) {
            return EcarxDimApi.EcarxResult.failed("cluster display not requested")
        }
        publication.acceptPresentation(show)
        if (!show) {
            if (publication.guidanceActive) return EcarxDimApi.EcarxResult.ok("map source detached; navigation retained")
            return applyPresentationLocked(false)
        }
        if (!ecarxDetected) return EcarxDimApi.EcarxResult.failed("ECARX head unit not detected")
        requestPresentationLocked()
        EcarxDimApi.EcarxResult.ok("projection watch armed")
    }

    private fun requestPresentationLocked(): EcarxDimApi.EcarxResult {
        val result = applyPresentationLocked(true)
        publication.presentationFinished(false, 0, result.ok)
        report("projection armed; first attempt ${result.reason}")
        return result
    }

    private fun applyPresentationLocked(show: Boolean): EcarxDimApi.EcarxResult {
        val interaction = dim ?: return EcarxDimApi.EcarxResult.failed("DimInteraction missing")
        val packageName = EcarxOutputSettings.PRESENTATION_PACKAGE
        if (show) context?.let { EcarxOutputSettings.setPresentationReleasePending(it, true) }
        val result = EcarxDimApi.setPresentationToDimSwitch(interaction, show, packageName = packageName)
        val option = publication.presentationOption.takeIf { it != 0 }?.toString() ?: "unknown"
        val state = "route=$routeNumber map sdkSwitch=$show platformOption=$option result=${outcome(result)}"
        if (state != lastProjectionOutcome) {
            lastProjectionOutcome = state
            NavigationOutputs.diagnostic(state)
        }
        if (!result.ok) {
            report("presentation switch failed: ${result.reason}")
            return result
        }
        presentedPackage = if (show) packageName else null
        if (!show) {
            context?.let { EcarxOutputSettings.setPresentationReleasePending(it, false) }
        }
        resendLocked()
        if (NavigationOutputs.debugLogsEnabled()) report("presentation switch -> $show package=\"$packageName\"")
        return result
    }

    private fun resendLocked() {
        if (!publication.guidanceActive || !publication.hudActive || context?.let(EcarxOutputSettings::enabled) != true) return
        publication.ticksSinceRefresh = 0
        pushLocked(force = true)
        if (!publication.guidanceActive) return
        val naviRef = navi ?: return
        val active = EcarxDimApi.updateMuteState(naviRef, publication.lastPushed?.muteState ?: 0)
        pushLaneLocked(force = true)
        reassertCount++
        val state = "route=$routeNumber map=${publication.presentationWanted} phase=${phase.name.lowercase()} ongoing=${outcome(active)} lanes=${publication.lastLanePushed?.size ?: 0}"
        val debug = NavigationOutputs.debugLogsEnabled()
        if (state != lastReassertOutcome || debug) {
            lastReassertOutcome = state
            val pushed = publication.lastPushed
            val detail = if (debug) " arrowId=${pushed?.turnId} nextMeters=${pushed?.distanceToNextMeters} " +
                "roadPresent=${!pushed?.nextGuidancePointName.isNullOrEmpty()}" else ""
            NavigationOutputs.diagnostic("reassert $state$detail")
        }
    }


    private fun tick() = synchronized(lock) {
        if (!ecarxDetected) return@synchronized
        runCatching {
            if (dim == null || navi == null) reclaimLocked()
            val releaseInterval = publication.presentationDue(true, dim != null)
            if (releaseInterval > 0) {
                val result = applyPresentationLocked(false)
                if (publication.presentationFinished(true, releaseInterval, result.ok)) {
                    report("startup projection release call origin=$startupReleaseOrigin " +
                        "attempt=${publication.startupReleaseAttempts} every=${releaseInterval}s: ${result.reason}")
                }
            }
            watchProjectionLocked()
            val refresh = publication.refresh(publication.guidanceActive && route.currentForDim() == null)
            if (refresh != HudPublicationState.Refresh.NONE) {
                val force = refresh == HudPublicationState.Refresh.FORCED
                pushLocked(force)
                pushLaneLocked(force)
            }
            reportRouteChange("tick")
        }.onFailure { runCatching { clear() } }
    }

    private fun watchProjectionLocked() {
        val interval = publication.presentationDue(false, mapIntent == ClusterMapIntent.SHOWN)
        if (interval == 0) return
        val result = applyPresentationLocked(true)
        val log = publication.presentationFinished(false, interval, result.ok)
        if (NavigationOutputs.debugLogsEnabled() && log) {
            report("projection re-asserted #${publication.presentationAttempts} every ${interval}s (${result.reason})")
        }
    }

    private fun pushLocked(force: Boolean) {
        val app = context ?: return
        val naviRef = navi ?: return
        val hudEnabled = EcarxOutputSettings.enabled(app)
        if (!hudEnabled && publication.hudActive) stopGuidanceOutputLocked()
        val etaSeconds = route.arrivalEpochSeconds?.let {
            (it - epochSeconds()).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        } ?: -1
        val maneuver = route.currentForDim()
        if (maneuver == null) {
            if (!publication.guidanceActive) return
            if (route.expired) {
                endLocked(route.diagnosticState())
                return
            }
            if (hudEnabled && publication.lastPushed != null) {
                val arrow = EcarxDimApi.updateTurnByTurnArrow(naviRef, EcarxArrowCode.NO_ARROW)
                val svg = EcarxDimApi.updateTurnByTurnArrow(naviRef, "")
                val road = EcarxDimApi.updateNextGuidancePointName(naviRef, "")
                val result = "arrow=${outcome(arrow)} svg=${outcome(svg)} road=${outcome(road)}"
                if (result != lastWithdrawalOutcome) NavigationOutputs.diagnostic("turn withdrawn $result")
                lastWithdrawalOutcome = result
                if ((arrow.ok || svg.ok) && road.ok) publication.lastPushed = null
                lastArrowChannel = null
            }
            if (hudEnabled && publication.hudActive) {
                publishRouteMetadata(naviRef, etaSeconds)
                if (force) refreshNavigationLocked(EcarxDimApi.Guidance(
                    status = NAVI_STATUS_ACTIVE,
                    distanceToDestinationMeters = route.remainingMeters ?: -1L,
                    etaRemainingSeconds = etaSeconds,
                ))
            }
            return
        }
        lastWithdrawalOutcome = ""
        val guidance = guidanceFor(maneuver, etaSeconds)
        if (!hudEnabled) {
            if (!publication.guidanceActive) {
                report(EcarxFactoryNavigationRestore.pauseForGuidance(app))
                startGuidanceLocked(maneuver, guidance)
            }
            return
        }
        if (!publication.guidanceChanged(force, guidance)) {
            publishRouteMetadata(naviRef, etaSeconds)
            return
        }
        val firstFrame = !publication.hudActive

        if (firstFrame) report(EcarxFactoryNavigationRestore.pauseForGuidance(app))

        publication.hudOutputTouched = true
        val result = EcarxDimApi.updateNavigationInfo(naviRef, guidance)
        if (!result.ok) {
            report("updateNavigationInfo failed next=${maneuver.distanceMeters}m: ${result.reason}")
            if (firstFrame && !publication.guidanceActive) {
                stopGuidanceOutputLocked()
                publication.hudOutputTouched = false
                report(EcarxFactoryNavigationRestore.restoreIfPausedByUs(app))
            } else endLocked("reason=aggregate-failed")
            return
        }
        if (firstFrame) {
            val status = EcarxDimApi.notifyNavigationStarted(naviRef)
            val started = EcarxDimApi.notifyTurnByTurnStarted(naviRef)
            report("DIM lifecycle start status=$NAVI_STATUS_ACTIVE aggregate=${outcome(result)} " +
                "notify=${outcome(started)} detail=${started.reason} " +
                "navigationStatus=${outcome(status)} statusDetail=${status.reason}")
        }
        publication.hudActive = true
        if (firstFrame && EcarxOutputSettings.naviCardEvent(app)) {
            EcarxProjectionChannel.setNavigationOngoing(true, maneuver.road)
        }
        val nextPoint = EcarxDimApi.updateDistanceToNextGuidancePoint(naviRef, maneuver.distanceMeters.toLong())
        maneuver.road.takeIf { it.isNotEmpty() }
            ?.let { EcarxDimApi.updateNextGuidancePointName(naviRef, it) }
        if (EcarxOutputSettings.turnArrowExperimental(app)) {
            if (EcarxOutputSettings.navigationProjection(app)) {
                EcarxProjectionChannel.setNavigationProjection(true)
            }
            val channel = pushArrowLocked(naviRef, maneuver, guidance)
            if (channel != lastArrowChannel) {
                lastArrowChannel = channel
                report(
                    "DIM arrow=$channel arrowId=${guidance.turnId} " +
                        "appleType=${maneuver.type} side=${maneuver.drivingSide}",
                )
            }
        }

        val (remaining, eta) = publishRouteMetadata(naviRef, etaSeconds)
        if (force || firstFrame) refreshNavigationLocked(guidance)
        publication.lastPushed = guidance
        if (NavigationOutputs.debugLogsEnabled()) report("DIM publish next=${maneuver.distanceMeters}m arrowId=${guidance.turnId} " +
            "status=${guidance.status} force=$force first=$firstFrame aggregate=${outcome(result)} " +
            "next=${outcome(nextPoint)} destination=${outcome(remaining)} eta=${outcome(eta)} " +
            "elapsedMs=${SystemClock.elapsedRealtime()}")
        if (!publication.guidanceActive) {
            report(
                "DIM fields next=${outcome(nextPoint)} " +
                    "distance=${outcome(remaining)}:${maneuver.remainingMeters ?: -1}m " +
                    "eta=${outcome(eta)}:remainingSeconds=${guidance.etaRemainingSeconds} " +
                    "raw=${maneuver.etaRawSeconds ?: -1}",
            )
            startGuidanceLocked(maneuver, guidance)
        }
    }

    private fun startGuidanceLocked(maneuver: AppleManeuver, guidance: EcarxDimApi.Guidance) {
        val app = context ?: return
        val cruising = cruiseShown
        publication.startGuidance(EcarxOutputSettings.autoShowMap(app), cruising)
        report("DIM guidance started arrowId=${guidance.turnId} next=${maneuver.distanceMeters}m " +
            "roadPresent=${maneuver.road.isNotEmpty()} hud=${EcarxOutputSettings.enabled(app)} " +
            "elapsedMs=${SystemClock.elapsedRealtime()} ${route.diagnosticState()}")
        clusterPresentationRequested?.invoke(mapIntent)
    }

    private fun publishRouteMetadata(navi: EcarxDimApi.NaviHandle, etaSeconds: Int): Pair<EcarxDimApi.EcarxResult?, EcarxDimApi.EcarxResult?> {
        val remaining = route.remainingMeters?.let { EcarxDimApi.updateDistanceToDestination(navi, it) }
        val eta = etaSeconds.takeIf { it >= 0 }?.let { EcarxDimApi.updateEta(navi, it) }
        if (remaining?.ok == false || eta?.ok == false) {
            NavigationOutputs.diagnostic("route=$routeNumber metadata distance=${outcome(remaining)} eta=${outcome(eta)}")
        }
        val wanted = route.destinationName
        if (publication.destinationChanged(wanted)) {
            val result = EcarxDimApi.updateDestinationName(navi, wanted)
            val shape = "present=${wanted.isNotEmpty()} accepted=${result.ok}"
            if (result.ok || lastDestinationOutcome != shape) NavigationOutputs.diagnostic("route=$routeNumber destination $shape")
            lastDestinationOutcome = shape
            if (result.ok) publication.lastDestination = wanted
        }
        return remaining to eta
    }

    private fun refreshNavigationLocked(guidance: EcarxDimApi.Guidance) {
        publication.ticksSinceRefresh = 0
        val result = EcarxDimApi.refreshNavigation(guidance, route.destinationName)
        val state = "accepted=${result.ok} ${result.reason}"
        if (state != lastNavigationRefreshOutcome || NavigationOutputs.debugLogsEnabled()) {
            NavigationOutputs.diagnostic("route=$routeNumber manager refresh $state")
        }
        lastNavigationRefreshOutcome = state
    }

    private fun pushLaneLocked(force: Boolean) {
        val visualLanes = if (laneVisionActive && canUseLaneVision()) publication.laneVisionGuidance() else emptyList()
        CarPlayGlance.publishVisualLanes(visualLanes)
        val naviRef = navi ?: return
        if (!publication.guidanceActive) return
        val cursor = route.laneGuidanceIndex
        val showing = if (visualLanes.isNotEmpty()) true else route.laneGuidanceShowing
        val plan = publication.lanePlan(force, cursor, showing, route.currentForDim() != null,
            route.activeIndex, context?.let(EcarxOutputSettings::enabled))
        if (plan.publish == null) {
            if (plan.clear) {
                val result = EcarxDimApi.clearLaneInfo(naviRef)
                if (NavigationOutputs.debugLogsEnabled()) report("DIM lane clear ${result.reason} showing=${route.laneGuidanceShowing}")
                val reason = if (laneVisionActive) publication.laneVisionStatus().let { "${it.state}/${it.reason}" }
                    else if (laneVisionProtocolSeen) "protocol" else lastLaneVisionReset
                val shape = "clear accepted=${result.ok} reason=$reason"
                if (shape != lastLaneOutcome) NavigationOutputs.diagnostic("route=$routeNumber lane $shape")
                lastLaneOutcome = shape
                if (result.ok) publication.lastLanePushed = null
            }
            return
        }
        val wanted = plan.publish
        val result = EcarxDimApi.updateLaneInfo(naviRef, wanted)
        if (NavigationOutputs.debugLogsEnabled() || !result.ok && lastLaneOutcome != "count=${wanted.size} accepted=false") report("DIM lane ${result.reason} index=${route.laneGuidanceIndex ?: "unspecified"} " +
            "showing=${showing ?: "unspecified"}")
        val shape = "count=${wanted.size} accepted=${result.ok}"
        if (shape != lastLaneOutcome || wanted != publication.lastLanePushed && result.ok) {
            lastLaneOutcome = shape
            val source = if (visualLanes.isNotEmpty()) "vision" else "protocol"
            NavigationOutputs.diagnostic("route=$routeNumber lane $shape index=$cursor source=$source")
        }
        if (result.ok) publication.lastLanePushed = wanted
    }

    private fun clearLanesLocked(force: Boolean = false, keepPrefetched: Boolean = false) {
        if (!publication.clearLanes(force, keepPrefetched)) return
        val naviRef = navi ?: return
        val result = EcarxDimApi.clearLaneInfo(naviRef)
        NavigationOutputs.diagnostic("route=$routeNumber cleanup laneAccepted=${result.ok}")
        if (!result.ok || publication.lastLanePushed != null && NavigationOutputs.debugLogsEnabled()) report("DIM lane clear ${result.reason}")
        if (result.ok) publication.lastLanePushed = null
    }

    private fun outcome(result: EcarxDimApi.EcarxResult?): String = when {
        result == null -> "absent"
        result.ok -> "ok"
        else -> "failed"
    }

    private fun pushArrowLocked(
        navi: EcarxDimApi.NaviHandle,
        maneuver: AppleManeuver,
        guidance: EcarxDimApi.Guidance,
    ): String {
        val id = guidance.turnId
        if (id > 0 && EcarxDimApi.updateTurnByTurnArrow(navi, id).ok) return "id:$id"
        val svg = turnArrowSvg(maneuver.type, maneuver.drivingSide)
        if (svg != null && EcarxDimApi.updateTurnByTurnArrow(navi, svg).ok) return "svg:${svg.length}B"
        val bitmap = turnArrowBitmap(maneuver.type, maneuver.drivingSide)
        if (bitmap != null && EcarxDimApi.updateTurnByTurnArrow(navi, bitmap).ok) return "bitmap"
        return ARROW_OFF
    }

    private fun stopGuidanceOutputLocked() {
        val naviRef = navi
        val plan = publication.stopPlan(naviRef != null, context?.let(EcarxOutputSettings::naviCardEvent) == true,
            context?.let(EcarxOutputSettings::turnArrowExperimental) == true)
        if (!plan.needed) return
        if (naviRef != null && plan.sdk) {
            val idle = EcarxDimApi.updateNavigationInfo(naviRef, EcarxDimApi.Guidance(
                status = NAVI_STATUS_IDLE,
                distanceToNextMeters = 0,
                distanceToDestinationMeters = 0,
                etaRemainingSeconds = 0,
            ))
            val status = EcarxDimApi.notifyNavigationEnded(naviRef)
            val stopped = EcarxDimApi.notifyTurnByTurnStopped(naviRef)
            report("DIM lifecycle stop status=$NAVI_STATUS_IDLE aggregate=${outcome(idle)} " +
                "notify=${outcome(stopped)} aggregateDetail=${idle.reason} notifyDetail=${stopped.reason} " +
                "navigationStatus=${outcome(status)} statusDetail=${status.reason}")
            if (plan.card) {
                EcarxProjectionChannel.setNavigationOngoing(false, "")
            }
            if (plan.arrows) {
                val arrow = EcarxDimApi.updateTurnByTurnArrow(naviRef, EcarxArrowCode.NO_ARROW)
                val svg = EcarxDimApi.updateTurnByTurnArrow(naviRef, "")
                NavigationOutputs.diagnostic("cleanup arrow=${outcome(arrow)} svg=${outcome(svg)}")
            }
            val distance = EcarxDimApi.updateDistanceToNextGuidancePoint(naviRef, 0)
            val road = EcarxDimApi.updateNextGuidancePointName(naviRef, "")
            val address = if (idle.ok) EcarxDimApi.updateDestinationName(naviRef, "") else null
            publication.lastDestination = if (address?.ok == true) "" else null
            NavigationOutputs.diagnostic("cleanup idle=${outcome(idle)} end=${outcome(status)} stop=${outcome(stopped)} " +
                "distance=${outcome(distance)} road=${outcome(road)} destination=${outcome(address)}")
            val lane = EcarxDimApi.clearLaneInfo(naviRef)
            NavigationOutputs.diagnostic("route=$routeNumber cleanup laneAccepted=${lane.ok}")
            if (!lane.ok || publication.lastLanePushed != null && NavigationOutputs.debugLogsEnabled()) {
                report("DIM lane clear ${lane.reason}")
            }
            if (lane.ok) publication.lastLanePushed = null
        }
        publication.stopped()
        lastArrowChannel = null
        lastNavigationRefreshOutcome = null
    }

    private fun endLocked(reason: String, keepPrefetched: Boolean = false) {
        try {
            lastGuidanceEnd = "$reason elapsedMs=${SystemClock.elapsedRealtime()}"
            invalidateLaneVision("navigation-ended:$reason")
            if (!keepPrefetched) laneVisionProtocolSeen = false
            publication.clearCache(resetFallback = true, keepPrefetched = keepPrefetched)
            stopGuidanceOutputLocked()
            val app = context
            if (publication.guidanceActive && app != null && EcarxOutputSettings.navigationProjection(app)) {
                EcarxProjectionChannel.setNavigationProjection(false)
            }
            if (publication.guidanceActive) {
                publication.guidanceActive = false
                if (app != null) publication.idleVisibility(idleWanted(app))
                if (cruiseShown) {
                    report("DIM navigation end: cluster map kept for cruising")
                } else {
                    val released = applyPresentation(false, "guidance ended")
                    NavigationOutputs.diagnostic("cleanup release=${outcome(released)}")
                    report("DIM navigation end release ${outcome(released)} detail=${released.reason}")
                }
                report("DIM guidance ended $lastGuidanceEnd")
                clusterPresentationRequested?.invoke(mapIntent)
            }
        } finally {
            publication.hudOutputTouched = false
            context?.let { report(EcarxFactoryNavigationRestore.restoreIfPausedByUs(it)) }
            NavigationOutputs.navigationExitFinished(reason.substringBefore(' '))
        }
    }

    private fun guidanceFor(maneuver: AppleManeuver, etaSeconds: Int): EcarxDimApi.Guidance = EcarxDimApi.Guidance(
        turnId = EcarxArrowCode.arrowId(maneuver.type, maneuver.drivingSide),
        distanceToNextMeters = maneuver.distanceMeters.toLong(),
        distanceToDestinationMeters = maneuver.remainingMeters ?: -1L,
        etaRemainingSeconds = etaSeconds,
        drivingDirection = DRIVING_DIRECTION_UNKNOWN,
        status = NAVI_STATUS_ACTIVE,
        muteState = 0,
        dayNightMode = dayNightMode(),
        nextGuidancePointName = maneuver.road,
    )

    private fun dayNightMode(): Int {
        val app = context ?: return 0
        val night = app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return if (night == Configuration.UI_MODE_NIGHT_YES) 1 else 0
    }

    private fun turnArrowSvg(type: Int, drivingSide: Int): String? {
        val drawing = arrowDrawing(type, drivingSide) ?: return null
        val data = svgContour(drawing)
        if (data.isEmpty()) return null
        val edge = SVG_PATH.format(Locale.ROOT, data, SVG_EDGE_WIDTH, SVG_EDGE, SVG_EDGE)
        val core = SVG_PATH.format(Locale.ROOT, data, SVG_CORE_WIDTH, SVG_CORE, SVG_CORE)
        return SVG_DOC.format(Locale.ROOT, SVG_SIZE, SVG_SIZE, edge, core)
    }

    private fun svgContour(drawing: ArrowDrawing): String {
        val out = StringBuilder()
        for (stroke in drawing.strokes) {
            var i = 0
            while (i + 3 < stroke.size) {
                out.append('M').append(px(stroke[i])).append(',').append(px(stroke[i + 1]))
                out.append('L').append(px(stroke[i + 2])).append(',').append(px(stroke[i + 3]))
                i += 2
            }
        }
        drawing.head?.let { out.append(headContour(it)) }
        return out.toString()
    }

    private fun headContour(head: IntArray): String {
        val points = headVertices(head)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < points.size) {
            out.append(if (i == 0) 'M' else 'L').append(px(points[i])).append(',').append(px(points[i + 1]))
            i += 2
        }
        return out.toString()
    }

    private fun headVertices(head: IntArray): IntArray {
        val length = Math.hypot(head[2].toDouble(), head[3].toDouble()).coerceAtLeast(1.0)
        val ux = head[2] / length
        val uy = head[3] / length
        val nx = -uy
        val ny = ux
        val baseX = head[0] - ux * HEAD_LENGTH
        val baseY = head[1] - uy * HEAD_LENGTH
        return intArrayOf(
            head[0], head[1],
            Math.round(baseX + nx * HEAD_HALF).toInt(), Math.round(baseY + ny * HEAD_HALF).toInt(),
            Math.round(baseX - nx * HEAD_HALF).toInt(), Math.round(baseY - ny * HEAD_HALF).toInt(),
        )
    }

    private fun px(normalised: Int): Int = (SVG_HALF + normalised * SVG_SCALE + 0.5f).toInt()

    private class ArrowDrawing(val strokes: List<IntArray>, val head: IntArray?)

    private fun turn(degrees: Double, cornerY: Int, arm: Int = ARM_LENGTH): ArrowDrawing {
        val radians = Math.toRadians(degrees)
        val dx = Math.round(Math.sin(radians) * arm).toInt()
        val dy = -Math.round(Math.cos(radians) * arm).toInt()
        val endX = STEM_X + dx
        val endY = cornerY + dy
        val dirX = dx.compareTo(0)
        val dirY = dy.compareTo(0)
        val unit = 1.0 / Math.hypot(dirX.toDouble(), dirY.toDouble())
        return ArrowDrawing(
            strokes = listOf(intArrayOf(STEM_X, STEM_BOTTOM, STEM_X, cornerY, endX, endY)),
            head = intArrayOf(
                endX + Math.round(dirX * unit * HEAD_LENGTH).toInt(),
                endY + Math.round(dirY * unit * HEAD_LENGTH).toInt(),
                dirX, dirY,
            ),
        )
    }

    private fun uTurn(left: Boolean): ArrowDrawing = mirror(
        ArrowDrawing(
            strokes = listOf(
                intArrayOf(UTURN_LEG, STEM_BOTTOM, UTURN_LEG, UTURN_CORNER_Y),
                arc(0, UTURN_CORNER_Y, UTURN_LEG, 0.0, -180.0),
                intArrayOf(-UTURN_LEG, UTURN_CORNER_Y, -UTURN_LEG, UTURN_ARM_Y),
            ),
            head = intArrayOf(-UTURN_LEG, UTURN_ARM_Y + HEAD_LENGTH, 0, 1),
        ),
        !left,
    )

    private fun roundabout(): ArrowDrawing = ArrowDrawing(
        strokes = listOf(ring(0, RING_CENTRE_Y, RING_RADIUS)),
        head = intArrayOf(0, RING_CENTRE_Y - RING_RADIUS - HEAD_LENGTH, 0, -1),
    )

    private fun destination(): ArrowDrawing = ArrowDrawing(
        strokes = listOf(
            ring(0, PIN_CENTRE_Y, PIN_RADIUS),
            intArrayOf(0, PIN_TIP_Y, -PIN_SHOULDER, PIN_CENTRE_Y + PIN_SHOULDER),
            intArrayOf(0, PIN_TIP_Y, PIN_SHOULDER, PIN_CENTRE_Y + PIN_SHOULDER),
        ),
        head = null,
    )

    private fun mirror(drawing: ArrowDrawing, apply: Boolean = true): ArrowDrawing {
        if (!apply) return drawing
        return ArrowDrawing(
            strokes = drawing.strokes.map { mirrorX(it, -1) },
            head = drawing.head?.let { intArrayOf(-it[0], it[1], -it[2], it[3]) },
        )
    }

    private fun mirrorX(points: IntArray, sign: Int): IntArray {
        if (sign > 0) return points
        val out = IntArray(points.size)
        for (i in points.indices) out[i] = if (i % 2 == 0) -points[i] else points[i]
        return out
    }

    private fun arc(cx: Int, cy: Int, radius: Int, fromDeg: Double, toDeg: Double): IntArray {
        val points = IntArray((ARC_STEPS + 1) * 2)
        for (step in 0..ARC_STEPS) {
            val t = Math.toRadians(fromDeg + (toDeg - fromDeg) * step / ARC_STEPS)
            points[step * 2] = cx + Math.round(radius * Math.cos(t)).toInt()
            points[step * 2 + 1] = cy + Math.round(radius * Math.sin(t)).toInt()
        }
        return points
    }

    private fun ring(cx: Int, cy: Int, radius: Int): IntArray = arc(cx, cy, radius, 0.0, 360.0)

    private fun arrowDrawing(type: Int, drivingSide: Int): ArrowDrawing? = when (type) {
        1, 20 -> turn(-90.0, TURN_CORNER_Y)
        2, 21 -> mirror(turn(-90.0, TURN_CORNER_Y))
        47 -> turn(-135.0, SHARP_CORNER_Y)
        48 -> mirror(turn(-135.0, SHARP_CORNER_Y))
        13, 22, 49, 52 -> turn(-45.0, SLIGHT_CORNER_Y)
        14, 23, 50, 53 -> mirror(turn(-45.0, SLIGHT_CORNER_Y))
        4, 18, 19, 26 -> uTurn(left = drivingSide != 1)
        6, 7, in 28..46 -> roundabout()
        10, 12, 24, 25, 27 -> destination()
        else -> null
    }

    private fun turnArrowBitmap(type: Int, drivingSide: Int): android.graphics.Bitmap? {
        val drawing = arrowDrawing(type, drivingSide) ?: return null
        val size = 128
        val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = 12f
            strokeCap = android.graphics.Paint.Cap.ROUND
            strokeJoin = android.graphics.Paint.Join.ROUND
        }
        val scale = size / 2f / 130f
        val path = android.graphics.Path()
        for (stroke in drawing.strokes) {
            var i = 0
            while (i + 1 < stroke.size) {
                val x = size / 2f + stroke[i] * scale
                val y = size / 2f + stroke[i + 1] * scale
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                i += 2
            }
        }
        drawing.head?.let { head ->
            val points = headVertices(head)
            var i = 0
            while (i + 1 < points.size) {
                val x = size / 2f + points[i] * scale
                val y = size / 2f + points[i + 1] * scale
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                i += 2
            }
            path.close()
        }
        canvas.drawPath(path, paint)
        return bitmap
    }

    fun diagnostics(context: Context): String = buildString {
        append("ecarx ").append(EcarxCapabilities.describe(context))
        append(" enabled=").append(EcarxOutputSettings.enabled(context))
        append(" hudActive=").append(publication.hudActive)
        append(" autoShowMap=").append(EcarxOutputSettings.autoShowMap(context))
        append(" cruiseMap=").append(EcarxOutputSettings.cruiseMap(context))
        append(" presentation=").append(publication.clusterVisibleWanted)
        append(" arrowExperimental=").append(EcarxOutputSettings.turnArrowExperimental(context))
        append(" media=").append(EcarxOutputSettings.mediaEnabled(context))
        append(" laneVisionFallback=").append(EcarxOutputSettings.laneVisionFallbackEnabled(context))
        append(" laneVisionPreview=").append(EcarxOutputSettings.clusterLanePreviewEnabled(context))
        append(" factoryNavigation=[").append(EcarxFactoryNavigationRestore.state(context)).append(']')
        synchronized(lock) {
            append(" wired=").append(ecarxDetected)
            append(" dim=").append(dim != null)
            append(" navi=").append(navi != null)
            append(" protocol=").append(protocol != null)
            append(" dimCb=").append(dimCallback != null)
            append(" naviCb=").append(naviCallback != null)
            append(" arrow=").append(EcarxDimApi.arrowOverloads(navi))
            append(" projectionWanted=").append(publication.presentationWanted)
            append(" displayIntent=").append(publication.clusterVisibleWanted)
            append(" lastPlatformOption=").append(publication.presentationOption)
            append(" releasePending=").append(EcarxOutputSettings.presentationReleasePending(context))
            append(" startupReleaseActive=").append(publication.releaseStalePresentation)
            append(" startupReleaseOrigin=").append(startupReleaseOrigin)
            append(" startupReleaseAttempts=").append(publication.startupReleaseAttempts)
            append(" projectionAttempts=").append(publication.presentationAttempts)
            append(" projectionPackage=").append(presentedPackage ?: "")
            append(" sdkPresentationResult=").append(lastProjectionOutcome.ifEmpty { "not-requested" })
            append(" decoderFirstFrame=unknown physicalVisibility=unknown")
            append(" arrowId=").append(publication.lastPushed?.turnId ?: -1)
            append(" active=").append(publication.guidanceActive)
            append(" laneCount=").append(publication.lastLanePushed?.size ?: 0)
            append(" lastSdkOutput=").append(lastReassertOutcome.ifEmpty { "none" })
            append(" phase=").append(phase).append(" lastPhoneState=").append(route.lastPhoneState)
            append(" stateAgeMs=").append(route.phoneStateAgeMs).append(" visibilityEvents=").append(visibilityCount)
            append(" reassertions=").append(reassertCount).append(" arrivalNotices=0")
            append(" route=[").append(route.diagnosticState()).append("] lastEnd=[").append(lastGuidanceEnd).append(']')
            append(" status=").append(if (publication.guidanceActive) NAVI_STATUS_ACTIVE else NAVI_STATUS_IDLE)
            dim?.let { append(" showPresentationOption=").append(EcarxDimApi.showPresentationOption(it)) }
        }
        append(EcarxProjectionChannel.state())
    }
}
