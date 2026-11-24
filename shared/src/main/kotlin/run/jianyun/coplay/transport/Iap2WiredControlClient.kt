package run.jianyun.coplay.transport

import run.jianyun.coplay.iap2.message.Iap2CarPlayMessages
import run.jianyun.coplay.iap2.message.Iap2ControlMessages
import run.jianyun.coplay.iap2.session.Iap2Session
import run.jianyun.coplay.iap2.wire.Iap2Frame
import run.jianyun.coplay.mfi.Iap2MfiAuthenticationClient
import java.net.Inet6Address
import java.net.InetAddress

/**
 * The wired LIVI control sequence after a CSM channel is ready:
 * Identification, MFi, power announcement, five update subscriptions, then CarPlay availability.
 *
 * The caller retains ownership of [session]. While [run] is active it is the only receiver and
 * forwards each non-availability CSM frame to [onIncoming]; it neither opens NCM nor implements
 * an AirPlay receiver.
 */
class Iap2WiredControlClient(
    private val session: Iap2Session,
    private val mfi: Iap2MfiAuthenticationClient,
) {
    fun run(
        identification: Iap2IdentificationConfig,
        endpoint: Iap2WiredCarPlayEndpoint,
        availableCurrentMilliAmps: Int,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        locationProvider: Iap2LocationProvider? = null,
        vehicleStatusProvider: VehicleStatusProvider? = null,
        onIncoming: (Iap2Frame) -> Unit = {},
        onProgress: (Iap2WiredControlProgress) -> Unit = {},
        onDiagnostic: (String) -> Unit = {},
        startSessionAgain: () -> StartAgain = { StartAgain.DONE },
    ): Iap2WiredControlResult {
        require(availableCurrentMilliAmps in 0..0xffff) {
            "availableCurrentMilliAmps must be in 0..65535"
        }
        require(timeoutMillis == NO_TIMEOUT_MILLIS || timeoutMillis in 1..MAX_TIMEOUT_MILLIS) {
            "timeoutMillis must be in 1..$MAX_TIMEOUT_MILLIS or NO_TIMEOUT_MILLIS"
        }

        val deadlineNanos = Iap2ControlDeadline(timeoutMillis)
        val identified = identification.withVehicleStatusFrom(vehicleStatusProvider)
        if (identified.vehicleStatusEnabled != identification.vehicleStatusEnabled) {
            onDiagnostic("iap2 no battery reading: not declaring an electric vehicle")
        }
        Iap2IdentificationClient(session).identify(identified, requireRemaining(deadlineNanos), onDiagnostic)
        onProgress(Iap2WiredControlProgress.IdentificationAccepted)
        val core = Iap2HandshakeCore(2)
        setup@ while (true) when (core.setup) {
            Iap2HandshakeCore.Setup.AUTHENTICATE -> {
                mfi.run(session, requireRemaining(deadlineNanos), onDiagnostic)
                core.authenticated()
                onProgress(Iap2WiredControlProgress.AuthenticationAccepted)
                deadlineNanos.authenticated()
            }
            Iap2HandshakeCore.Setup.POWER -> {
                send(powerSourceUpdate(availableCurrentMilliAmps), deadlineNanos)
                core.powerSent()
            }
            Iap2HandshakeCore.Setup.SUBSCRIBE -> {
                for (subscription in subscriptions()) send(subscription, deadlineNanos)
                core.subscribed()
                onProgress(Iap2WiredControlProgress.PowerSubscriptionsSent(availableCurrentMilliAmps))
            }
            Iap2HandshakeCore.Setup.COMPLETE -> break@setup
        }
        val rxLog = Iap2RxLog()
        fun result(terminal: Iap2WiredControlTerminal) = Iap2WiredControlResult(
            terminal, Iap2WiredControlStage.entries[core.stage], core.forwarded, core.starts,
        )
        val location = Iap2LocationReporter(locationProvider, onDiagnostic)
        val vehicleStatus = Iap2VehicleStatusReporter(vehicleStatusProvider, onDiagnostic)
        try {
            while (true) {
                val remaining = remainingMillis(deadlineNanos)
                if (remaining == 0L) {
                    return result(Iap2WiredControlTerminal.TIMED_OUT)
                }
                location.tick { send(it, deadlineNanos) }
                vehicleStatus.tick { send(it, deadlineNanos) }
                core.beginIteration()
                if (core.needsStartAgain && core.startAgain(startSessionAgain().ordinal)) {
                    send(carPlayStartSession(endpoint), deadlineNanos)
                    core.startSent()
                    onProgress(Iap2WiredControlProgress.StartSessionSentAgain)
                }
                val pollTimeout = core.boundPoll(vehicleStatus.pollTimeout(location.pollTimeout(remaining)))
                val incoming = session.recv(pollTimeout)
                if (incoming == null) {
                    if (session.isClosed) {
                        return result(Iap2WiredControlTerminal.CHANNEL_CLOSED)
                    }
                    if (remainingMillis(deadlineNanos) == 0L) {
                        return result(Iap2WiredControlTerminal.TIMED_OUT)
                    }
                    continue
                }

                when (core.message(incoming.messageId)) {
                    Iap2HandshakeCore.Action.CARPLAY_AVAILABLE -> {
                        onDiagnostic("iap2 rx=0x4300 carplay-availability")
                        onDiagnostic(carPlayAvailabilitySummary(incoming.payload))
                        // LIVI sends its wired answer on every availability notification; do not gate it on
                        // the phone's advertised availability boolean.
                        send(carPlayStartSession(endpoint), deadlineNanos)
                        core.startSent()
                        onProgress(Iap2WiredControlProgress.StartSessionSent)
                    }

                    Iap2HandshakeCore.Action.LOCATION -> {
                        location.handle(incoming) { send(it, deadlineNanos) }
                    }

                    Iap2HandshakeCore.Action.VEHICLE -> {
                        vehicleStatus.handle(incoming) { send(it, deadlineNanos) }
                    }

                    else -> {
                        rxLog.line(incoming.messageId)?.let(onDiagnostic)
                        onIncoming(incoming)
                        core.forwarded()
                    }
                }
            }
        } finally {
            locationProvider?.stop()
        }
    }

    private fun send(frame: Iap2Frame, deadlineNanos: Iap2ControlDeadline) {
        session.send(frame, requireRemaining(deadlineNanos))
    }

    /** Asked while a session is awaited after `carplay-start-session`; see WiredStartAgain. */
    enum class StartAgain { WAIT, SEND, DONE }

    companion object {
        const val NO_TIMEOUT_MILLIS = Long.MAX_VALUE
        private const val DEFAULT_TIMEOUT_MILLIS = 60_000L
        private const val MAX_TIMEOUT_MILLIS = 24 * 60 * 60 * 1_000L

        /** Exact LIVI wired PowerSourceUpdate encoding: current and the charge-if-powered flag. */
        fun powerSourceUpdate(availableCurrentMilliAmps: Int): Iap2Frame =
            Iap2ControlMessages.powerSourceUpdate(availableCurrentMilliAmps, charging = true)

        /** Exact five subscription requests emitted by LIVI's wired bring-up. */
        fun subscriptions(): List<Iap2Frame> = Iap2ControlMessages.subscriptions()

        /** Builds the wired-only CarPlayStartSession message; no NCM or AirPlay socket is opened. */
        fun carPlayStartSession(endpoint: Iap2WiredCarPlayEndpoint): Iap2Frame =
            Iap2CarPlayMessages.startSession(
                wiredIpv6Addresses = endpoint.ipv6Addresses,
                airPlayPort = endpoint.airPlayPort,
                deviceIdentifier = endpoint.deviceIdentifier,
                publicKey = endpoint.publicKey,
                sourceVersion = endpoint.sourceVersion,
            )

        fun carPlayAvailabilitySummary(payload: ByteArray): String {
            return try {
                val availability = Iap2CarPlayMessages.availability(payload).wired
                val available = availability?.available
                val transport = availability?.identifier
                "iap2 4300 wiredAvailable=$available usbTransport=${transport ?: "none"}"
            } catch (error: RuntimeException) {
                "iap2 4300 decode failed: ${error.message}"
            }
        }

        private fun requireRemaining(deadlineNanos: Iap2ControlDeadline): Long = remainingMillis(deadlineNanos).also {
            if (it == 0L) throw IphoneUsbException.TimedOut("Timed out during wired iAP2 control bring-up")
        }

        private fun remainingMillis(deadlineNanos: Iap2ControlDeadline): Long = deadlineNanos.remainingMillis()

    }
}

