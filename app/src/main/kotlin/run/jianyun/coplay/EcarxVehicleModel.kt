// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

internal enum class EcarxVehicleModel {
    LYNK_CO_01, LYNK_CO_05, UNKNOWN;

    companion object {
        /** ECARX configuration word 1. The 01 and 05 can have identical Android build identifiers. */
        fun read(): EcarxVehicleModel {
            val value = runCatching {
                Class.forName("android.os.SystemProperties")
                    .getMethod("get", String::class.java)
                    .invoke(null, "persist.device.car.config.01.cache")
            }.getOrNull()
            return when (value) {
                "128" -> LYNK_CO_01
                "133" -> LYNK_CO_05
                else -> UNKNOWN
            }
        }
    }
}
