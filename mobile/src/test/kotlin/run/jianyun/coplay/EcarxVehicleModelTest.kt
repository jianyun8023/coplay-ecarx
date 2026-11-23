// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemProperties

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class EcarxVehicleModelTest {
    @Test fun resolvesOnlyRecordedConfigurationWordsOnSharedFirmware() {
        ShadowSystemProperties.override("ro.product.name", "dcy11_a1")
        val key = "persist.device.car.config.01.cache"
        assertEquals(EcarxVehicleModel.UNKNOWN, EcarxVehicleModel.read())
        ShadowSystemProperties.override(key, "128")
        assertEquals(EcarxVehicleModel.LYNK_CO_01, EcarxVehicleModel.read())
        ShadowSystemProperties.override(key, "133")
        assertEquals(EcarxVehicleModel.LYNK_CO_05, EcarxVehicleModel.read())
        for (unrecognized in listOf("", "129", "DCY11", "领克05")) {
            ShadowSystemProperties.override(key, unrecognized)
            assertEquals(EcarxVehicleModel.UNKNOWN, EcarxVehicleModel.read())
        }
    }
}
