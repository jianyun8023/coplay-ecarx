// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.adapter

import android.content.Context
import run.jianyun.coplay.AirPlayPersistence
import run.jianyun.coplay.CarPlayNightMode
import run.jianyun.coplay.port.SettingsRepository

/** Adapter: [SettingsRepository] implemented by delegating to the existing static [AirPlayPersistence]. */
internal object AirPlaySettingsRepository : SettingsRepository {
    override fun loadCarPlayNightMode(context: Context): CarPlayNightMode =
        AirPlayPersistence.loadCarPlayNightMode(context)

    override fun saveCarPlayNightMode(context: Context, mode: CarPlayNightMode) =
        AirPlayPersistence.saveCarPlayNightMode(context, mode)

    override fun loadLocationReportingEnabled(context: Context): Boolean =
        AirPlayPersistence.loadLocationReportingEnabled(context)

    override fun saveLocationReportingEnabled(context: Context, enabled: Boolean) =
        AirPlayPersistence.saveLocationReportingEnabled(context, enabled)

    override fun loadHomeVehicleMetrics(context: Context): String? =
        AirPlayPersistence.loadHomeVehicleMetrics(context)

    override fun saveHomeVehicleMetrics(context: Context, encoded: String) =
        AirPlayPersistence.saveHomeVehicleMetrics(context, encoded)
}
