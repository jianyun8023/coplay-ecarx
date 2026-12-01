package run.jianyun.coplay.glance

import run.jianyun.coplay.hud.RouteGuidanceState
import run.jianyun.coplay.hud.ClusterSongState
import run.jianyun.coplay.iap2.message.Iap2LaneGuidance
import run.jianyun.coplay.iap2.message.LaneGuidanceLane
import run.jianyun.coplay.iap2.wire.Iap2Frame
import java.util.Locale

object CarPlayGlance {
    data class Snapshot(
        val connected: Boolean = false,
        val maneuverType: Int? = null,
        val drivingSide: Int = 0,
        val distanceMeters: Int = 0,
        val road: String = "",
        val arrivalEpochSeconds: Long? = null,
        val remainingSeconds: Long? = null,
        val remainingMeters: Long? = null,
        val song: String? = null,
        val playing: Boolean = false,
        val destination: String = "",
    )

    private const val LANE_GUIDANCE_UPDATE = 0x5204
    private const val TAG = "CoPlay-Lane"

    private val route = RouteGuidanceState()
    private val song = ClusterSongState()
    private var connected = false
    private var last = Snapshot()

    @Volatile var listener: ((Snapshot) -> Unit)? = null

    private val extraListeners = java.util.concurrent.CopyOnWriteArrayList<(Snapshot) -> Unit>()

    fun addListener(observer: (Snapshot) -> Unit) {
        if (!extraListeners.contains(observer)) extraListeners.add(observer)
    }

    fun removeListener(observer: (Snapshot) -> Unit) {
        extraListeners.remove(observer)
    }

    private fun dispatch(snapshot: Snapshot) {
        listener?.invoke(snapshot)
        for (observer in extraListeners) observer(snapshot)
    }

    @Volatile var laneListener: ((List<LaneGuidanceLane>) -> Unit)? = null

    private val extraLaneListeners = java.util.concurrent.CopyOnWriteArrayList<(List<LaneGuidanceLane>) -> Unit>()
    @Volatile private var latestLanes: List<LaneGuidanceLane> = emptyList()
    private var visualLanesActive = false

    fun addLaneListener(observer: (List<LaneGuidanceLane>) -> Unit) {
        if (!extraLaneListeners.contains(observer)) extraLaneListeners.add(observer)
    }

    fun removeLaneListener(observer: (List<LaneGuidanceLane>) -> Unit) {
        extraLaneListeners.remove(observer)
    }

    fun currentLanes(): List<LaneGuidanceLane> = latestLanes

    internal fun publishVisualLanes(lanes: List<LaneGuidanceLane>) = updateLanes(lanes, visual = true)

    private fun updateLanes(lanes: List<LaneGuidanceLane>, visual: Boolean) {
        synchronized(this) {
            if ((visual && !connected) || (lanes.isEmpty() && visual != visualLanesActive)) return
            visualLanesActive = visual && lanes.isNotEmpty()
            if (visual && latestLanes == lanes) return
            latestLanes = lanes
        }
        dispatchLanes(lanes)
    }

    private fun dispatchLanes(lanes: List<LaneGuidanceLane>) {
        laneListener?.invoke(lanes)
        for (observer in extraLaneListeners) observer(lanes)
    }

    private var loggedLanes: List<LaneGuidanceLane>? = null

    fun snapshot(): Snapshot {
        val (changed, current) = synchronized(this) { publishLocked() to last }
        changed?.let(::dispatch)
        return current
    }

    fun onFrame(frame: Iap2Frame, debugLogsEnabled: Boolean = false) {
        if (frame.messageId == LANE_GUIDANCE_UPDATE) {
            val lanes = Iap2LaneGuidance.parse(frame.payload) ?: return
            if (debugLogsEnabled && lanes != loggedLanes) {
                loggedLanes = lanes
                android.util.Log.i(TAG, "0x5204 " + describeLanes(lanes, frame.payload))
            }
            updateLanes(lanes, visual = false)
            return
        }
        val changed = synchronized(this) {
            when (frame.messageId) {
                RouteGuidanceState.ROUTE_GUIDANCE_UPDATE, RouteGuidanceState.ROUTE_GUIDANCE_MANEUVER_UPDATE -> {
                    runCatching { route.accept(frame.messageId, frame.payload) }
                    if (debugLogsEnabled) route.current()?.let { m ->
                        val id = "0x" + frame.messageId.toString(16).padStart(4, '0')
                        android.util.Log.i(TAG, "$id d=${m.distanceMeters}m remain=${m.remainingMeters} " +
                            "road=${m.road} type=${m.type}")
                    }
                }
                ClusterSongState.NOW_PLAYING_UPDATE -> runCatching { song.accept(frame) }
                else -> return
            }
            publishLocked()
        }
        changed?.let(::dispatch)
    }

    fun setConnected(next: Boolean) {
        val changed = synchronized(this) {
            if (connected == next) return
            connected = next
            if (!next) {
                route.clear()
                song.clear()
                visualLanesActive = false
                latestLanes = emptyList()
            }
            publishLocked()
        }
        if (!next) dispatchLanes(emptyList())
        changed?.let(::dispatch)
    }

    private fun describeLanes(lanes: List<LaneGuidanceLane>, payload: ByteArray): String {
        if (lanes.isEmpty()) return "lane strip cleared"
        val strip = lanes.joinToString("; ") {
            "i=${it.index} st=${it.status} a=${it.angles} h=${it.highlightAngle}"
        }
        return "lanes=${lanes.size} [$strip] raw=" + payload.joinToString("") {
            "%02x".format(Locale.ROOT, it.toInt() and 0xff)
        }
    }

    private fun publishLocked(): Snapshot? {
        val maneuver = route.current()
        val current = song.current()
        val next = Snapshot(
            connected = connected,
            maneuverType = maneuver?.type,
            drivingSide = maneuver?.drivingSide ?: 0,
            distanceMeters = maneuver?.distanceMeters ?: 0,
            road = maneuver?.road.orEmpty(),
            arrivalEpochSeconds = maneuver?.arrivalEpochSeconds,
            remainingSeconds = maneuver?.remainingSeconds,
            remainingMeters = maneuver?.remainingMeters,
            song = current?.text,
            playing = current?.playing ?: false,
            destination = if (maneuver != null) route.destinationName.trim() else "",
        )
        if (next == last) return null
        last = next
        return next
    }
}
