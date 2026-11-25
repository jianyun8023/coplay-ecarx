@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package run.jianyun.coplay.hud

internal object KotlinDayNightMapping {
    fun fromAdaptapiDayNight(value: Int): Boolean? =
        when (value) {
            1 -> false
            2 -> true
            else -> null
        }

    fun fromAmapState(state: Int): Boolean? =
        when (state) {
            30 -> false
            32 -> true
            else -> null
        }

    fun fromTwilightProperty(value: Int): Boolean? =
        when (value) {
            1 -> false
            0 -> true
            else -> null
        }

}
