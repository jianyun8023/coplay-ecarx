package run.jianyun.coplay.transport

import java.io.IOException

enum class ConnectionFailureCause {
    CHOSEN_IPHONE_NOT_PAIRED, NO_PAIRED_IPHONE, IPHONE_NOT_CHOSEN,
    CAR_HOTSPOT_OFF, CAR_HOTSPOT_DETAILS_DIFFER, HOTSPOT_INTERFACE_NOT_FOUND, CAR_HOTSPOT_START_TIMED_OUT,
    CAR_HOTSPOT_START_FAILED,

    WIRELESS_CARPLAY_UNAVAILABLE,

    WIRELESS_TRANSPORT_NOT_STARTED,

    WIRELESS_BLUETOOTH_LINK_FAILED,

    WIRELESS_PHONE_NOT_RESPONDING,

    WIRELESS_AUTHENTICATION_FAILED,

    WIRELESS_TUNNEL_NOT_STARTED,
}

open class ConnectionFailureException(val reason: ConnectionFailureCause, message: String, cause: Throwable? = null) :
    IOException(message, cause)