/** Completed wired handshake actions; diagnostic wording is owned by the caller. */
sealed interface Iap2WiredControlProgress {
    data object IdentificationAccepted : Iap2WiredControlProgress
    data object AuthenticationAccepted : Iap2WiredControlProgress
    data class PowerSubscriptionsSent(val availableCurrentMilliAmps: Int) : Iap2WiredControlProgress
    /** A successful answer to a phone availability notification, including repeated notifications. */
    data object StartSessionSent : Iap2WiredControlProgress
    /** CoPlay's successful second request after the USB network opened without an AirPlay connection. */
    data object StartSessionSentAgain : Iap2WiredControlProgress
}

/** A configured wired AirPlay endpoint; configuration does not claim that either service is live. */
class Iap2WiredCarPlayEndpoint(
    ipv6Addresses: List<String>,
    val airPlayPort: Int,
    val publicKey: String,
    val sourceVersion: String,
    val deviceIdentifier: String? = null,
) {
    /** A stable copy so a caller cannot mutate a validated endpoint before it is encoded. */
    val ipv6Addresses: List<String> = ipv6Addresses.toList()

    init {
        require(ipv6Addresses.isNotEmpty()) { "At least one wired IPv6 address is required" }
        require(ipv6Addresses.all(::isIpv6Literal)) { "Every wired address must be an IPv6 text literal" }
        require(airPlayPort in 1..65535) { "airPlayPort must be in 1..65535" }
        require(publicKey.isNotEmpty()) { "publicKey is required and must not be empty" }
        require(sourceVersion.isNotEmpty()) { "sourceVersion is required and must not be empty" }
        require('\u0000' !in publicKey) { "publicKey must not contain U+0000" }
        require('\u0000' !in sourceVersion) { "sourceVersion must not contain U+0000" }
        deviceIdentifier?.let {
            require(it.isNotEmpty()) { "deviceIdentifier is optional, but must not be empty when provided" }
            require('\u0000' !in it) { "deviceIdentifier must not contain U+0000" }
        }
    }

    private companion object {
        fun isIpv6Literal(value: String): Boolean {
            if (value.contains('%') || '\u0000' in value || !value.contains(':')) return false
            return try {
                InetAddress.getByName(value) is Inet6Address
            } catch (_: Exception) {
                false
            }
        }
    }
}

enum class Iap2WiredControlStage {
    IDENTIFIED,
    AUTHENTICATED,
    SUBSCRIBED,
    CARPLAY_START_SENT,
}

enum class Iap2WiredControlTerminal { CHANNEL_CLOSED, TIMED_OUT }

/** End state of the control loop only; it is not evidence of NCM or AirPlay availability. */
data class Iap2WiredControlResult(
    val terminal: Iap2WiredControlTerminal,
    val stage: Iap2WiredControlStage,
    val forwardedFrames: Int,
    val carPlayStartSessionsSent: Int,
)
