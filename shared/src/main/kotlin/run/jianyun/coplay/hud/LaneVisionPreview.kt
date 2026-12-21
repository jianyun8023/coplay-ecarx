package run.jianyun.coplay.hud

import run.jianyun.coplay.iap2.message.LaneGuidanceLane

fun interface LaneVisionObserver {
    fun onResult(ticket: Long, sampleNs: Long?, status: LaneVisionStatus, lanes: List<LaneGuidanceLane>)
}

class LaneVisionPreview(
    val width: Int,
    val height: Int,
    val pixels: IntArray,
    val lanes: List<Lane>,
) {
    data class Lane(val iconId: Int, val directions: Int, val highlighted: Int, val recommended: Boolean)
}

data class LaneVisionStatus(
    val state: State,
    val reason: Reason = Reason.NONE,
    val frameAgeMs: Int? = null,
    val matchingFrames: Int = 0,
    val requiredFrames: Int = 2,
    val candidateLanes: Int = 0,
    val confirmedLanes: Int = 0,
    val preview: LaneVisionPreview? = null,
    val junctionCue: JunctionCue = JunctionCue.NONE,
    val maneuver: Maneuver? = null,
) {
    enum class JunctionCue { NONE, DIAGRAM, STREET_PHOTO, DASHBOARD, GREEN_ROUTE, BLUE_ROUTE, COMPACT_CARD, EXPANDED_CARD }
    data class Maneuver(val route: Long, val index: Int, val distanceMeters: Int)

    enum class State {
        WAITING_SAMPLE, SEARCHING, CONFIRMING, CONFIRMED, STALLED,
        WAITING_SESSION, WAITING_ROUTE, UNSUPPORTED_SOURCE, WAITING_VIDEO, CAPTURE_UNAVAILABLE,
    }
    enum class Reason {
        NONE, FRAME_UNAVAILABLE, NO_STRIP, REJECTED, UNSUPPORTED_LANE, CANDIDATE_CHANGED, OCCLUDED,
        IMAGE_READER, INVALID_TIMESTAMP,
    }
}
