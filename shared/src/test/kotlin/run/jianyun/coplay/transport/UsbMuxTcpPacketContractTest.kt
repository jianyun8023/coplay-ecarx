package run.jianyun.coplay.transport

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class UsbMuxTcpPacketContractTest {
    @Test fun everyFieldDecodesOnceWithoutCopyingThePayload() {
        val fields = intArrayOf(62078, 0x19, Int.MIN_VALUE, -1, 0xabcd)
        val payload = byteArrayOf(5, 6, 7)
        val packet = NativeUsbMux.decodeTcpPacket(arrayOf(fields, payload, null))
        assertEquals(62078, packet.destination)
        assertEquals(0x19, packet.flags)
        assertEquals(Int.MIN_VALUE, packet.sequence)
        assertEquals(-1, packet.acknowledgement)
        assertEquals(0xabcd, packet.window)
        assertSame(payload, packet.payload)
        fields.fill(0) // No delayed casts or array indexing when business code reads the DTO.
        assertEquals(62078, packet.destination)
        assertEquals(0x19, packet.flags)
        assertEquals(Int.MIN_VALUE, packet.sequence)
        assertEquals(-1, packet.acknowledgement)
        assertEquals(0xabcd, packet.window)
    }

    @Test fun realNativeParserMatchesAnIndependentTcpHeaderForEveryField() {
        // Network bytes are independent of encodeTcp and the Kotlin JNI layout decoder.
        for (flags in listOf(0, 1, 4, 0x12, 0x19, 0xff)) {
            for (payload in listOf(byteArrayOf(), byteArrayOf(0, -1, 42))) {
                val segment = ByteBuffer.allocate(20 + payload.size)
                    .putShort(1234).putShort(62078.toShort())
                    .putInt(0x89abcdef.toInt()).putInt(0xfedcba98.toInt())
                    .put(0x50).put(flags.toByte()).putShort(0xabcd.toShort())
                    .putShort(0).putShort(0).put(payload).array()
                val packet = NativeUsbMux.parseTcpPacket(6, segment)!!
                assertEquals(62078, packet.destination)
                assertEquals(flags, packet.flags)
                assertEquals(0x89abcdef.toInt(), packet.sequence)
                assertEquals(0xfedcba98.toInt(), packet.acknowledgement)
                assertEquals(0xabcd, packet.window)
                assertArrayEquals(payload, packet.payload)
            }
        }
    }

    @Test fun nonTcpAndMalformedNetworkFramesKeepNativeBehavior() {
        assertNull(NativeUsbMux.parseTcpPacket(0, byteArrayOf()))
        assertNull(NativeUsbMux.parseTcpPacket(99, byteArrayOf()))
        assertThrows(IphoneUsbException.Protocol::class.java) { NativeUsbMux.parseTcpPacket(6, ByteArray(19)) }
        assertThrows(IphoneUsbException.Protocol::class.java) { NativeUsbMux.parseTcpPacket(6, ByteArray(20)) }
    }

    @Test fun malformedJniResultsFailWithAContractExceptionInsteadOfRawCastsOrIndices() {
        for (raw in listOf(
            emptyArray(),
            arrayOf<Any?>(null, byteArrayOf()),
            arrayOf<Any?>("not integer fields", byteArrayOf()),
            arrayOf<Any?>(IntArray(4), byteArrayOf()),
            arrayOf<Any?>(IntArray(6), byteArrayOf()),
            arrayOf<Any?>(IntArray(5)),
            arrayOf<Any?>(IntArray(5), null),
            arrayOf<Any?>(IntArray(5), "not bytes"),
        )) {
            assertThrows(UsbMuxContractException::class.java) { NativeUsbMux.decodeTcpPacket(raw) }
        }
    }
}
