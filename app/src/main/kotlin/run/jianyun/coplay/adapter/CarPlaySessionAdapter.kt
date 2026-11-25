// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.adapter

import run.jianyun.coplay.CarPlayMediaSession
import run.jianyun.coplay.glance.CarPlayGlance
import run.jianyun.coplay.iap2.message.LaneGuidanceLane
import run.jianyun.coplay.port.CarPlaySessionGateway

/** Adapter: [CarPlaySessionGateway] delegating to the existing static session singletons. */
internal object CarPlaySessionAdapter : CarPlaySessionGateway {
    override fun addGlanceListener(listener: (CarPlayGlance.Snapshot) -> Unit) = CarPlayGlance.addListener(listener)
    override fun removeGlanceListener(listener: (CarPlayGlance.Snapshot) -> Unit) = CarPlayGlance.removeListener(listener)
    override fun addLaneListener(listener: (List<LaneGuidanceLane>) -> Unit) = CarPlayGlance.addLaneListener(listener)
    override fun removeLaneListener(listener: (List<LaneGuidanceLane>) -> Unit) = CarPlayGlance.removeLaneListener(listener)
    override fun addMediaListener(listener: (CarPlayMediaSession.NowPlayingUiSnapshot) -> Unit) =
        CarPlayMediaSession.addUiListener(listener)
    override fun removeMediaListener(listener: (CarPlayMediaSession.NowPlayingUiSnapshot) -> Unit) =
        CarPlayMediaSession.removeUiListener(listener)
    override fun glanceSnapshot(): CarPlayGlance.Snapshot = CarPlayGlance.snapshot()
    override fun currentLanes(): List<LaneGuidanceLane> = CarPlayGlance.currentLanes()
    override fun mediaSnapshot(): CarPlayMediaSession.NowPlayingUiSnapshot = CarPlayMediaSession.uiSnapshot()
}
