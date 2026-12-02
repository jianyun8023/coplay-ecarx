package run.jianyun.coplay.hud
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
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
}
