// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.port

import run.jianyun.coplay.CarPlayMediaSession
import run.jianyun.coplay.glance.CarPlayGlance
import run.jianyun.coplay.iap2.message.LaneGuidanceLane

/**
 * Port: observe the live CarPlay session (glance, lane guidance, now-playing) without binding
 * consumers to the concrete static [CarPlayGlance] / [CarPlayMediaSession] singletons.
 * Part of the C2 refactor (P1).
 */
internal interface CarPlaySessionGateway {
    fun addGlanceListener(listener: (CarPlayGlance.Snapshot) -> Unit)
    fun removeGlanceListener(listener: (CarPlayGlance.Snapshot) -> Unit)
    fun addLaneListener(listener: (List<LaneGuidanceLane>) -> Unit)
    fun removeLaneListener(listener: (List<LaneGuidanceLane>) -> Unit)
    fun addMediaListener(listener: (CarPlayMediaSession.NowPlayingUiSnapshot) -> Unit)
    fun removeMediaListener(listener: (CarPlayMediaSession.NowPlayingUiSnapshot) -> Unit)
    fun glanceSnapshot(): CarPlayGlance.Snapshot
    fun currentLanes(): List<LaneGuidanceLane>
    fun mediaSnapshot(): CarPlayMediaSession.NowPlayingUiSnapshot
}
