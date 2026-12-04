package run.jianyun.coplay.hud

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
) {
    enum class State {
        WAITING_SAMPLE, SEARCHING, CONFIRMING, CONFIRMED, HOLDING, EXPIRED, STALLED,
        WAITING_SESSION, WAITING_ROUTE, UNSUPPORTED_SOURCE, WAITING_VIDEO, CAPTURE_UNAVAILABLE,
    }
    enum class Reason {
        NONE, FRAME_UNAVAILABLE, NO_STRIP, REJECTED, UNSUPPORTED_LANE, CANDIDATE_CHANGED,
        IMAGE_READER, INVALID_TIMESTAMP,
    }
}
