package run.jianyun.coplay.hud

class LaneVisionPreview(
    val width: Int,
    val height: Int,
    val pixels: IntArray,
    val lanes: List<Lane>,
) {
    data class Lane(val iconId: Int, val directions: Int, val highlighted: Int, val recommended: Boolean)
}
