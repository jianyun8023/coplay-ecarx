// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay

import run.jianyun.coplay.setup.SetupGuide

/** Setup-guide + settings-return navigation state, owned away from CoPlayActivity (C2 refactor). */
internal class SetupState {
    var connectionSettingsReturnCategory: SettingsCategory? = null
    var setupStep = SetupGuide.STEP_CONNECTION
    var setupFromSettings = false
}
