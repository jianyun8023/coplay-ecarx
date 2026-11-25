package run.jianyun.coplay.transport

import run.jianyun.coplay.iap2.body.Iap2BodyReader
import run.jianyun.coplay.iap2.catalog.Iap2Endpoints
import run.jianyun.coplay.iap2.message.Iap2Messages
import run.jianyun.coplay.iap2.session.Iap2Session
import run.jianyun.coplay.iap2.wire.Iap2Frame
import run.jianyun.coplay.transport.Iap2VehicleStatus.electricVehicleComponents
import java.io.IOException

private const val COPLAY_EA_PROTOCOL = "run.jianyun.coplay"

class Iap2WirelessIdentification(
    val bluetoothMac: String,
    val ssid: String,
) {
    private val macBytes: ByteArray

    init {
        require(MAC_ADDRESS.matches(bluetoothMac)) {
            "bluetoothMac must be six colon-separated hexadecimal bytes"
        }
        require(ssid.isNotBlank()) { "Wireless SSID must not be blank" }
        require('\u0000' !in ssid) { "Wireless SSID must not contain U+0000" }
        macBytes = ByteArray(6) { index ->
            bluetoothMac.substring(index * 3, index * 3 + 2).toInt(16).toByte()
        }
    }

    internal fun bluetoothMacBytes(): ByteArray = macBytes.copyOf()

    private companion object {
        private val MAC_ADDRESS = Regex("^[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}$")
    }
}

data class Iap2IdentificationConfig(
    val name: String,
    val modelIdentifier: String,
    val manufacturer: String,
    val serialNumber: String,
    val firmwareVersion: String,
    val hardwareVersion: String,
    val carPlayUsbInterfaceNumber: Int,
    val language: String = "en",
    val externalAccessoryProtocol: String = COPLAY_EA_PROTOCOL,
    val wireless: Iap2WirelessIdentification? = null,
    val locationInformationEnabled: Boolean = false,
    val vehicleStatusEnabled: Boolean = false,
    val chargingConnectors: EvChargingConnectors = EvChargingConnectors.CCS2_TYPE2,
    val vehicleSpeedEnabled: Boolean = false,
) {
    constructor(
        name: String,
        modelIdentifier: String,
        manufacturer: String,
        serialNumber: String,
        firmwareVersion: String,
        hardwareVersion: String,
        wireless: Iap2WirelessIdentification,
        language: String = "en",
        externalAccessoryProtocol: String = COPLAY_EA_PROTOCOL,
    ) : this(
        name = name,
        modelIdentifier = modelIdentifier,
        manufacturer = manufacturer,
        serialNumber = serialNumber,
        firmwareVersion = firmwareVersion,
        hardwareVersion = hardwareVersion,
        carPlayUsbInterfaceNumber = 0,
        language = language,
        externalAccessoryProtocol = externalAccessoryProtocol,
        wireless = wireless,
    )

    init {
        listOf(name, modelIdentifier, manufacturer, serialNumber, firmwareVersion, hardwareVersion).forEach {
            require(it.isNotBlank()) { "Identification identity strings must not be blank" }
        }
        require(language.isNotBlank()) { "Identification language must not be blank" }
        require(externalAccessoryProtocol.isNotBlank()) { "External accessory protocol must not be blank" }
        listOf(
            name,
            modelIdentifier,
            manufacturer,
            serialNumber,
            firmwareVersion,
            hardwareVersion,
            language,
            externalAccessoryProtocol,
        ).forEach {
            require('\u0000' !in it) { "NUL-terminated identification strings must not contain U+0000" }
        }
        require(carPlayUsbInterfaceNumber in 0..0xff) {
            "carPlayUsbInterfaceNumber must be in 0..255"
        }
    }
}

internal enum class Iap2WirelessLinkRole {
    BLUETOOTH_BOOTSTRAP,

    RUNTIME_TUNNEL,
}

internal fun Iap2IdentificationConfig.forWirelessLink(
    role: Iap2WirelessLinkRole,
    wirelessIdentification: Iap2WirelessIdentification,
): Iap2IdentificationConfig {
    val wirelessConfig = copy(wireless = wirelessIdentification)
    return when (role) {
        Iap2WirelessLinkRole.BLUETOOTH_BOOTSTRAP -> wirelessConfig.copy(
            locationInformationEnabled = false,
            vehicleStatusEnabled = false,
            vehicleSpeedEnabled = false,
        )
        Iap2WirelessLinkRole.RUNTIME_TUNNEL -> wirelessConfig
    }
}

