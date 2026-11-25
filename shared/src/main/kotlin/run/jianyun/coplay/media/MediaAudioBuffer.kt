package run.jianyun.coplay.media

object MediaAudioBuffer {
    const val DEFAULT_MILLIS = 300
    const val MOST_STABLE_MILLIS = 1000
    val wirelessPresets = listOf(DEFAULT_MILLIS, 500, MOST_STABLE_MILLIS)
    val wiredPresets = listOf(50, 100, 150, 200) + (DEFAULT_MILLIS..MOST_STABLE_MILLIS step 100)
    val presets = (wiredPresets + wirelessPresets).distinct().sorted()

    fun sanitize(millis: Int): Int = NativeAudioScheduler.sanitizeDelay(millis, 0)
    fun sanitizeWireless(millis: Int): Int = NativeAudioScheduler.sanitizeDelay(millis, 1)
    fun sanitizeWired(millis: Int): Int = NativeAudioScheduler.sanitizeDelay(millis, 2)

    data class Plan(val trackBufferBytes: Int, val startBytes: Int)

    fun plan(isMedia: Boolean, sampleRate: Int, channels: Int, minBufferBytes: Int, mediaMillis: Int): Plan {
        val plan = NativeAudioScheduler.bufferPlan(isMedia, sampleRate, channels, minBufferBytes, mediaMillis)
        return Plan(plan[0], plan[1])
    }

    fun startBytesFor(plannedStartBytes: Int, actualCapacityBytes: Int, writeChunkBytes: Int): Int =
        NativeAudioScheduler.startBytesFor(plannedStartBytes, actualCapacityBytes, writeChunkBytes)
}
