package run.jianyun.coplay.hud

import java.net.Socket
import java.util.concurrent.Executors

internal object EcarxProjectionChannel {
    private const val TAG = "CoPlay-ECARX-PROJ"

    private const val TOPIC_PROJECTION = "ihu/info/phoneprojection"

    private const val TOPIC_NAV_ONGOING = "ihu/events/navigation/ongoing"

    private const val CONNECT_TIMEOUT_MS = 1_500
    private const val READ_TIMEOUT_MS = 1_500

    private const val PUBLISH_CLIENT_ID = "coplay-projection-pub"

    private val lock = Any()

    private var socket: Socket? = null
    private val state = NativeEcarxMqtt.projectionCreate()
    private val health = LongArray(12)
    private var lastConnectReason = "not attempted"

    private val sink = EcarxReportSink(TAG)

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "coplay-ecarx-projection").apply { isDaemon = true }
    }

    fun attachReport(sink: (String) -> Unit) = this.sink.attach(sink)

    fun setNavigationProjection(on: Boolean): String = synchronized(lock) {
        val action = NativeEcarxMqtt.projectionUpdate(state, on)
        val wanted = NativeEcarxMqtt.projectionDescription(state, true)
        if (action == 2) worker.execute { flush() }
        "projection=$wanted" + if (action == 0) "" else " (queued)"
    }

    fun setNavigationOngoing(on: Boolean, destination: String): String = synchronized(lock) {
        val payload = NativeEcarxMqtt.projectionOngoing(state, on, destination)
            ?: return@synchronized "navi ongoing unchanged"
        worker.execute {
            val outcome = synchronized(lock) { publishRawLocked(TOPIC_NAV_ONGOING, payload) }
            sink.line("navi ongoing ${if (on) "on" else "off"} -> $outcome")
        }
        "navi ongoing ${if (on) "on" else "off"} (queued)"
    }

    fun state(): String = synchronized(lock) {
        NativeEcarxMqtt.projectionDescription(state, false) + " broker=" + lastConnectReason +
            "\nMQTT publisher processTotals " + NativeEcarxMqtt.health(health, 0)
    }

    private fun flush() {
        val frame = synchronized(lock) { NativeEcarxMqtt.projectionPlan(state) } ?: return
        val outcome = synchronized(lock) { publishLocked(frame) }
        sink.line("projection $frame -> $outcome")
        if (outcome != "ok") return
        synchronized(lock) {
            NativeEcarxMqtt.projectionCommit(state, frame)
        }
    }

    private fun publishLocked(statusType: String): String =
        publishRawLocked(TOPIC_PROJECTION, NativeEcarxMqtt.projectionPayload(statusType))

    private fun publishRawLocked(topic: String, payload: String): String =
        NativeEcarxMqtt.publishLoop(this, topic, payload)

    private fun mqttConnect(): Boolean = (socket ?: connectLocked()) != null
    private fun mqttConnectReason(): String = lastConnectReason
    private fun mqttPublish(topic: String, payload: String): String =
        EcarxMqtt.publish(checkNotNull(socket), NativeEcarxMqtt.projectionPacketId(state), topic, payload, health)
    private fun mqttDrop() = dropLocked()

    private fun connectLocked(): Socket? {
        NativeEcarxMqtt.health(health, 1)
        val connection = EcarxMqtt.connect(
            PUBLISH_CLIENT_ID,
            connectTimeoutMs = CONNECT_TIMEOUT_MS,
            readTimeoutMs = READ_TIMEOUT_MS,
        )
        if (connection == null) {
            NativeEcarxMqtt.health(health, 3)
            lastConnectReason = "connect failed"
            return null
        }
        socket = connection
        NativeEcarxMqtt.health(health, 2)
        lastConnectReason = "ok"
        return connection
    }

    private fun dropLocked() {
        runCatching { socket?.close() }
        socket = null
    }

}
