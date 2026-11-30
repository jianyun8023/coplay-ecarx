package run.jianyun.coplay.hud
import org.junit.Assert.assertFalse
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
            val plan = publication.lanePlan(false, null, true, true, 0, true)
            assertFalse(plan.clear)
            assertTrue(plan.publish == null)
        }
    }
}
