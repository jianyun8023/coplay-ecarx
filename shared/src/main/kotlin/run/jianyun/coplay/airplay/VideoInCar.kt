package run.jianyun.coplay.airplay

internal enum class VideoPlaybackDelivery { SENT, QUEUED, UNCHANGED }

internal class VideoPlaybackAvailability(private val send: (Boolean) -> Boolean) {
    private val token = NativeAirPlayProtocol.availabilityCreate()

    @Synchronized fun setDesired(allowed: Boolean): VideoPlaybackDelivery = update(0, allowed)
    @Synchronized fun setFeatureEnabled(enabled: Boolean): VideoPlaybackDelivery = update(1, enabled)
    @Synchronized fun setEventReady(ready: Boolean): VideoPlaybackDelivery = update(2, ready)

    private fun update(event: Int, value: Boolean): VideoPlaybackDelivery =
        when (val action = NativeAirPlayProtocol.availability(token, event, value)) {
            -1 -> VideoPlaybackDelivery.QUEUED
            -2 -> VideoPlaybackDelivery.UNCHANGED
            else -> if (send(action != 0)) {
                NativeAirPlayProtocol.availability(token, 3, action != 0)
                VideoPlaybackDelivery.SENT
            } else VideoPlaybackDelivery.QUEUED
        }
}

object VideoInCar {
    const val FEATURE = "videoPlayback"
    const val UI_URL = "videoplayback:"
    const val SETTINGS_CHANNEL_UUID = "BB493F61-A6B8-4769-8D74-80C23A9F71C4"
    val REMOTE_CONTROL_UUIDS = setOf(
        "A6B27562-B43A-4F2D-B75F-82391E250194",
        "E3DC3EA6-E6C3-4B30-847C-B7ACFEBEA654",
    )

    const val ERROR_NETWORK = -17221
    const val ERROR_DECODER = -12911
    const val ERROR_INCOMPATIBLE_ASSET = -12927

    @Volatile var allowed = false

    fun isPlayableUrl(url: String, iphoneLoadsAppSchemes: Boolean = false): Boolean =
        NativeAirPlayProtocol.video(10, listOf(url, iphoneLoadsAppSchemes)) as Boolean

    fun featuresEx(legacyFeatures: Long): String = NativeAirPlayProtocol.video(9, listOf(legacyFeatures)) as String

    fun info(legacyFeatures: Long, allowed: Boolean): Map<String, Any?> = reply(0, legacyFeatures, allowed)

    data class Item(val uuid: Any?, val url: String, val startMillis: Int)

    fun parseItem(message: Map<String, Any?>, iphoneLoadsAppSchemes: Boolean = false): Item? {
        ((message["item"] as? Map<*, *>)?.get("Content-Location") as? String) ?: return null
        val values = NativeAirPlayProtocol.video(1, listOf(message, iphoneLoadsAppSchemes)) as? List<*> ?: return null
        return Item(values[0], values[1] as String, values[2] as Int)
    }

    fun seekMillis(message: Map<String, Any?>): Int? = NativeAirPlayProtocol.video(2, listOf(message)) as Int?

    data class PlayerState(
        val prepared: Boolean,
        val playing: Boolean,
        val positionSeconds: Double,
        val durationSeconds: Double,
        val bufferedSeconds: Double,
    )

    fun playbackInfoResponse(messageId: Any?, itemUuid: Any?, state: PlayerState?): Map<String, Any?> =
        reply(3, messageId, itemUuid, facts(state))

    fun seekResponse(messageId: Any?): Map<String, Any?> = reply(4, messageId)

    fun propertyResponse(messageId: Any?, key: Any?, state: PlayerState?): Map<String, Any?> =
        reply(5, messageId, key, facts(state))

    fun errorNotification(itemUuid: Any?, code: Int): Map<String, Any?> = reply(6, itemUuid, code)

    fun playbackStateNotification(playing: Boolean, itemUuid: Any?): Map<String, Any?> = reply(7, playing, itemUuid)

    fun cmTime(seconds: Double): Map<String, Any?> = reply(8, seconds)

    private fun facts(state: PlayerState?): List<Any>? = state?.let {
        listOf(it.prepared, it.playing, it.positionSeconds, it.durationSeconds, it.bufferedSeconds)
    }

    @Suppress("UNCHECKED_CAST")
    private fun reply(operation: Int, vararg arguments: Any?): Map<String, Any?> =
        NativeAirPlayProtocol.video(operation, arguments.toList()) as Map<String, Any?>
}
