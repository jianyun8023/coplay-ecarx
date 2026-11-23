package run.jianyun.coplay.ui.components

import android.content.Context
import kotlin.math.roundToInt

/**
 * Automotive UI rhythm and geometry tokens shared across Home, Settings, and QuickControlSheet.
 * All values are logical dp so head-unit scaling (100%–150%) remains proportional.
 */
internal object CoPlayUiTokens {
    const val CARD_RADIUS_DP = 20
    const val CONTROL_RADIUS_DP = 14
    const val SEGMENT_TRACK_RADIUS_DP = 14
    const val CHIP_RADIUS_DP = 999
    const val PILL_RADIUS_DP = 999
    const val SHEET_RADIUS_DP = 22

    const val CARD_PADDING_H_DP = 24
    const val CARD_PADDING_V_DP = 20
    const val ROW_MIN_HEIGHT_DP = 54
    const val SEGMENT_HEIGHT_DP = 46
    const val SEGMENT_TRACK_PAD_DP = 4
    const val SECTION_GAP_DP = 16
    const val CONTROL_GAP_DP = 12
    const val COMPACT_GAP_DP = 8

    const val SETTINGS_MAX_CONTENT_WIDTH_DP = 1360
    const val SETTINGS_ROW_MIN_HEIGHT_DP = 88
    const val SETTINGS_CHOICE_TEXT_MIN_WIDTH_DP = 208
    const val SETTINGS_RAIL_WIDTH_DP = 280

    // Driver-facing quick controls and settings. These don't resize legacy screens in Phase 1.
    const val AUTOMOTIVE_CONTROL_RADIUS_DP = 16
    const val AUTOMOTIVE_CARD_RADIUS_DP = 24
    const val HOME_TILE_RADIUS_DP = 17
    const val HOME_HERO_RADIUS_DP = 24
    const val HOME_QUICK_ACTIONS_HEIGHT_DP = 64
    const val HOME_VEHICLE_CARD_HEIGHT_DP = 196
    const val AUTOMOTIVE_OVERLAY_RADIUS_DP = 28
    const val AUTOMOTIVE_INSET_DP = 24
    const val AUTOMOTIVE_GAP_DP = 16
    const val PAGE_EDGE_DP = 40
    const val HIT_TARGET_DP = 64
    const val INLINE_ICON_DP = 28
    const val ACTION_ICON_DP = 36
    const val QUICK_MAX_WIDTH_DP = 1400
    const val QUICK_TILE_MIN_HEIGHT_DP = 144
    const val QUICK_WIDE_WINDOW_DP = 840
    const val QUICK_TALL_WINDOW_DP = 560
    const val QUICK_THREE_COLUMNS_DP = 870
    const val QUICK_TWO_COLUMNS_DP = 480

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).roundToInt()

    fun dpf(context: Context, value: Float): Float =
        value * context.resources.displayMetrics.density
}
