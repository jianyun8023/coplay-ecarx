package run.jianyun.coplay.airplay

object CarPlayDisplayScale {
    const val MIN_PERCENT = 30
    const val MAX_PERCENT = 160

    fun applyPercent(display: AirPlayDisplayConfig, percent: Int): AirPlayDisplayConfig {
        val value = percent.coerceIn(MIN_PERCENT, MAX_PERCENT)
        fun scale(pixels: Int): Int {
            require(pixels > 0) { "pixels must be positive" }
            val scaled = ((pixels.toLong() * value + 50L) / 100L).toInt().coerceAtLeast(1)
            return if (scaled % 2 == 0) scaled else scaled + 1
        }
        return display.copy(widthPixels = scale(display.widthPixels), heightPixels = scale(display.heightPixels))
    }
}
