package run.jianyun.coplay

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import run.jianyun.coplay.airplay.AirPlaySession
import run.jianyun.coplay.airplay.AirPlaySessionListener
import run.jianyun.coplay.transport.TransportFailureKind
import run.jianyun.coplay.media.AndroidMediaSink
import run.jianyun.coplay.orchestration.CarPlayController
import run.jianyun.coplay.orchestration.CarPlayStatus

internal data class CarPlaySessionDisplay(
    val width: Int,
    val height: Int,
    val rotation: Int,
    val hideTopBar: Boolean,
    val hideBottomBar: Boolean,
    val windowWidth: Int,
    val windowHeight: Int,
    val viewAreas: CarPlayViewAreas? = null,
    val statusBarShown: Boolean? = null,
)

internal fun statusBarHiddenByAnotherWindow(display: CarPlaySessionDisplay, width: Int, height: Int,
    statusBarShown: Boolean?): Boolean =
    !display.hideTopBar && display.statusBarShown == true && statusBarShown == false &&
        width == display.windowWidth && height > display.windowHeight

internal object CarPlayBackgroundSession {
    @Volatile var usbTakeover = false
    @Volatile var active = false
        set(value) {
            val ended = field && !value
            field = value
            if (ended) LaneMaterials.stop()
        }
    @Volatile var callPopupReady = false
    @Volatile var hotspotReady: CarPlayStatus.HotspotReady? = null
    private class SessionHandle(val controller: CarPlayController, var stopAction: (() -> Unit) -> Unit) {
        var stopping = false
        var stopped = false
        val waiters = mutableListOf<() -> Unit>()
    }
    private var handle: SessionHandle? = null
    private val stoppingHandles = mutableListOf<SessionHandle>()
    private var owner: Any? = null
    @Synchronized fun isOwner(candidate: Any): Boolean = owner === candidate
    @Synchronized fun isOwner(candidate: Any, expected: CarPlayController): Boolean =
        owner === candidate && controller === expected
    @Synchronized fun hasSession(): Boolean = handle != null || stoppingHandles.isNotEmpty()

    fun stop(completion: () -> Unit = {}) {
        run.jianyun.coplay.network.CarRadioOutage.clear()
        val target: SessionHandle?
        val action: ((() -> Unit) -> Unit)?
        synchronized(this) {
            val current = handle ?: stoppingHandles.lastOrNull()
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
    @SuppressLint("StaticFieldLeak")
    private var laneVisionCapture: LaneVisionCapture? = null
    @SuppressLint("StaticFieldLeak")
    private var nightFollower: CarPlayNightSync? = null
    private var nightTarget: CarPlayController? = null

    @Synchronized
    fun updateLaneSampling() {
        laneVisionCapture?.configurePolling()
    }

    private var width = 0
    private var height = 0
    private var display: CarPlaySessionDisplay? = null

    fun detachHost(candidate: Any, context: Context) {
        val saved = synchronized(this) {
            if (owner !== candidate) return
            snapshot().also {
                if (it == null) clear() else owner = null
            }
        } ?: return
        val app = context.applicationContext
        val current = saved.controller
        val main = Handler(Looper.getMainLooper())
        synchronized(this) {
            handle?.stopAction = { done ->
                val wall = System.currentTimeMillis()
                val elapsed = SystemClock.elapsedRealtime()
                main.post {
                    CarPlayMediaSession.detach(current)
                    clear(current)
                    Thread({
                        current.close()
                        val closed = current.awaitClosed(4000)
                        saved.sink.close()
                        saved.sink.awaitVideoReleased(2000)
                        ShutdownDiagnosticSnapshot.record(app, "CoPlay disconnect", false, wall, elapsed, closed, saved.sink.diagnosticReport())
                        main.post {
                            done()
                            if (!hasSession()) app.stopService(Intent(app, CoPlaySessionService::class.java))
                        }
                    }, "coplay-background-teardown").start()
                }
            }
        }
        saved.sink.setScreenStreamActiveChangedListener(null)
        current.attachUi(object : AirPlaySessionListener {
            override fun onSessionConnecting(session: AirPlaySession) {
                main.post { if (detached(current)) CarPlayMediaSession.onSessionConnecting(current, session) }
            }
            override fun onSessionActive(session: AirPlaySession) {
                main.post {
                    if (detached(current)) {
                        active = true
                        callPopupReady = true
                        CarPlayMediaSession.onSessionActive(current, session)
                        CarPlayNightSync.of(app).sessionActive(session)
                    }
                }
            }
            override fun onSessionEnded(session: AirPlaySession) {
                if (detached(current)) stop()
            }
            override fun onTransportError(message: String, kind: TransportFailureKind) {
                main.post { if (detached(current)) stop() }
            }
        }) { status ->
            if (detached(current)) when (status) {
                is CarPlayStatus.HotspotReady -> hotspotReady = status
                is CarPlayStatus.Failed, CarPlayStatus.ControlEnded -> stop()
                else -> Unit
            }
        }
    }

    @Synchronized private fun detached(expected: CarPlayController): Boolean = owner == null && controller === expected

    @Synchronized
    fun snapshotForAdoption(): Snapshot? = if (handle?.stopping == true) null else snapshot()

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
            laneVisionCapture?.close()
            laneVisionCapture = null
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
    fun bindEcarxOutputs(context: Context, expected: CarPlayController) {
        if (controller !== expected) return
        if (clusterOutput != null) return
        if (!run.jianyun.coplay.hud.EcarxCapabilities.detect(context).identified) return
        val output = sink ?: return
        val size = display ?: return
        val app = context.applicationContext
        val cluster = EcarxClusterSession(app, expected, output) { laneVisionCapture?.junctionImage() }
        clusterOutput = cluster
        laneVisionCapture = LaneVisionCapture(
            app, output, size.width, size.height,
            sessionActive = { expected.activeAirPlaySession() != null },
            junctionWanted = cluster::updateJunctionEligibility,
            onJunctionImageChanged = cluster::onJunctionImageChanged,
        )
    }

    @Synchronized
    fun clusterDiagnostics(expected: CarPlayController?): String =
        if (controller === expected) clusterOutput?.diagnostics() ?: "clusterOwner=false" else "clusterOwner=another-session"

    fun followNight(context: Context, expected: CarPlayController) {
        val sync = CarPlayNightSync.of(context)
        synchronized(this) {
            if (controller !== expected) return
            nightFollower = sync
            nightTarget = expected
        }
        sync.follow(expected)
    }

    fun clear(expected: CarPlayController? = null, keepOwner: Boolean = false) {
        val night = synchronized(this) {
            if (expected != null && controller !== expected) return
            clusterOutput?.close()
            clusterOutput = null
            laneVisionCapture?.close()
            laneVisionCapture = null
            controller = null
            sink = null
            if (!keepOwner) { handle = null; owner = null; usbTakeover = false }
            active = false
            callPopupReady = false
            hotspotReady = null
            width = 0
            height = 0
            display = null
            val followed = nightTarget?.let { target -> nightFollower?.let { it to target } }
            nightFollower = null
            nightTarget = null
            followed
        }
        night?.let { (sync, target) -> sync.unfollow(target) }
    }
}

internal class HudReportSink(private val target: SessionLogFile?) : (String) -> Unit {
    override fun invoke(message: String) {
        AsyncDiagnosticLog.append(target, message)
    }
}
