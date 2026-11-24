package run.jianyun.coplay.media

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Real JNI/UDP contracts for the capture platform boundary. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class MicrophonePlatformBoundaryTest {
    @Test fun callbackFailureKeepsThrowableIdentityAndCommitsOnlyCompletedFrames() {
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { receiver ->
            receiver.soTimeout = 5_000
            val handle = NativeMicrophone.create(ByteArray(32), 100, receiver.localAddress.address,
                0, receiver.localPort, 0, 320, 640, 16_000, 1, 0)
            assertNotEquals(0L, handle)
            val stats = NativeCaptureStats.create(0)
            val failure = IllegalStateException("capture callback failed")
            val observedNonces = mutableListOf<Long>()
            val host = Host {
                // Reenter the same native owner before each frame; the preceding send is complete.
                observedNonces.add(NativeMicrophone.uplinkNonce(handle))
                if (observedNonces.size == 2) throw failure
                true
            }
            try {
                assertSame(failure, assertThrows(IllegalStateException::class.java) {
                    NativeMicrophone.feed(handle, ByteArray(1280), 1280, 1_000_000_000,
                        false, 0, 0, host, stats)
                })
                assertEquals(listOf(0L, 1L), observedNonces)
                val snapshot = NativeCaptureStats.snapshot(stats, 1_000_000_000, true)!!
                assertEquals(1L, snapshot[5])
                assertEquals(1L, snapshot[7])
                assertEquals(1L, NativeMicrophone.uplinkNonce(handle))
                receiver.receive(DatagramPacket(ByteArray(2048), 2048))
                receiver.soTimeout = 50
                assertThrows(java.net.SocketTimeoutException::class.java) {
                    receiver.receive(DatagramPacket(ByteArray(2048), 2048))
                }
            } finally {
                NativeMicrophone.close(handle)
            }
        }
    }

    @Test fun sameKeyRestartResumesNonceAndStartsFreshRtpOnTheRealSocket() {
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { receiver ->
            receiver.soTimeout = 5_000
            var seed = 7L
            repeat(2) {
                val handle = NativeMicrophone.create(ByteArray(32), 100, receiver.localAddress.address,
                    0, receiver.localPort, 0, 320, 640, 16_000, 1, seed)
                assertNotEquals(0L, handle)
                try {
                    assertEquals(0, NativeMicrophone.feed(handle, ByteArray(640), 640, 1_000_000_000,
                        false, 0, 0, Host { true }, NativeCaptureStats.create(0)))
                    val packet = DatagramPacket(ByteArray(2048), 2048)
                    receiver.receive(packet)
                    assertArrayEquals(ByteArray(6), packet.data.copyOfRange(2, 8))
                    assertEquals(seed, ByteBuffer.wrap(packet.data, packet.length - 8, 8)
                        .order(ByteOrder.LITTLE_ENDIAN).long)
                    seed = NativeMicrophone.uplinkNonce(handle)
                    assertEquals(8L + it, seed)
                } finally {
                    NativeMicrophone.close(handle)
                }
            }
        }
    }

    private class Host(private val running: () -> Boolean) {
        fun captureRunning(): Boolean = running()
        fun captureEchoSource(): EchoReference? = null
        fun restorePlatformEchoCancellation() { error("Echo is disabled") }
    }
}