sealed class Iap2IdentificationException(message: String) : IOException(message) {
    class Rejected(
        parameterIds: Set<Int>,
        val unsupportedMessagesSent: Iap2RejectedMessageList? = null,
        val unsupportedMessagesReceived: Iap2RejectedMessageList? = null,
    ) : Iap2IdentificationException(
        "iAP2 identification rejected before MFi authentication; parameters ${parameterIds.sorted().hexadecimalIds()}; " +
            "unsupported messages sent=${unsupportedMessagesSent?.diagnostic() ?: "absent"} " +
            "received=${unsupportedMessagesReceived?.diagnostic() ?: "absent"}",
    ) {
        val parameterIds: Set<Int> = parameterIds.toSet()
    }

    class UnexpectedMessage(messageId: Int) : Iap2IdentificationException(
        "Unexpected iAP2 identification message 0x${messageId.toString(16).padStart(4, '0')}",
    )
}

data class Iap2RejectedMessageList internal constructor(
    val messageIds: List<Int>,
    val payloadCount: Int,
    val emptyPayloadCount: Int,
    val malformedPayloadCount: Int,
    val omittedMessageCount: Int,
) {
    internal fun diagnostic(): String =
        "${messageIds.hexadecimalIds()} " +
            "payloads=$payloadCount empty=$emptyPayloadCount malformed=$malformedPayloadCount " +
            "duplicateParameters=${payloadCount > 1} " +
            "duplicateRetainedIds=${messageIds.size != messageIds.toSet().size} " +
            "omitted=$omittedMessageCount"
}

private fun Iterable<Int>.hexadecimalIds(): String =
    joinToString(prefix = "[", postfix = "]") { "0x${it.toString(16).padStart(4, '0')}" }

class Iap2IdentificationClient(private val session: Iap2Session) {
    @Throws(IphoneUsbException::class, Iap2IdentificationException::class)
    fun identify(
        config: Iap2IdentificationConfig,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        onProgress: (String) -> Unit = {},
        onLinkReady: () -> Unit = {},
    ) = exchange(session::awaitReady, session::recv, session::send, config, timeoutMillis, onProgress, onLinkReady)

