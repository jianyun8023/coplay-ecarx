package run.jianyun.coplay

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 33], manifest = Config.NONE)
class AirPlayPersistenceBrandDefaultsTest {
    private val preferences
        get() = RuntimeEnvironment.getApplication()
            .getSharedPreferences("coplay_settings", Context.MODE_PRIVATE)

    @Test
    fun missingAndBlankValuesUseLynkCoBranding() {
        val context = RuntimeEnvironment.getApplication()
        preferences.edit().clear().commit()

        assertEquals("Lynk&Co", AirPlayPersistence.loadManufacturer(context))
        assertEquals("Lynk&Co", AirPlayPersistence.loadModel(context))
        assertEquals("Lynk&Co", AirPlayPersistence.loadOemLabel(context))

        // Blank entries represent missing values.
        preferences.edit()
            .putString("manufacturer", "")
            .putString("model", "")
            .putString("oem_label", "")
            .commit()

        assertEquals("Lynk&Co", AirPlayPersistence.loadManufacturer(context))
        assertEquals("Lynk&Co", AirPlayPersistence.loadModel(context))
        assertEquals("Lynk&Co", AirPlayPersistence.loadOemLabel(context))
    }

    @Test
    fun explicitCustomIdentityValuesArePreserved() {
        val context = RuntimeEnvironment.getApplication()
        preferences.edit()
            .putString("manufacturer", "Toyota")
            .putString("model", "Head Unit X")
            .putString("oem_label", "CoPlay")
            .commit()

        assertEquals("Toyota", AirPlayPersistence.loadManufacturer(context))
        assertEquals("Head Unit X", AirPlayPersistence.loadModel(context))
        assertEquals("CoPlay", AirPlayPersistence.loadOemLabel(context))
    }
}
