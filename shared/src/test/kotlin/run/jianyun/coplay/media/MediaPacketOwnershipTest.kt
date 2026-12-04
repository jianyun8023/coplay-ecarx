package run.jianyun.coplay.media

import run.jianyun.coplay.airplay.HeapPacket
import run.jianyun.coplay.airplay.MediaPacket
import run.jianyun.coplay.airplay.VideoCodec
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaPacketOwnershipTest {
    private class CountingPacket(private val bytes: ByteArray, override val flags: Int = 0) : MediaPacket() {
        var releases = 0
        override val size: Int get() = bytes.size
        override fun copyInto(target: ByteBuffer, offset: Int, length: Int) { target.put(bytes, offset, length) }
        override fun toByteArray(): ByteArray = bytes
        override fun share(): MediaPacket = this
        override fun release() { releases++ }
    }

    @Test
    fun aNativeAnnexBFrameIsUsedAsIsAndItsFlagsDecideRandomAccess() {
        val idr = CountingPacket(byteArrayOf(0, 0, 0, 1, 0x65), MediaPacket.FLAG_ANNEX_B or MediaPacket.FLAG_RANDOM_ACCESS_H264)
        assertSame(idr, idr.annexBOrNull())
        assertTrue(idr.isRandomAccess(VideoCodec.H264))
        assertFalse(idr.isRandomAccess(VideoCodec.H265))
        assertNull(CountingPacket(byteArrayOf(0, 0, 0, 9, 1), flags = 0).let { NativeLike(it) }.annexBOrNull())
    }

    @Test
    fun aKotlinFrameIsConvertedAsBefore() {
        val lengthPrefixed = HeapPacket(byteArrayOf(0, 0, 0, 2, 0x65, 0x11))
        val converted = lengthPrefixed.annexBOrNull()!!
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 0x65, 0x11), converted.toByteArray())
        assertTrue(converted.isRandomAccess(VideoCodec.H264))
        val annexB = HeapPacket(byteArrayOf(0, 0, 0, 1, 0x41))
        assertSame(annexB, annexB.annexBOrNull())
        assertNull(HeapPacket(byteArrayOf(0, 0, 0, 9, 1)).annexBOrNull())
    }

    private class NativeLike(private val inner: MediaPacket) : MediaPacket() {
        override val size get() = inner.size
        override val flags get() = inner.flags
        override fun copyInto(target: ByteBuffer, offset: Int, length: Int) = inner.copyInto(target, offset, length)
        override fun toByteArray() = inner.toByteArray()
        override fun share() = this
        override fun release() = inner.release()
    }
}
