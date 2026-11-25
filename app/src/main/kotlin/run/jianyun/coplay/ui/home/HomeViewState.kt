// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.ui.home

import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import run.jianyun.coplay.CarPlayMediaSession
import run.jianyun.coplay.glance.CarPlayGlance
import run.jianyun.coplay.iap2.message.LaneGuidanceLane
import run.jianyun.coplay.port.CarPlaySessionGateway

internal class HomeViewState {
    var screen: HomeCockpitScreen? = null
    val isVisible: Boolean get() = screen?.visibleToUser == true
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
    private var lastGlance: CarPlayGlance.Snapshot? = null
    private var lastLanes: List<LaneGuidanceLane>? = null
    private var lastMedia: CarPlayMediaSession.NowPlayingUiSnapshot? = null

    fun refreshLiveCards(session: CarPlaySessionGateway) {
        if (!isVisible) return
        val navigation = homeNavigationCard ?: return
        val music = homeMusicCard ?: return
        val glance = session.glanceSnapshot()
        val lanes = session.currentLanes()
        val media = session.mediaSnapshot()
        if (glance != lastGlance || lanes != lastLanes) navigation.bind(glance, lanes)
        if (media != lastMedia || glance != lastGlance) {
            music.bind(media, glance)
        } else if (media.playing && media.elapsedUpdatedAtMs > 0L) {
            music.refreshProgress(media)
        }
        lastGlance = glance
        lastLanes = lanes
        lastMedia = media
    }
}
