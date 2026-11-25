package run.jianyun.coplay.transport

import run.jianyun.coplay.network.WirelessStartupException
import run.jianyun.coplay.network.WirelessStartupFailure
import java.io.IOException

object BluetoothLinkCheck {
    fun looksUnreal(connectMillis: Long, bytesReceived: Long): Boolean =
        connectMillis < INSTANT_CONNECT_MILLIS && bytesReceived == 0L

    fun controlProvesUnreal(controlConnected: Boolean, controlMillis: Long): Boolean =
        controlConnected && controlMillis < INSTANT_CONNECT_MILLIS

    const val INSTANT_CONNECT_MILLIS = 50L

    const val SILENCE_MILLIS = 12_000L

    const val UNREAL_MARK = "connections that are not real"

    fun socketServiceMissing(failure: Throwable): Boolean =
        generateSequence(failure) { it.cause }.take(4).any {
            val message = it.message.orEmpty()
            (it is NullPointerException && "IBluetoothSocketManager" in message) ||
                (it is IOException && "get socket manager failed" in message)
        }

    fun connectFailure(failure: Throwable, address: String): IOException = when {
        socketServiceMissing(failure) -> WirelessStartupException(
            WirelessStartupFailure.BLUETOOTH_UNUSABLE,
            "Android Bluetooth on this head unit $NO_SOCKETS_MARK: its Bluetooth service has no socket manager",
        ).apply { initCause(failure) }
        failure is IOException -> failure
        else -> IOException("Could not connect RFCOMM to $address", failure)
    }

    const val NO_SOCKETS_MARK = "cannot open connections for apps"
}
