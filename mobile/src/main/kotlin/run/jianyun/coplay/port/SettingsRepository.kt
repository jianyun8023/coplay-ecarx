// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.port

import android.content.Context
import run.jianyun.coplay.CarPlayNightMode

/**
 * Port: read/write CoPlay user settings, decoupled from the concrete storage implementation
 * (currently [run.jianyun.coplay.AirPlayPersistence]). Consumers depend on this narrow interface so
 * the persistence backend can be swapped and tests can substitute a fake.
 *
 * Part of the C2 refactor (P1): start of the Port/Adapter boundary.
 */
internal interface SettingsRepository {
    fun loadCarPlayNightMode(context: Context): CarPlayNightMode
    fun saveCarPlayNightMode(context: Context, mode: CarPlayNightMode)
    fun loadLocationReportingEnabled(context: Context): Boolean
    fun saveLocationReportingEnabled(context: Context, enabled: Boolean)
    fun loadHomeVehicleMetrics(context: Context): String?
    fun saveHomeVehicleMetrics(context: Context, encoded: String)
}
