package run.jianyun.coplay.hud

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import ecarx.naviservice.external.ExternalInteraction
import ecarx.naviservice.external.ExternalNaviFrame
import ecarx.naviservice.external.INaviExternalSource
import ecarx.naviservice.external.INaviExternalSourceRegistry
import java.util.concurrent.CountDownLatch

/** Implemented by the host application. The service uses this target for a navigation-card tap. */
interface NavigationWindowProvider {
    fun navigationWindow(): Intent
}

/** Desired output for the selected phone session. Null withdraws all demand for the instrument. */
internal data class ServiceClusterFrame(
    val routeActive: Boolean,
    val guidance: EcarxDimApi.Guidance?,
    val destination: String,
    val lanes: List<EcarxDimApi.Lane>,
    val showMap: Boolean,
)

/** One phone session. All Binder calls and lease transitions are serialized off the phone and UI threads. */
internal class NaviServiceOutput(
    private val app: Context,
    private val ownershipChanged: (NaviServiceOutput) -> Unit,
    private val cancelRoute: (NaviServiceOutput) -> Unit,
) {
    companion object {
        private val io by lazy {
            Handler(HandlerThread("coplay-navi-service").apply { start() }.looper)
        }
        private val main by lazy { Handler(Looper.getMainLooper()) }
        private const val CAPABILITIES = 0x1f
    }

    @Volatile var granted = false
        private set
    @Volatile var status = "idle"
        private set
    private var latest: ServiceClusterFrame? = null
    private var sent: ServiceClusterFrame? = null
    private var stopped = false
    private var connection: Lease? = null

    fun update(frame: ServiceClusterFrame?) {
        io.post {
            if (stopped) return@post
            latest = frame
            val active = connection
            when {
                frame == null -> active?.finish("idle")
                active == null -> Lease().bind()
                granted -> active.publish()
            }
        }
    }

    /** Called on the navigation worker before the next output may initialize its writer. */
    fun close() {
        val released = CountDownLatch(1)
        io.post {
            try {
                stopped = true
                latest = null
                connection?.finish("session ended")
            } finally {
                released.countDown()
            }
        }
        released.await()
    }

    private inner class Lease : ServiceConnection {
        private var registry: INaviExternalSourceRegistry? = null
        private var generation = 0L
        private var bound = false
        private var renewals = 0
        private val token = Binder()
        private val source = app.packageName
        private val callback = object : INaviExternalSource.Stub() {
            override fun onRevoked(reason: Int, graceMs: Int) {
                io.post { fail("revoked reason=$reason") }
            }

            override fun onOwnershipChanged(state: Int, generation: Long) {
                if (state != 2) io.post {
                    if (generation == this@Lease.generation) fail("ownership lost")
                }
            }

            override fun onInteraction(interaction: ExternalInteraction?) {
                if (interaction?.action == 2) io.post {
                    if (connection === this@Lease && granted) main.post { cancelRoute(this@NaviServiceOutput) }
                }
            }
        }
        private val heartbeat = object : Runnable {
            override fun run() {
                if (connection !== this@Lease) return
                invokeRegistry {
                    it.renewSource(source, generation)
                    // v1 can grant before the DIM handle attaches. Replay only while we own output.
                    if (++renewals % 10 == 0) publish(refresh = true)
                    if (granted) io.postDelayed(this, 1000)
                }
            }
        }

        fun bind() {
            connection = this
            status = "binding"
            val intent = Intent("ecarx.naviservice.NAVI_EXTERNAL_SOURCE").setPackage("ecarx.naviservice")
            try {
                bound = app.bindService(intent, this, Context.BIND_AUTO_CREATE)
                if (!bound) fail("service unavailable")
            } catch (denied: SecurityException) {
                fail("binding denied: ${denied.message}")
            }
        }

        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            io.post {
                if (connection !== this || registry != null) return@post
                registry = INaviExternalSourceRegistry.Stub.asInterface(binder)
                invokeRegistry { api ->
                    val version = api.contractVersion
                    if (version < 1) {
                        fail("unsupported contract $version")
                        return@invokeRegistry
                    }
                    val window = (app as? NavigationWindowProvider)?.navigationWindow()?.let {
                        PendingIntent.getActivity(app, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                    }
                    generation = api.registerSource(source, CAPABILITIES, token, callback, window).toLong()
                    if (generation <= 0) {
                        fail("lease denied")
                        return@invokeRegistry
                    }
                    status = "granted v$version gen=$generation"
                    granted = true
                    NavigationOutputs.diagnostic("naviservice $status")
                    io.postDelayed(heartbeat, 1000)
                    main.post { ownershipChanged(this@NaviServiceOutput) }
                    publish()
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) { io.post { fail("service disconnected") } }
        override fun onBindingDied(name: ComponentName) { io.post { fail("binding died") } }
        override fun onNullBinding(name: ComponentName) { io.post { fail("null binding") } }

        private fun invokeRegistry(action: (INaviExternalSourceRegistry) -> Unit) {
            val api = registry ?: return
            try {
                action(api)
            } catch (failure: RemoteException) {
                fail("transport failure: ${failure.message}")
            } catch (failure: SecurityException) {
                fail("permission denied: ${failure.message}")
            }
        }

        private fun fail(reason: String) {
            if (connection !== this) return
            stopped = true
            finish(reason)
        }

        fun finish(reason: String) {
            connection = null
            granted = false
            status = reason
            io.removeCallbacks(heartbeat)
            if (generation > 0) invokeRegistry { it.unregisterSource(source, generation) }
            if (bound) app.unbindService(this)
            sent = null
            NavigationOutputs.diagnostic("naviservice $reason")
            main.post { ownershipChanged(this@NaviServiceOutput) }
        }

        fun publish(refresh: Boolean = false) {
            val next = latest ?: return
            val old = sent
            if (!refresh && old == next) return
            invokeRegistry { api ->
                fun push(type: Int, fill: ExternalNaviFrame.() -> Unit) {
                    api.pushFrame(source, generation, ExternalNaviFrame().apply {
                        frameType = type
                        fill()
                    })
                }
                val ended = old?.guidance != null && next.guidance == null
                if (ended) push(ExternalNaviFrame.TYPE_LIFECYCLE) { navigationStatus = 0 }
                val guide = next.guidance
                if (guide != null && (refresh || guide != old?.guidance || old.destination != next.destination)) {
                    push(ExternalNaviFrame.TYPE_GUIDANCE) {
                        navigationStatus = 1
                        turnId = guide.turnId
                        nextRoadName = guide.nextGuidancePointName
                        destinationName = next.destination
                        distanceToNextMeters = guide.distanceToNextMeters.toInt()
                        distanceToDestinationMeters = guide.distanceToDestinationMeters.coerceIn(-1, Int.MAX_VALUE.toLong()).toInt()
                        remainTimeSeconds = guide.etaRemainingSeconds
                        drivingDirection = guide.drivingDirection
                        dayNightMode = guide.dayNightMode
                        muteState = guide.muteState
                    }
                }
                if ((refresh || next.lanes != old?.lanes) && (next.lanes.isNotEmpty() || !old?.lanes.isNullOrEmpty())) {
                    push(ExternalNaviFrame.TYPE_LANES) {
                        laneNumbers = next.lanes.map { it.number }.toIntArray()
                        laneIconIds = next.lanes.map { it.iconId }.toIntArray()
                    }
                }
                if (ended || refresh || old?.routeActive != next.routeActive || old.showMap != next.showMap) {
                    push(ExternalNaviFrame.TYPE_STATUS) {
                        navigationStatus = if (next.routeActive) 1 else 0
                        if (old?.showMap != next.showMap || ended || refresh) {
                            presentation = if (next.showMap) ExternalNaviFrame.PRESENTATION_ON else ExternalNaviFrame.PRESENTATION_OFF
                        }
                    }
                }
                sent = next
            }
        }
    }
}
