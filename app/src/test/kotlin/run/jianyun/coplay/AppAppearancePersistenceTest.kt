package run.jianyun.coplay

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class AppAppearancePersistenceTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences("coplay_settings", Context.MODE_PRIVATE)

    @Before fun clearPreferences() = prefs.edit().clear().apply()

    @Test fun freshInstallAndUnknownValuesDefaultToDark() {
        assertEquals(AppAppearance.DARK, AirPlayPersistence.loadAppAppearance(context))
        prefs.edit().putString("app_appearance", "future-value").apply()
        assertEquals(AppAppearance.DARK, AirPlayPersistence.loadAppAppearance(context))
    }

    @Test fun allAppearancesRoundTripWithoutChangingOtherPreferences() {
        AirPlayPersistence.saveFps(context, 60)
        for (appearance in AppAppearance.entries) {
            AirPlayPersistence.saveAppAppearance(context, appearance)
            val storedKey = when (appearance) {
                AppAppearance.DARK -> "dark"
                AppAppearance.LIGHT -> "light"
                AppAppearance.AUTO -> "auto"
            }
            assertEquals(storedKey, prefs.getString("app_appearance", null))
            assertEquals(appearance, AirPlayPersistence.loadAppAppearance(context))
            assertEquals(60, AirPlayPersistence.loadFps(context))
        }
    }
}
