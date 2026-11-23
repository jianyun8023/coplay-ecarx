// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay

import run.jianyun.coplay.setup.SetupGuide

/**
 * Pure back-navigation policy extracted from CoPlayActivity.navigateBack (C2 coordinator seam):
 * decides where Back goes from the current page, leaving side effects to the caller.
 */
internal object CoPlayBackPolicy {
    internal sealed interface Decision {
        data object CloseSearch : Decision
        data class CloseBackup(val category: SettingsCategory) : Decision
        data object SetupPrevious : Decision
        data object CloseSetup : Decision
        data class ReturnFromConnection(val category: SettingsCategory) : Decision
        data object Home : Decision
    }

    fun decide(
        page: String,
        searchExpanded: Boolean,
        setupStep: Int,
        connectionReturnCategory: SettingsCategory?,
        backupOpenedFrom: SettingsCategory,
    ): Decision {
        // Back closes an open search first, like a system search bar.
        if (page == "settings" && searchExpanded) return Decision.CloseSearch
        return when {
            page == "backup" -> Decision.CloseBackup(backupOpenedFrom)
            page == "setup" && setupStep > SetupGuide.STEP_CONNECTION -> Decision.SetupPrevious
            page == "setup" -> Decision.CloseSetup
            page == "connection" && connectionReturnCategory != null -> Decision.ReturnFromConnection(connectionReturnCategory)
            else -> Decision.Home
        }
    }
}
