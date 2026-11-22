// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay.ui.home

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import run.jianyun.coplay.ui.components.CockpitAmbientGlowView
import run.jianyun.coplay.ui.components.CockpitHeroMedallionView
import run.jianyun.coplay.glance.CarPlayGlance
import run.jianyun.coplay.CarPlayMediaSession

/**
 * View references owned by the Home page. Extracted from CoPlayActivity (C2 refactor) so the Home
 * page's mutable view state has a single explicit owner instead of 15 loose Activity fields.
 */
internal class HomeViewState {
    var homeCardTitle: TextView? = null
    var homeConnectionHint: TextView? = null
    var homeConnectedHint: TextView? = null
    var homeLastProblem: TextView? = null
    var homeStatusDot: View? = null
    var homeStatusBadgeText: TextView? = null
    var homeStatusBadge: LinearLayout? = null
    var homeHeroMedallion: CockpitHeroMedallionView? = null
    var homeHeroAmbientGlow: CockpitAmbientGlowView? = null
    var homeHeaderLiveDot: View? = null
    var homeHeaderLiveSummary: TextView? = null
    var homeDeviceValue: TextView? = null
    var homeLinkValue: TextView? = null
    var homeNavigationCard: HomeNavigationCard? = null
    var homeMusicCard: HomeMusicCard? = null
    var lastHomeGlance: CarPlayGlance.Snapshot? = null
    var lastHomeMedia: CarPlayMediaSession.NowPlayingUiSnapshot? = null
}
