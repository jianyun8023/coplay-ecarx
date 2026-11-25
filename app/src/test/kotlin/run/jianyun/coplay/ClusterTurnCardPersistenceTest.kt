package run.jianyun.coplay

import run.jianyun.coplay.airplay.ClusterTurnCardOverlay
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class ClusterTurnCardPersistenceTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Before fun clearPreferences() {
        context.getSharedPreferences("coplay_settings", 0).edit().clear().apply()
        AirPlayPersistence.overlaySettingsListener = null
    }

    @Test fun overlayDefaultsToRightOfCentre() {
        assertEquals(ClusterTurnCardOverlay.DEFAULT_X_PERCENT, AirPlayPersistence.loadClusterTurnCardOverlayXPercent(context))
        assertEquals(ClusterTurnCardOverlay.DEFAULT_Y_PERCENT, AirPlayPersistence.loadClusterTurnCardOverlayYPercent(context))
        assertEquals(55, AirPlayPersistence.loadClusterTurnCardOverlaySizePercent(context))
    }

    @Test fun overlayOffsetsRoundTrip() {
        AirPlayPersistence.saveClusterTurnCardOverlayXPercent(context, 90)
        AirPlayPersistence.saveClusterTurnCardOverlayYPercent(context, 16)
        AirPlayPersistence.saveClusterTurnCardOverlaySizePercent(context, 35)
        assertEquals(90, AirPlayPersistence.loadClusterTurnCardOverlayXPercent(context))
        assertEquals(16, AirPlayPersistence.loadClusterTurnCardOverlayYPercent(context))
        assertEquals(35, AirPlayPersistence.loadClusterTurnCardOverlaySizePercent(context))
    }

    @Test fun markerPercentagesRoundTripIndependentlyForEachWindow() {
        assertEquals(50, AirPlayPersistence.loadClusterMarkerXPercent(context))
        assertEquals(45, AirPlayPersistence.loadClusterMarkerYPercent(context))
        assertEquals(80, AirPlayPersistence.loadClusterSmallWindowMarkerXPercent(context))
        assertEquals(45, AirPlayPersistence.loadClusterSmallWindowMarkerYPercent(context))
        AirPlayPersistence.saveClusterMarkerXPercent(context, 37)
        AirPlayPersistence.saveClusterMarkerYPercent(context, 28)
        AirPlayPersistence.saveClusterSmallWindowMarkerXPercent(context, 82)
        AirPlayPersistence.saveClusterSmallWindowMarkerYPercent(context, 63)
        assertEquals(37, AirPlayPersistence.loadClusterMarkerXPercent(context))
        assertEquals(28, AirPlayPersistence.loadClusterMarkerYPercent(context))
        assertEquals(82, AirPlayPersistence.loadClusterSmallWindowMarkerXPercent(context))
        assertEquals(63, AirPlayPersistence.loadClusterSmallWindowMarkerYPercent(context))
    }

    @Test fun smallWindowCardDefaultsRightOfCentreUntilTheFullScreenCardWasMoved() {
        assertEquals(80, AirPlayPersistence.loadClusterSmallWindowCardXPercent(context))
        assertEquals(25, AirPlayPersistence.loadClusterSmallWindowCardYPercent(context))
        assertEquals(40, AirPlayPersistence.loadClusterSmallWindowCardSizePercent(context))

        // A full-screen card the driver placed keeps applying in the small window, as before.
        AirPlayPersistence.saveClusterTurnCardOverlayXPercent(context, 60)
        AirPlayPersistence.saveClusterTurnCardOverlayYPercent(context, 40)
        AirPlayPersistence.saveClusterTurnCardOverlaySizePercent(context, 70)
        assertEquals(60, AirPlayPersistence.loadClusterSmallWindowCardXPercent(context))
        assertEquals(40, AirPlayPersistence.loadClusterSmallWindowCardYPercent(context))
        assertEquals(70, AirPlayPersistence.loadClusterSmallWindowCardSizePercent(context))

        AirPlayPersistence.saveClusterSmallWindowCardXPercent(context, 85)
        AirPlayPersistence.saveClusterSmallWindowCardYPercent(context, 20)
        AirPlayPersistence.saveClusterSmallWindowCardSizePercent(context, 35)
        assertEquals(85, AirPlayPersistence.loadClusterSmallWindowCardXPercent(context))
        assertEquals(20, AirPlayPersistence.loadClusterSmallWindowCardYPercent(context))
        assertEquals(35, AirPlayPersistence.loadClusterSmallWindowCardSizePercent(context))
    }

    @Test fun overlaySaveNotifiesTheHostWithoutReconnecting() {
        var noticed = 0
        AirPlayPersistence.overlaySettingsListener = { noticed++ }
        AirPlayPersistence.saveClusterTurnCardOverlayXPercent(context, 20)
        AirPlayPersistence.saveClusterTurnCardOverlayYPercent(context, 50)
        AirPlayPersistence.saveClusterTurnCardOverlaySizePercent(context, 90)
        assertEquals(3, noticed)
    }
}
