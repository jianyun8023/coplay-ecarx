// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import run.jianyun.coplay.setup.SetupGuide

internal class SetupState {
    var setupStep = SetupGuide.STEP_CONNECTION
    var setupFromSettings = false
    var connectionSettingsReturnCategory: SettingsCategory? = null
}
