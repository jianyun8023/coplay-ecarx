package run.jianyun.coplay.airplay

import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong

class AirPlayListenerIdentity(val generation: Int) {
    val id: Long = nextId.incrementAndGet()
    private companion object { val nextId = AtomicLong() }
}

data class AirPlayTcpAccepted(
    val listener: AirPlayListenerIdentity,
    val internal: Boolean,
    val acceptedAtNanos: Long,
)

internal fun isInternalAirPlayPeer(peer: InetAddress, local: InetAddress): Boolean =
    peer.isLoopbackAddress || peer == local ||
        runCatching { NetworkInterface.getByInetAddress(peer) != null }.getOrDefault(true)

internal fun ServerSocket.acceptFrom(
    expected: InetAddress,
    onRejected: (InetAddress?) -> Unit = {},
): Socket {
    while (true) {
        val socket = accept()
        if (socket.inetAddress == expected) {
            return socket
        }
        onRejected(socket.inetAddress)
        runCatching { socket.close() }
    }
}
