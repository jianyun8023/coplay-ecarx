package run.jianyun.coplay.hud

import run.jianyun.coplay.airplay.NativeMedia
import run.jianyun.coplay.iap2.message.LaneGuidanceLane

internal object EcarxLaneIcon {
    init { NativeMedia.requireAvailable() }
    fun forLane(lane: LaneGuidanceLane): Int? =
        NativeLaneIcon.forLane(
            lane.status, lane.angles.toIntArray(), lane.highlightAngle ?: 0, lane.highlightAngle != null,
        ).takeIf { it >= 0 }
}

internal object NativeLaneIcon {
    @JvmStatic external fun forLane(status: Int, angles: IntArray, highlightAngle: Int, hasHighlight: Boolean): Int
}
