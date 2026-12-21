package run.jianyun.coplay.hud
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class HudPublicationTest {
    @Test fun publicationOwner() = HudPublicationContract.nativeSnapshotsRetriesAndCache()

    @Test fun laneFrameExpiresOneSecondAfterCaptureOnTheHostClock() {
        HudPublicationState().use { publication ->
            assertEquals(7_000_000_000L, publication.laneFrameDeadlineNanos(6_000_000_000L))
        }
    }

    @Test fun laneVisionIsOffUntilOptedIn() {
        val app = RuntimeEnvironment.getApplication()
        assertFalse(EcarxOutputSettings.laneVisionFallbackEnabled(app))
        EcarxOutputSettings.setLaneVisionFallbackEnabled(app, true)
        assertTrue(EcarxOutputSettings.laneVisionFallbackEnabled(app))
        EcarxOutputSettings.setLaneVisionFallbackEnabled(app, false)
        assertFalse(EcarxOutputSettings.laneVisionFallbackEnabled(app))
    }

    @Test fun optedInOwnerRejectsAnImageWithoutLanes() {
        HudPublicationState().use { publication ->
            publication.guidanceActive = true
            publication.hudActive = true
            publication.setLaneVisionActive(true)
            repeat(2) { publication.laneImage(System.nanoTime(), "高德地图", 320, 240, ByteArray(320 * 240)) }
            assertTrue(publication.laneVisionGuidance().isEmpty())
            val plan = publication.lanePlan(false, null, true, true, 0, true)
            assertFalse(plan.clear)
            assertTrue(plan.publish == null)
        }
    }

    @Test fun ownedDirectFrameReachesRecognitionAndTruncatedInputIsRejected() {
        HudPublicationState().use { publication ->
            publication.guidanceActive = true
            publication.hudActive = true
            publication.setLaneVisionActive(true)
            val width = 320
            val height = 240
            val rowStride = width * 4 + 8
            val size = (height - 1) * rowStride + width * 4
            val frame = NativeHudPublication.captureLaneFrame(ByteBuffer.allocateDirect(size), width, height, rowStride)
            assertNotEquals(0L, frame)
            try {
                publication.recognizeLaneFrame(System.nanoTime(), "高德地图", frame)
                val plan = publication.lanePlan(false, null, true, true, 0, true)
                assertFalse(plan.clear)
                assertTrue(plan.publish == null)
            } finally {
                NativeHudPublication.releaseLaneFrame(frame)
            }
            assertEquals(0L, NativeHudPublication.captureLaneFrame(ByteBuffer.allocateDirect(size - 1), width, height, rowStride))
        }
    }

    @Test fun onlyAnOptedInCaptureReportsAnUnrecognizedDiagram() {
        HudPublicationState().use { publication ->
            publication.guidanceActive = true
            publication.hudActive = true
            publication.setLaneVisionActive(true)
            publication.setLaneVisionOutputs(false, false)
            val width = 640
            val height = 360
            val stride = width * 4 + 16
            val pixels = ByteBuffer.allocateDirect(stride * height)
            for (y in 0 until height) for (x in 0 until width) {
                val rgba = when {
                    x in 120..131 && y in 79..159 -> 0xfac406ff.toInt()
                    x in 40..215 && y in 48..159 -> 0x78d380ff
                    else -> 0xf4f8ffff.toInt()
                }
                pixels.putInt(y * stride + x * 4, rgba)
            }
            for (collect in listOf(false, true, false)) {
                val frame = NativeHudPublication.captureLaneFrame(pixels, width, height, stride, collect)
                assertNotEquals(0L, frame)
                try {
                    publication.recognizeLaneFrame(System.nanoTime(), "高德地图", frame)
                    val status = publication.laneVisionStatus()
                    assertEquals(if (collect) LaneVisionStatus.JunctionCue.GREEN_ROUTE else LaneVisionStatus.JunctionCue.NONE,
                        status.junctionCue)
                    assertTrue(publication.laneVisionGuidance().isEmpty())
                    assertNull(publication.laneVisionPreview())
                } finally {
                    NativeHudPublication.releaseLaneFrame(frame)
                }
            }
        }
    }

    @Test fun analyzedFrameIsAppliedWithTheSameOutcome() {
        HudPublicationState().use { publication ->
            publication.guidanceActive = true
            publication.hudActive = true
            publication.setLaneVisionActive(true)
            publication.setLaneVisionOutputs(true, true)
            val width = 320
            val height = 240
            val frame = NativeHudPublication.captureLaneFrame(ByteBuffer.allocateDirect(width * height * 4), width, height, width * 4)
            assertNotEquals(0L, frame)
            val analyzer = NativeHudPublication.createLaneAnalyzer()
            assertNotEquals(0L, analyzer)
            try {
                assertEquals(1, NativeHudPublication.analyzeLaneFrame(analyzer, frame, 0))
                assertEquals("an analyzed frame keeps its result", 0, NativeHudPublication.analyzeLaneFrame(analyzer, frame, 0))
                publication.recognizeLaneFrame(System.nanoTime(), "高德地图", frame)
                val status = publication.laneVisionStatus()
                assertEquals(LaneVisionStatus.State.SEARCHING, status.state)
                assertEquals(LaneVisionStatus.Reason.NO_STRIP, status.reason)
            } finally {
                NativeHudPublication.releaseLaneFrame(frame)
            }
            val uncached = NativeHudPublication.captureLaneFrame(ByteBuffer.allocateDirect(width * height * 4), width, height, width * 4)
            try {
                NativeHudPublication.resetLaneAnalyzer(analyzer)
                assertEquals(1, NativeHudPublication.analyzeLaneFrame(0L, uncached, 0))
            } finally {
                NativeHudPublication.releaseLaneFrame(uncached)
                NativeHudPublication.releaseLaneAnalyzer(analyzer)
            }
            assertEquals(0, NativeHudPublication.analyzeLaneFrame(0L, 0L, 0))
            NativeHudPublication.resetLaneAnalyzer(0L)
            NativeHudPublication.releaseLaneAnalyzer(0L)
        }
    }

    @Test fun statusAndNextDeadlineRemainAvailableWithoutARecognizedCrop() {
        HudPublicationState().use { publication ->
            publication.setLaneVisionActive(true)
            publication.setLaneVisionOutputs(true, false)
            assertEquals(LaneVisionStatus.State.WAITING_SAMPLE, publication.laneVisionStatus().state)
            assertNull(publication.laneVisionExpiryDelayNanos())
            publication.laneImage(System.nanoTime(), "AMap", 128, 64, ByteArray(128 * 64))
            val sampled = publication.laneVisionStatus(includePreview = true)
            assertEquals(LaneVisionStatus.State.SEARCHING, sampled.state)
            assertEquals(LaneVisionStatus.Reason.NO_STRIP, sampled.reason)
            assertNull(sampled.preview)
            assertTrue(sampled.frameAgeMs!! >= 0)
            assertTrue(publication.laneVisionExpiryDelayNanos()!! in 1..1_000_000_000L)
            publication.setLaneVisionActive(false)
            assertEquals(LaneVisionStatus.State.WAITING_SAMPLE, publication.laneVisionStatus().state)
            assertNull(publication.laneVisionExpiryDelayNanos())
            publication.setLaneVisionActive(true)
            publication.laneImage(System.nanoTime() - 2_000_000_000L, "AMap", 0, 0, null)
            assertEquals(LaneVisionStatus.State.STALLED, publication.laneVisionStatus().state)
            assertEquals(LaneVisionStatus.Reason.FRAME_UNAVAILABLE, publication.laneVisionStatus().reason)
            assertNull(publication.laneVisionExpiryDelayNanos())
        }
    }
}
