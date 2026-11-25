package run.jianyun.coplay

internal object GeelyWheelKeyCodes {
    const val KEY_PLAY_PAUSE = 200085
    const val KEY_NEXT = 200087
    const val KEY_PREVIOUS = 200088
    const val KEY_VOICE_ASSIST = 200231

    val ALL = intArrayOf(KEY_PLAY_PAUSE, KEY_NEXT, KEY_PREVIOUS, KEY_VOICE_ASSIST)
    val SIRI_ONLY = intArrayOf(KEY_VOICE_ASSIST)

    fun registeredCodes(bluetoothAudio: Boolean, ecarxMedia: Boolean): IntArray =
        if (bluetoothAudio || !ecarxMedia) SIRI_ONLY else ALL
}
