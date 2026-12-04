package run.jianyun.coplay.media

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCrypto
import android.media.MediaFormat
import android.view.Surface
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowMediaCodec
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, shadows = [MapMirrorSharedDecoderTest.TrackedCodec::class])
class MapMirrorSharedDecoderTest {
    private val surfaces = mutableListOf<Surface>()
    private val fanouts = CopyOnWriteArrayList<FakeFanout>()
    private val reports = CopyOnWriteArrayList<String>()
    private lateinit var sink: AndroidMediaSink
    private val avcC = byteArrayOf(1, 0x42, 0xC0.toByte(), 0x1E, 0xFF.toByte(), 0xE1.toByte(),
        0, 4, 0x67, 0x42, 0xC0.toByte(), 0x1E, 1, 0, 2, 0x68, 0xCE.toByte())
    private val idr = byteArrayOf(0, 0, 0, 1, 0x65, 0x88.toByte(), 0x84.toByte(), 0x21)

    @Before fun setUp() {
        TrackedCodec.outputs.clear()
        TrackedCodec.live.set(0)
        ShadowMediaCodec.addDecoder(MediaFormat.MIMETYPE_VIDEO_AVC,
            ShadowMediaCodec.CodecConfig(64 * 1024, 64 * 1024, object : ShadowMediaCodec.CodecConfig.Codec {
                override fun onConfigured(format: MediaFormat?, surface: Surface?, crypto: MediaCrypto?, flags: Int) {
                    TrackedCodec.outputs += surface
                }
                override fun process(input: ByteBuffer, output: ByteBuffer) { output.put(input) }
            }))
        sink = AndroidMediaSink(surface = null)
        sink.videoFanoutFactory = { _, _, _ -> FakeFanout(surface()).also { fanouts += it } }
        sink.setVideoDiagnosticHandler(MAP) { reports += it }
    }

    @After fun tearDown() {
        sink.close()
        assertTrue(sink.awaitVideoReleased(5_000))
        surfaces.forEach(Surface::release)
        ShadowMediaCodec.clearCodecs()
    }

    @Test fun mirrorsOfTheMapShareTheMapsDecoder() {
        val dashboard = surface()
        val card = surface()
        val launcher = surface()
        sink.setSurface(MAP, dashboard)
        start()
        assertSame(dashboard, TrackedCodec.outputs.single())

        sink.setMirrorSurface(MAP, "card", card)
        sink.setMirrorSurface(MAP, "launcher:1", launcher)
        frame()
        val fanout = fanouts.single()
        assertEquals("one decoder for the map and both copies", 1, TrackedCodec.live.get())
        assertSame("the codec moved to the fanout without a rebuild", fanout.input, TrackedCodec.lastOutputSurface)
        assertSame(dashboard, fanout.shownOn)
        assertEquals(mapOf("card" to card, "launcher:1" to launcher), fanout.mirrors)

        sink.setMirrorSurface(MAP, "card", null)
        frame()
        assertEquals(mapOf("launcher:1" to launcher), fanout.mirrors)
        sink.setMirrorSurface(MAP, "launcher:1", null)
        frame()
        assertTrue("the fanout freed the dashboard surface before the codec went back", fanout.closed)
        assertNull(fanout.shownOn)
        assertSame(dashboard, TrackedCodec.lastOutputSurface)
        assertEquals(1, TrackedCodec.live.get())
    }

    @Test fun aMirrorWithoutTheDashboardStillDecodesOnce() {
        val card = surface()
        sink.setMirrorSurface(MAP, "card", card)
        start()
        val fanout = fanouts.single()
        assertSame(fanout.input, TrackedCodec.outputs.single())
        assertNull(fanout.shownOn)
        assertEquals(1, TrackedCodec.live.get())

        val dashboard = surface()
        sink.setSurface(MAP, dashboard)
        frame()
        assertSame(dashboard, fanout.shownOn)
        assertEquals(1, TrackedCodec.outputs.size)
    }

