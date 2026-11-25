package run.jianyun.coplay

import kotlin.math.abs
import kotlin.math.roundToInt

internal object LauncherBubbleLayout {

    val sizePercents: List<Int> = listOf(8, 10, 12, 16)
    const val DEFAULT_SIZE_PERCENT = 10

    const val MARGIN_DP = 24

    const val DRAG_SLOP_DP = 6

    const val DEFAULT_ICON_RATIO = 1.75f
    private const val MIN_HEIGHT_DP = 36
    private const val DEFAULT_Y_SHARE = 0.45f

    data class Box(val width: Int, val height: Int, val x: Int, val y: Int) {
        val bottom: Int get() = y + height
    }

    fun snapSizePercent(percent: Int): Int =
        sizePercents.minByOrNull { abs(it - percent) } ?: DEFAULT_SIZE_PERCENT

    fun initialBox(
        screenWidthPx: Int,
        screenHeightPx: Int,
        sizePercent: Int,
        iconRatio: Float,
        density: Float,
    ): Box {
        val height = (screenHeightPx * sizePercent / 100).coerceAtLeast((MIN_HEIGHT_DP * density).roundToInt())
        val width = (height * iconRatio).roundToInt().coerceAtLeast(1)
        val margin = (MARGIN_DP * density).roundToInt()
        return clamp(
            Box(width, height, (screenWidthPx - width - margin).coerceAtLeast(0), (screenHeightPx * DEFAULT_Y_SHARE).roundToInt()),
            screenWidthPx,
            screenHeightPx,
        )
    }

    fun clamp(box: Box, screenWidthPx: Int, screenHeightPx: Int): Box = box.copy(
        x = box.x.coerceIn(0, (screenWidthPx - box.width).coerceAtLeast(0)),
        y = box.y.coerceIn(0, (screenHeightPx - box.height).coerceAtLeast(0)),
    )

    fun drag(origin: Box, dx: Int, dy: Int, screenWidthPx: Int, screenHeightPx: Int): Box =
        clamp(origin.copy(x = origin.x + dx, y = origin.y + dy), screenWidthPx, screenHeightPx)

    fun area(screenWidthPx: Int, screenHeightPx: Int, left: Int, top: Int, right: Int, bottom: Int): Pair<Int, Int> =
        (screenWidthPx - left - right).coerceAtLeast(1) to (screenHeightPx - top - bottom).coerceAtLeast(1)

    fun labelBox(bubble: Box, labelWidthPx: Int, labelHeightPx: Int, gapPx: Int, screenWidthPx: Int): Box = Box(
        width = labelWidthPx,
        height = labelHeightPx,
        x = (bubble.x + (bubble.width - labelWidthPx) / 2).coerceIn(0, (screenWidthPx - labelWidthPx).coerceAtLeast(0)),
        y = (bubble.y - labelHeightPx - gapPx).takeIf { it >= 0 } ?: bubble.bottom + gapPx,
    )

    fun isDrag(dx: Int, dy: Int, slopPx: Int): Boolean = abs(dx) > slopPx || abs(dy) > slopPx
}
