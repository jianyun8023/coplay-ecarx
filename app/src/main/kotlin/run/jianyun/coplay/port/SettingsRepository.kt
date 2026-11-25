// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.port

import android.content.Context
import run.jianyun.coplay.CarPlayNightMode

internal interface SettingsRepository {
    fun loadCarPlayNightMode(context: Context): CarPlayNightMode
    fun saveCarPlayNightMode(context: Context, mode: CarPlayNightMode)
    fun loadLocationReportingEnabled(context: Context): Boolean
    fun saveLocationReportingEnabled(context: Context, enabled: Boolean)
    fun loadHomeVehicleMetrics(context: Context): String?
    fun saveHomeVehicleMetrics(context: Context, encoded: String)
}
