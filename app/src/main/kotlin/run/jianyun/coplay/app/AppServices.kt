// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.app

import run.jianyun.coplay.adapter.AirPlaySettingsRepository
import run.jianyun.coplay.adapter.CarPlaySessionAdapter
import run.jianyun.coplay.port.CarPlaySessionGateway
import run.jianyun.coplay.port.SettingsRepository

internal object AppServices {
    @Volatile
    var settings: SettingsRepository = AirPlaySettingsRepository

    @Volatile
    var carPlaySession: CarPlaySessionGateway = CarPlaySessionAdapter
}
