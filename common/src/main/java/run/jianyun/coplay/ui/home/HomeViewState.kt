// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay.ui.home

import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import run.jianyun.coplay.CarPlayMediaSession
import run.jianyun.coplay.glance.CarPlayGlance

/**
 * View references owned by the Home page. Extracted from CoPlayActivity (C2 refactor) so the Home
 * page's mutable view state has a single explicit owner instead of 15 loose Activity fields.
 */
internal class HomeViewState {
    var homeCardTitle: TextView? = null
    var homeConnectionHint: TextView? = null
    var homeConnectedHint: TextView? = null
    var homeLastProblem: TextView? = null
    var homeLastProblemContainer: View? = null
    var homeBannersContainer: LinearLayout? = null
    var homeStatusDot: View? = null
    var homeStatusIcon: ImageView? = null
    var homeStatusBadgeText: TextView? = null
    var homeDeviceValue: TextView? = null
    var homeDeviceSummary: TextView? = null
    var homeLinkValue: TextView? = null
    var homeLinkIcon: ImageView? = null
    var homeNavigationCard: NavigationCard? = null
    var homeMusicCard: MediaCard? = null
    var lastHomeGlance: CarPlayGlance.Snapshot? = null
    var lastHomeMedia: CarPlayMediaSession.NowPlayingUiSnapshot? = null
}