    @Test fun detachingTheDashboardSurfaceKeepsTheMirrorsRunning() {
        val dashboard = surface()
        sink.setSurface(MAP, dashboard)
        sink.setMirrorSurface(MAP, "card", surface())
        start()
        val fanout = fanouts.single()
        assertSame(dashboard, fanout.shownOn)
        assertTrue(sink.beginSurfaceDetach(dashboard).await())
        assertNull("the fanout let go of the surface before the detach returned", fanout.shownOn)
        assertFalse(fanout.closed)
        assertEquals(1, TrackedCodec.live.get())
    }

    @Test fun aNewMapDecoderPicksUpTheMirrors() {
        val card = surface()
        sink.setMirrorSurface(MAP, "card", card)
        start()
        sink.onScreenStreamActive(MAP, false)
        sink.onScreenStreamActive(MAP, true)
        sink.setVideoDiagnosticHandler(MAP) { reports += it }
        start()
        assertEquals(2, fanouts.size)
        assertTrue(fanouts.first().closed)
        assertEquals(mapOf("card" to card), fanouts.last().mirrors)
    }

    @Test fun theMainScreenKeepsADecoderPerMirror() {
        assertFalse(mirrorsShareDecoder(MAIN_SCREEN_TYPE))
        assertTrue(mirrorsShareDecoder(MAP))
    }

    @Test fun laneSamplingKeepsTheMainDecoderWhenTheWindowGoesAway() {
        val host = surface()
        val lane = surface()
        sink.onScreenStreamActive(MAIN_SCREEN_TYPE, true)
        assertFalse(sink.mainScreenReceiving)
        sink.setSurface(MAIN_SCREEN_TYPE, host)
        sink.onVideoConfig(MAIN_SCREEN_TYPE, avcC)
        frame(MAIN_SCREEN_TYPE)
        assertTrue(sink.mainScreenReceiving)
        sink.setLaneVisionSurface(lane)
        frame(MAIN_SCREEN_TYPE)

        val fanout = fanouts.single()
        assertSame(fanout.input, TrackedCodec.lastOutputSurface)
        assertTrue(sink.beginSurfaceDetach(host).await())
        assertTrue(sink.hasActiveOutputSurface(MAIN_SCREEN_TYPE))
        assertNull(fanout.shownOn)
        assertSame(lane, fanout.mirrors[LANE_VISION_MIRROR])
        assertEquals(1, TrackedCodec.live.get())

        val replacement = surface()
        sink.setSurface(MAIN_SCREEN_TYPE, replacement)
        frame(MAIN_SCREEN_TYPE)
        assertSame(replacement, fanout.shownOn)
        assertEquals(1, TrackedCodec.outputs.size)
        sink.onScreenStreamActive(MAIN_SCREEN_TYPE, false)
        assertFalse(sink.mainScreenReceiving)
    }

    @Test fun laneSamplingCanStartAfterTheMainWindowHasGone() {
        val host = surface()
        sink.setSurface(MAIN_SCREEN_TYPE, host)
        sink.onVideoConfig(MAIN_SCREEN_TYPE, avcC)
        frame(MAIN_SCREEN_TYPE)
        assertTrue(sink.beginSurfaceDetach(host).await())
        assertEquals(0, TrackedCodec.live.get())

        sink.setLaneVisionSurface(surface())
        frame(MAIN_SCREEN_TYPE)
        val fanout = fanouts.single()
        assertSame(fanout.input, TrackedCodec.outputs.last())
        assertNull(fanout.shownOn)
        assertEquals(1, TrackedCodec.live.get())

        sink.setLaneVisionSurface(null)
        frame(MAIN_SCREEN_TYPE)
        assertTrue(fanout.closed)
        assertFalse(sink.hasActiveOutputSurface(MAIN_SCREEN_TYPE))
        assertEquals(0, TrackedCodec.live.get())
    }

    private fun start() {
        sink.onVideoConfig(MAP, avcC)
        frame()
    }

    private fun frame(type: Int = MAP) {
        sink.onVideoFrame(type, idr)
        assertTrue(sink.beginSurfaceDetach(Surface(SurfaceTexture(0)).also { surfaces += it }).await())
    }