    companion object {
        internal fun exchange(
            awaitReady: (Long) -> Boolean,
            recv: (Long) -> Iap2Frame?,
            send: (Iap2Frame, Long) -> Unit,
            config: Iap2IdentificationConfig,
            timeoutMillis: Long,
            onProgress: (String) -> Unit,
            onLinkReady: () -> Unit = {},
        ) {
            require(timeoutMillis in 1..MAXIMUM_TIMEOUT_MILLIS) {
                "timeoutMillis must be in 1..$MAXIMUM_TIMEOUT_MILLIS"
            }
            val deadlineNanos = Iap2HandshakeDeadline(0, timeoutMillis)
            val core = Iap2HandshakeCore(0)
            if (!awaitReady(remainingMillis(deadlineNanos))) {
                throw IphoneUsbException.TimedOut("Timed out waiting for iAP2 control session readiness")
            }
            core.linkReady()
            onLinkReady()
            while (true) {
                val frame = recv(remainingMillis(deadlineNanos))
                    ?: throw IphoneUsbException.TimedOut("Timed out waiting for iAP2 identification")
                when (core.message(frame.messageId)) {
                    Iap2HandshakeCore.Action.IDENTIFICATION_INFO -> send(identificationInformation(config, core.omitted()), remainingMillis(deadlineNanos))
                    Iap2HandshakeCore.Action.IDENTIFICATION_ACCEPTED -> return
                    Iap2HandshakeCore.Action.IDENTIFICATION_REJECTED -> {
                        val rejection = identificationRejection(frame)
                        if (!core.rejected(rejection)) throw rejection
                        val omitted = core.omitted()
                        onProgress("iap2 identification retry without unsupported messages ${omitted.sorted().hexadecimalIds()}")
                        send(identificationInformation(config, omitted), remainingMillis(deadlineNanos))
                    }
                    else -> throw Iap2IdentificationException.UnexpectedMessage(frame.messageId)
                }
            }
        }

        const val START_IDENTIFICATION = 0x1d00
        const val IDENTIFICATION_INFORMATION = 0x1d01
        const val IDENTIFICATION_ACCEPTED = 0x1d02
        const val IDENTIFICATION_REJECTED = 0x1d03

        private const val DEFAULT_TIMEOUT_MILLIS = 10_000L
        private const val MAXIMUM_TIMEOUT_MILLIS = 5 * 60 * 1_000L

        internal fun identificationRejection(frame: Iap2Frame): Iap2IdentificationException.Rejected =
            Iap2HandshakeCore.rejection(Iap2BodyReader.of(frame).list())

        internal fun Iap2IdentificationException.Rejected.omittableMessages(): Set<Int>? = Iap2HandshakeCore.omittable(this)

        fun identificationInformation(config: Iap2IdentificationConfig, omitted: Set<Int> = emptySet()): Iap2Frame {
            val wireless = config.wireless
            var sentMessages = if (config.locationInformationEnabled) {
                MESSAGES_SENT_BY_ACCESSORY + LOCATION_INFORMATION
            } else {
                MESSAGES_SENT_BY_ACCESSORY
            }
            var receivedMessages = if (config.locationInformationEnabled) {
                MESSAGES_RECEIVED_FROM_PHONE + START_LOCATION_INFORMATION + STOP_LOCATION_INFORMATION
            } else {
                MESSAGES_RECEIVED_FROM_PHONE
            }
            if (config.vehicleStatusEnabled) {
                sentMessages += Iap2VehicleStatus.VEHICLE_STATUS_UPDATE
                receivedMessages += intArrayOf(
                    Iap2VehicleStatus.START_VEHICLE_STATUS_UPDATES,
                    Iap2VehicleStatus.STOP_VEHICLE_STATUS_UPDATES,
                )
            }
            return Iap2Messages.build(Iap2Endpoints.IDENTIFICATION_INFORMATION) {
                string(0, config.name)
                string(1, config.modelIdentifier)
                string(2, config.manufacturer)
                string(3, config.serialNumber)
                string(4, config.firmwareVersion)
                string(5, config.hardwareVersion)
                u16List(
                    6,
                    if (wireless == null) {
                        sentMessages.asIterable()
                    } else {
                        sentMessages.filterNot { it == POWER_SOURCE_UPDATE }.toIntArray().asIterable() +
                            ACCESSORY_WIFI_CONFIGURATION_INFORMATION
                    }.filterNot { it in omitted },
                )
                u16List(
                    7,
                    if (wireless == null) {
                        receivedMessages.asIterable()
                    } else {
                        receivedMessages.asIterable() + WIRELESS_PHONE_MESSAGES.asIterable()
                    }.filterNot { it in omitted },
                )
                u8(8, if (wireless == null) 2 else 0)
                u16(9, 20)
                group(10) {
                    u8(0, 1)
                    string(1, config.externalAccessoryProtocol)
                    u8(2, 0)
                }
                string(12, config.language)
                strings(13, listOf(config.language))
                if (wireless == null) {
                    group(16) {
                        u16(0, 0)
                        string(1, "USBHostTransport")
                        void(2)
                        u8(3, config.carPlayUsbInterfaceNumber)
                        void(4)
                    }
                } else {
                    group(17) {
                        u16(0, 0)
                        string(1, "blue")
                        void(2)
                        bytes(3, wireless.bluetoothMacBytes())
                        string(4, "blue")
                        void(5)
                    }
                    group(24) {
                        u16(0, 1)
                        string(1, wireless.ssid)
                        void(2)
                        u16(3, 1)
                        void(4)
                        void(5)
                    }
                }
                if (config.vehicleStatusEnabled) electricVehicleComponents(config.manufacturer, config.chargingConnectors)
                if (config.locationInformationEnabled) {
                    group(22) {
                        u16(0, 0)
                        string(1, config.name)
                        void(17)
                        void(18)
                        if (config.vehicleSpeedEnabled) void(20)
                    }
                }
                group(30) {
                    u16(0, 42)
                    string(1, "RouteGuidance")
                    u16(2, 64)
                    u16(4, 64)
                    u16(6, 8)
                    u16(7, 64)
                    u16(8, 8)
                }
            }
        }

        private fun remainingMillis(deadlineNanos: Iap2HandshakeDeadline): Long = deadlineNanos.remaining().also {
            if (it == 0L) throw IphoneUsbException.TimedOut("iAP2 identification timed out")
        }

        private val MESSAGES_SENT_BY_ACCESSORY = intArrayOf(
            0xaa01,
            0xaa03,
            0x5000,
            0x5002,
            0x5200,
            0x5203,
            0xae00,
            0xae02,
            0x4157,
            0x4159,
            0x4154,
            0x4156,
            0xae03,
            0x4301,
        )
        private val MESSAGES_RECEIVED_FROM_PHONE = intArrayOf(
            0xaa00,
            0xaa02,
            0xaa04,
            0xaa05,
            0xea00,
            0xea01,
            0x5001,
            0x5201,
            0x5202,
            0x5204,
            0xae01,
            0x4158,
            0x4155,
            0x4300,
        )
        private const val POWER_SOURCE_UPDATE = 0xae03
        private const val CARPLAY_AVAILABILITY = 0x4300
        private const val CARPLAY_START_SESSION = 0x4301
        private const val ACCESSORY_WIFI_CONFIGURATION_INFORMATION = 0x5703
        private const val LOCATION_INFORMATION = 0xfffb
        private const val START_LOCATION_INFORMATION = 0xfffa
        private const val STOP_LOCATION_INFORMATION = 0xfffc
        private val WIRELESS_PHONE_MESSAGES = intArrayOf(0x4e0d, 0x4e0e, 0x5702)
    }
}
