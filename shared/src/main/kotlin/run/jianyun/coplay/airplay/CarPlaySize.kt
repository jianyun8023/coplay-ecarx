package run.jianyun.coplay.airplay

/**
 * The CarPlay size presets. iOS keeps controls at a fixed physical size, so the size
 * is expressed as the physical screen width reported to the iPhone: a wider screen gets smaller controls.
 * The CarPlay menu can set any other length in its own range.
 */
enum class CarPlaySize(val label: String, val widthMillimeters: Int) {
    LARGE("Large", 250),
    MEDIUM("Medium", 300),
    SMALL("Small", 350);

    companion object {
        val DEFAULT = MEDIUM

        fun exact(millimeters: Int): CarPlaySize? = entries.firstOrNull { it.widthMillimeters == millimeters }
    }
}