    private fun surface() = Surface(SurfaceTexture(0)).also { surfaces += it }

    @Test fun reapplyingLaneSamplingRestoresADroppedTargetWithoutReplacingTheDecoder() {
        val lane = surface()
        sink.setLaneVisionSurface(lane)
        sink.onVideoConfig(MAIN_SCREEN_TYPE, avcC)
        frame(MAIN_SCREEN_TYPE)
        val fanout = fanouts.single()
        val decoderOutput = TrackedCodec.outputs.single()
        sink.setLaneVisionSurface(lane)
        frame(MAIN_SCREEN_TYPE)
        assertSame(lane, fanout.mirrors[LANE_VISION_MIRROR])
        fanout.mirrors.remove(LANE_VISION_MIRROR)
        sink.setLaneVisionSurface(lane)
        frame(MAIN_SCREEN_TYPE)
        assertSame(lane, fanout.mirrors[LANE_VISION_MIRROR])
        assertSame(fanout, fanouts.single())
        assertSame(decoderOutput, TrackedCodec.outputs.single())
        assertEquals(1, TrackedCodec.live.get())
        sink.setLaneVisionSurface(null)
        frame(MAIN_SCREEN_TYPE)
        assertTrue(fanout.closed)
    }

    private class FakeFanout(override val input: Surface) : VideoFanout {
        @Volatile var shownOn: Surface? = null
        val mirrors = LinkedHashMap<String, Surface>()
        @Volatile var closed = false
        override fun setPrimary(surface: Surface?) { check(!closed); shownOn = surface }
        override fun setMirror(key: String, surface: Surface?) {
            check(!closed)
            if (surface == null) mirrors.remove(key) else mirrors[key] = surface
        }
        override fun close() { shownOn = null; closed = true }
    }

    @Implements(MediaCodec::class)
    class TrackedCodec : ShadowMediaCodec() {
        private var released = false
        @Implementation protected fun native_setup(name: String, nameIsType: Boolean, encoder: Boolean) {
            live.incrementAndGet()
        }
        @Implementation protected fun native_setSurface(surface: Surface) { lastOutputSurface = surface }
        @Implementation override fun native_configure(
            keys: Array<String>?, values: Array<Any>?, surface: Surface?, crypto: MediaCrypto?, flags: Int,
        ) {
            lastOutputSurface = surface
            super.native_configure(keys, values, surface, crypto, flags)
        }
        @Implementation protected fun native_release() {
            if (!released) { released = true; live.decrementAndGet() }
        }
        companion object {
            val outputs = CopyOnWriteArrayList<Surface?>()
            val live = java.util.concurrent.atomic.AtomicInteger()
            @Volatile var lastOutputSurface: Surface? = null
        }
    }

    private companion object {
        const val MAP = 111
    }
}

class FanoutStatsTest {
    private val second = 1_000_000_000L

    @Test fun oneLinePerWindowWithRateDrawTimeAndCpuShare() {
        val stats = FanoutStats(intervalNanos = 10 * second)
        var line: String? = null
        for (k in 0..300) {
            val wall = if (k == 300) 8_000_000L else 2_000_000L
            line = stats.onFrame(k * second / 30 + wall, wall, 1_000_000L, targets = 3) ?: line
        }
        assertEquals("video fanout windowS=10 frames=301 fps=30.1 drawAvgMs=2.0 drawMaxMs=8.0 cpu=3.0% targets=3 dropped=0", line)
    }

    @Test fun nothingBeforeTheWindowEndsAndTheRestAtClose() {
        val stats = FanoutStats(intervalNanos = 300 * second)
        assertNull(stats.onFrame(second, 1_000_000L, -1, targets = 2))
        stats.onTargetDropped()
        assertEquals("video fanout windowS=1 frames=1 fps=1.0 drawAvgMs=1.0 drawMaxMs=1.0 cpu=unknown targets=1 dropped=1",
            stats.flush(2 * second - 1_000_000L, targets = 1))
        assertNull("an empty window writes nothing", stats.flush(3 * second, targets = 1))
    }
}
