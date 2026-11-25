// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import run.jianyun.coplay.setup.SetupGuide

internal object CoPlayBackPolicy {
    sealed interface Decision {
        data object Home : Decision
        data object CloseSearch : Decision
        data class CloseBackup(val category: SettingsCategory) : Decision
        data object SetupPrevious : Decision
        data object CloseSetup : Decision
        data class ReturnFromConnection(val category: SettingsCategory) : Decision
    }

    fun decide(
        page: String,
        searchExpanded: Boolean,
        setupStep: Int,
        connectionReturnCategory: SettingsCategory?,
        backupOpenedFrom: SettingsCategory,
    ): Decision = when (page) {
        "settings" -> if (searchExpanded) Decision.CloseSearch else Decision.Home
        "backup" -> Decision.CloseBackup(backupOpenedFrom)
        "setup" -> if (setupStep > SetupGuide.STEP_CONNECTION) Decision.SetupPrevious else Decision.CloseSetup
        "connection" -> connectionReturnCategory?.let { Decision.ReturnFromConnection(it) } ?: Decision.Home
        else -> Decision.Home
    }
}
