package run.jianyun.coplay.airplay

object CarPlayClusterDisplay {
    const val MAP_URL = "maps:/car/instrumentcluster/map"

    /**
     * What the dashboard shows: one of the cluster contents the iPhone lists in `altScreenURLs`.
     * On the tested car the iPhone glass turn card needed 0–5 kbit/s against 0.3–4 Mbit/s for the map.
     * MAP_WITH_CUSTOM_CARD asks for the map stream so CoPlay can draw a movable card on top.
     */
    enum class Content(val url: String) {
        MAP(MAP_URL),
        TURN_CARD("maps:/car/instrumentcluster/instructioncard"),
        INSTRUMENTS("maps:/car/instrumentcluster"),
        MAP_WITH_CUSTOM_CARD(MAP_URL),
    }

    fun usesCustomTurnCard(content: Content): Boolean = content == Content.MAP_WITH_CUSTOM_CARD

    fun usesOfficialTurnCard(content: Content): Boolean =
        content == Content.TURN_CARD || content == Content.INSTRUMENTS

    val SAFE_AREA_PERCENT = AirPlayInsets(top = 16, bottom = 25, left = 35, right = 36)

    val ECARX_AMAP_RECT = SafeAreaRect(682, 274, 1238, 620)
    val ECARX_STANDARD_INSETS = AirPlayInsets(top = 273, bottom = 100, left = 494, right = 494)
    val ECARX_STANDARD_RECT = ECARX_STANDARD_INSETS.run {
        SafeAreaRect(left, top, 1920 - right, 720 - bottom)
    }

    val VIRTUAL_SAFE_AREA_PERCENT = AirPlayInsets(top = 8, bottom = 8, left = 8, right = 8)

    const val MARKER_STEP_PERCENT = 10
    val horizontalSteps = -4..4
    val verticalSteps = -3..3

    val markerXPercents = (5..95 step 1).toList()
    val markerYPercents = (5..95 step 1).toList()

    fun markerPercent(
        horizontalStep: Int,
        verticalStep: Int,
        area: AirPlayInsets = SAFE_AREA_PERCENT,
    ): Pair<Double, Double> {
        val x = (area.left + 100 - area.right) / 2.0 + horizontalStep.coerceIn(horizontalSteps) * MARKER_STEP_PERCENT
        val y = (area.top + 100 - area.bottom) / 2.0 + verticalStep.coerceIn(verticalSteps) * MARKER_STEP_PERCENT
        return x.coerceIn(MARKER_MARGIN, 100 - MARKER_MARGIN) to y.coerceIn(MARKER_MARGIN, 100 - MARKER_MARGIN)
    }

    private const val MARKER_MARGIN = 5.0

    const val STREAM_SCALE_PERCENT = 83
    val scalePresets = listOf(100, STREAM_SCALE_PERCENT, 67, 125)

    private const val WIDTH_PHYSICAL_MM = 292
    private const val FPS = 30

    fun config(
        widthPixels: Int,
        heightPixels: Int,
        scalePercent: Int = STREAM_SCALE_PERCENT,
        horizontalStep: Int = 0,
        verticalStep: Int = 0,
        content: Content = Content.MAP,
        markerXPercent: Int? = null,
        markerYPercent: Int? = null,
        baseSafeArea: AirPlayInsets = SAFE_AREA_PERCENT,
    ): AirPlayDisplayConfig {
        val scale = scalePercent.coerceIn(25, 150)
        val height = roundTo8(heightPixels * scale / 100.0)
        val width = roundTo8(height * widthPixels.toDouble() / heightPixels)
        return AirPlayDisplayConfig(
            widthPixels = width,
            heightPixels = height,
            widthPhysicalMm = WIDTH_PHYSICAL_MM,
            heightPhysicalMm = Math.round(WIDTH_PHYSICAL_MM * height.toDouble() / width).toInt(),
            fps = FPS,
            primaryInputDevice = 0,
            features = 0,
            initialUrl = content.url,
            safeArea = safeArea(width, height, horizontalStep, verticalStep, markerXPercent, markerYPercent, baseSafeArea),
            safeAreaDrawOutside = true,
        )
    }

    private fun safeArea(
        width: Int,
        height: Int,
        horizontalStep: Int,
        verticalStep: Int,
        markerXPercent: Int? = null,
        markerYPercent: Int? = null,
        baseSafeArea: AirPlayInsets = SAFE_AREA_PERCENT,
    ): AirPlayInsets {
        val area = baseSafeArea
        val (x, y) = if (markerXPercent != null && markerYPercent != null) {
            markerXPercent.coerceIn(5, 95).toDouble() to markerYPercent.coerceIn(5, 95).toDouble()
        } else {
            markerPercent(horizontalStep, verticalStep, area)
        }
        val halfWidth = minOf((100 - area.left - area.right) / 2.0, x, 100 - x)
        val halfHeight = minOf((100 - area.top - area.bottom) / 2.0, y, 100 - y)
        return AirPlayInsets(
            top = (height * (y - halfHeight) / 100).toInt(),
            bottom = (height * (100 - y - halfHeight) / 100).toInt(),
            left = (width * (x - halfWidth) / 100).toInt(),
            right = (width * (100 - x - halfWidth) / 100).toInt(),
        )
    }

    private fun roundTo8(value: Double): Int = (Math.round(value / 8) * 8).toInt().coerceAtLeast(8)
}
