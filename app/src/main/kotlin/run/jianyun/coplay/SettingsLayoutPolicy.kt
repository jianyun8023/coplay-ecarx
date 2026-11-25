package run.jianyun.coplay

import run.jianyun.coplay.ui.components.CoPlayUiTokens

internal object SettingsLayoutPolicy {
    const val EXPANDED_MIN_WIDTH_DP = 840
    const val EXPANDED_MIN_HEIGHT_DP = 400
    const val OVERVIEW_TWO_COLUMN_MIN_WIDTH_DP = 1000
    const val RAIL_WIDTH_DP = CoPlayUiTokens.SETTINGS_RAIL_WIDTH_DP
    private const val MAX_RAIL_SCALE = 1.5f

    fun isExpanded(widthDp: Int, heightDp: Int, fontScale: Float): Boolean =
        widthDp >= EXPANDED_MIN_WIDTH_DP * fontScale.coerceAtLeast(1f) &&
            heightDp >= EXPANDED_MIN_HEIGHT_DP

    fun overviewHasTwoColumns(widthDp: Int, fontScale: Float): Boolean =
        widthDp >= OVERVIEW_TWO_COLUMN_MIN_WIDTH_DP * fontScale.coerceAtLeast(1f)

    fun railWidthDp(fontScale: Float): Int = (RAIL_WIDTH_DP * fontScale.coerceIn(1f, MAX_RAIL_SCALE)).toInt()

    const val RAIL_ITEM_DP = 72
    const val RAIL_ITEM_MIN_DP = CoPlayUiTokens.HIT_TARGET_DP
    const val RAIL_GAP_DP = CoPlayUiTokens.AUTOMOTIVE_GAP_DP
    const val RAIL_GAP_MIN_DP = CoPlayUiTokens.CONTROL_GAP_DP
    const val RAIL_FRAME_DP = CoPlayUiTokens.AUTOMOTIVE_GAP_DP * 2

    data class RailSpacing(val itemDp: Int, val gapDp: Int)

    fun railSpacing(availableDp: Float, count: Int): RailSpacing {
        val gaps = (count - 1).coerceAtLeast(1)
        if (count * RAIL_ITEM_DP + gaps * RAIL_GAP_DP + RAIL_FRAME_DP <= availableDp) {
            return RailSpacing(RAIL_ITEM_DP, RAIL_GAP_DP)
        }
        val gap = ((availableDp - RAIL_FRAME_DP - count * RAIL_ITEM_DP) / gaps).toInt()
            .coerceIn(RAIL_GAP_MIN_DP, RAIL_GAP_DP)
        val item = ((availableDp - RAIL_FRAME_DP - gaps * gap) / count).toInt()
            .coerceIn(RAIL_ITEM_MIN_DP, RAIL_ITEM_DP)
        return RailSpacing(item, gap)
    }
}
