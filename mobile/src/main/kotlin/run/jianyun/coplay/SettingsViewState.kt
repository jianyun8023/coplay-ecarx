// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay

import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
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

    // Settings shell / rail / readiness / scroll state.
    var railStatusDot: View? = null
    var railStatusText: TextView? = null
    var railStatusSubText: TextView? = null
    var railStatusChevron: ImageView? = null
    var railFooterCard: LinearLayout? = null
    var rootScroll: ScrollView? = null
    var settingsRailScroll: ScrollView? = null
    var settingsRailSpacing: SettingsLayoutPolicy.RailSpacing =
        SettingsLayoutPolicy.RailSpacing(SettingsLayoutPolicy.RAIL_ITEM_DP, SettingsLayoutPolicy.RAIL_GAP_DP)
    var reconnectBar: View? = null
    var readinessCard: LinearLayout? = null
    var renderedReadiness: SettingsReadiness? = null
    var renderedPage: String? = null
    var renderedSettingsCategory: SettingsCategory? = null
    var pendingScrollY: Int? = null
    var pendingRailScrollY: Int? = null
    var pendingRailFocus = false
}
