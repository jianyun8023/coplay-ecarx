// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay

import android.widget.EditText
import android.widget.PopupWindow
import kotlinx.coroutines.Job

/**
 * Settings-page search/scroll view state. Extracted from CoPlayActivity (C2 refactor) so the search
 * widget, its popup/index and in-flight jobs have a single explicit owner.
 */
internal class SettingsViewState {
    var settingsSearchBox: EditText? = null
    var settingsSearchPopup: PopupWindow? = null
    var settingsSearchIndex: List<SettingsSearchResult>? = null
    var settingsSearchQuery = ""
    var settingsSearchExpanded = false
    var settingsSearchJob: Job? = null
    var searchIndexJobs: MutableList<Job>? = null
    val settingsQueryJobs = mutableListOf<Job>()
    var settingsSearchRestoreFocus = false
}
