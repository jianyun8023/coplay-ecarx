package run.jianyun.coplay.hud

import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class EcarxMqttTest {
    @Test fun jsonEscapeQuotesBackslashAndControlCharacters() {
        assertEquals("a\\\"b\\\\c", EcarxMqtt.jsonEscape("a\"b\\c"))
        assertEquals("a b", EcarxMqtt.jsonEscape("a\nb"))
    }

    @Test fun connectReturnsHandshakenSocketAndLeavesItOpen() {
        Broker { output -> output.write(byteArrayOf(0x20, 2, 0, 0)) }.use { broker ->
            val socket = requireNotNull(EcarxMqtt.connect("coplay-test", port = broker.port, readTimeoutMs = 5_000))
            assertFalse(socket.isClosed)
            socket.close()
            assertEquals(-1, broker.peerClosed())
        }
    }

    @Test fun connectClosesSocketWhenConnackReadTimesOut() {
        Broker(readConnack = false).use { broker ->
            assertNull(EcarxMqtt.connect("coplay-test", port = broker.port, readTimeoutMs = 200))
            assertEquals(-1, broker.peerClosed())
        }
    }

    @Test fun connectClosesSocketWhenConnackRejected() {
        Broker { output -> output.write(byteArrayOf(0x20, 2, 0, 5)) }.use { broker ->
            assertNull(EcarxMqtt.connect("coplay-test", port = broker.port, readTimeoutMs = 5_000))
            assertEquals(-1, broker.peerClosed())
        }
    }

    private class Broker(
        readConnack: Boolean = true,
        reply: (OutputStream) -> Unit = {},
    ) : AutoCloseable {
        private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 10_000 }
        private val eof = AtomicInteger(Int.MIN_VALUE)
        private val peer = thread(name = "coplay-mqtt-broker") {
            try {
                server.accept().use { client ->
                    client.soTimeout = 3_000
                    val connect = EcarxMqtt.readPacket(client.getInputStream())?.first ?: Int.MIN_VALUE
                    if (connect != 0x10) eof.set(connect)
                    if (readConnack) reply(client.getOutputStream())
                    if (eof.get() == Int.MIN_VALUE) eof.set(runCatching { client.getInputStream().read() }.getOrDefault(Int.MIN_VALUE))
                }
            } catch (_: IOException) {
            }
        }

        val port: Int get() = server.localPort

        fun peerClosed(): Int {
            peer.join(10_000)
            assertFalse(peer.isAlive)
            return eof.get()
        }

        override fun close() {
            server.close()
            peer.join(10_000)
        }
    }
}
