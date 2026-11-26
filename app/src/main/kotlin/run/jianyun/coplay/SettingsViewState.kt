// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.Job

internal class SettingsViewState {
    var rootScroll: ScrollView? = null
    var settingsRailScroll: ScrollView? = null
    var renderedPage: String? = null
    var renderedSettingsCategory: SettingsCategory? = null
    var pendingScrollY: Int? = null
    var pendingRailScrollY: Int? = null
    var pendingRailFocus = false
    var settingsRailSpacing = SettingsLayoutPolicy.RailSpacing(
        SettingsLayoutPolicy.RAIL_ITEM_DP,
        SettingsLayoutPolicy.RAIL_GAP_DP,
    )

    var railStatusDot: View? = null
    var railStatusText: TextView? = null
    var railStatusSubText: TextView? = null
    var railStatusChevron: ImageView? = null
    var railFooterCard: LinearLayout? = null
    var reconnectBar: View? = null
    var readinessCard: LinearLayout? = null
    var renderedReadiness: SettingsReadiness? = null

    var settingsSearchExpanded = false
    var settingsSearchRestoreFocus = false
    var settingsSearchQuery = ""
    var settingsSearchBox: EditText? = null
    var settingsSearchPopup: PopupWindow? = null
    var settingsSearchIndex: List<SettingsSearchResult>? = null
    var settingsSearchJob: Job? = null
    val settingsQueryJobs = mutableListOf<Job>()
    var trackSearchIndexJob: ((Job) -> Unit)? = null
}
