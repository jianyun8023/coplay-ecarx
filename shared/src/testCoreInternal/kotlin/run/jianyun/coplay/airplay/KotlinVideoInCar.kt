package run.jianyun.coplay.airplay

import run.jianyun.coplay.compat.Base64Compat
import java.math.BigInteger

/** Whether the latest video availability update was sent now or retained for a later AirPlay stage. */

internal class KotlinVideoPlaybackAvailability(
    private val send: (Boolean) -> Boolean,
) {
    private var desired: Boolean? = null
    private var featureEnabled = false
    private var eventReady = false
    private var lastSent: Boolean? = null

    @Synchronized
    fun setDesired(allowed: Boolean): VideoPlaybackDelivery {
        desired = allowed
        return flush()
    }

    @Synchronized
    fun setFeatureEnabled(enabled: Boolean): VideoPlaybackDelivery {
        if (featureEnabled != enabled) {
            featureEnabled = enabled
            if (!enabled) lastSent = null
        }
        return flush()
    }

    @Synchronized
    fun setEventReady(ready: Boolean): VideoPlaybackDelivery {
        if (eventReady != ready) {
            eventReady = ready
            if (!ready) lastSent = null
        }
        return flush()
    }

    private fun flush(): VideoPlaybackDelivery {
        val next = desired ?: return VideoPlaybackDelivery.QUEUED
        if (!featureEnabled || !eventReady) return VideoPlaybackDelivery.QUEUED
        if (lastSent == next) return VideoPlaybackDelivery.UNCHANGED
        return if (send(next)) {
            lastSent = next
            VideoPlaybackDelivery.SENT
        } else {
            VideoPlaybackDelivery.QUEUED
        }
    }
}

internal object KotlinVideoInCar {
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

    private val ADDITIONAL_FEATURE_BITS = listOf(0, 64)

    private val APP_SCHEME = Regex("[a-z][a-z0-9+.-]*")

    private val NOT_APP_SCHEMES = setOf("file", "content", "asset", "rawresource", "android.resource", "skd")

    fun isPlayableUrl(url: String, iphoneLoadsAppSchemes: Boolean = false): Boolean {
        val scheme = url.substringBefore(':', missingDelimiterValue = "").lowercase()
        return scheme == "http" || scheme == "https" ||
            (iphoneLoadsAppSchemes && APP_SCHEME.matches(scheme) && scheme !in NOT_APP_SCHEMES)
    }

    fun featuresEx(legacyFeatures: Long): String {
        var bits = BigInteger.valueOf(legacyFeatures)
        ADDITIONAL_FEATURE_BITS.forEach { bits = bits.setBit(it) }
        val littleEndian = bits.toByteArray().reversedArray().dropLastWhile { it == 0.toByte() }.toByteArray()
        return Base64Compat.encode(littleEndian)
    }

    fun info(legacyFeatures: Long, allowed: Boolean): Map<String, Any?> = linkedMapOf(
        "videoPlaybackAllowed" to allowed,
        "featuresEx" to featuresEx(legacyFeatures),
        "playbackCapabilities" to linkedMapOf(
            "supportsOfflineHLS" to false,
            "supportsAirPlayVideoWithSharePlay" to false,
            "supportsInterstitials" to false,
            "supportsIntegratedTimeline" to false,
            "supportsAVMetrics" to false,
            "supportsUIForAudioOnlyContent" to true,
            "supportsFPSSecureStop" to false,
        ),
    )

    data class Item(val uuid: Any?, val url: String, val startMillis: Int)

    fun parseItem(message: Map<String, Any?>, iphoneLoadsAppSchemes: Boolean = false): Item? {
        val item = message["item"] as? Map<*, *> ?: return null
        val url = item["Content-Location"] as? String ?: return null
        if (!isPlayableUrl(url, iphoneLoadsAppSchemes)) return null
        val startSeconds = (item["Start-Position-Seconds"] as? Number)?.toDouble()
            ?: (item["Start-Position"] as? Map<*, *>)?.let(::seconds)
        val startMillis = startSeconds?.let { (it * 1000).toLong().coerceIn(0, Int.MAX_VALUE.toLong()).toInt() } ?: 0
        return Item(item["uuid"], url, startMillis)
    }

    fun seekMillis(message: Map<String, Any?>): Int? =
        (message["time"] as? Map<*, *>)?.let(::seconds)?.let { (it * 1000).toLong().coerceIn(0, Int.MAX_VALUE.toLong()).toInt() }

    data class PlayerState(
        val prepared: Boolean,
        val playing: Boolean,
        val positionSeconds: Double,
        val durationSeconds: Double,
        val bufferedSeconds: Double,
    )

    fun playbackInfoResponse(messageId: Any?, itemUuid: Any?, state: PlayerState?): Map<String, Any?> {
        val ready = state?.prepared == true
        val duration = state?.durationSeconds ?: 0.0
        val info = linkedMapOf<String, Any?>(
            "item" to linkedMapOf("uuid" to itemUuid),
            "rate" to if (state?.playing == true) 1.0 else 0.0,
            "readyToPlay" to ready,
            "playbackLikelyToKeepUp" to ready,
        )
        if (state != null && ready) {
            info["position"] = cmTime(state.positionSeconds)
            info["duration"] = cmTime(duration)
            info["seekableTimeRanges"] = listOf(range(0.0, duration))
            info["loadedTimeRanges"] = listOf(range(0.0, state.bufferedSeconds))
        }
        info["droppedVideoFrames"] = 0L
        info["totalVideoFrames"] = 0L
        info["decodedFrameCount"] = 0L
        info["playbackState"] = when {
            state == null || !ready -> "loading"
            state.playing -> "playing"
            else -> "paused"
        }
        info["interstitialInfo"] = linkedMapOf<String, Any?>()
        return linkedMapOf("info" to info, "kind" to "response", "type" to "playbackInfo", "messageID" to messageId).withoutNulls()
    }

    fun seekResponse(messageId: Any?): Map<String, Any?> =
        linkedMapOf("type" to "seek", "kind" to "response", "messageID" to messageId).withoutNulls()

    fun propertyResponse(messageId: Any?, key: Any?, state: PlayerState?): Map<String, Any?> {
        val ready = state?.prepared == true
        val value: Any? = when (key) {
            "hasEnabledAudio" -> true
            "muted" -> false
            "seekableTimeRanges" -> if (ready) listOf(range(0.0, state!!.durationSeconds)) else null
            "loadedTimeRanges" -> if (ready) listOf(range(0.0, state!!.bufferedSeconds)) else null
            else -> null
        }
        return linkedMapOf("key" to key, "value" to value, "kind" to "response", "type" to "property", "messageID" to messageId)
            .withoutNulls()
    }

    fun errorNotification(itemUuid: Any?, code: Int): Map<String, Any?> =
        linkedMapOf("type" to "error", "error" to linkedMapOf("domain" to "", "code" to code.toLong()), "uuid" to itemUuid)
            .withoutNulls()

    fun playbackStateNotification(playing: Boolean, itemUuid: Any?): Map<String, Any?> =
        if (playing) {
            linkedMapOf("type" to "playbackState", "name" to "playing", "item" to linkedMapOf("uuid" to itemUuid)).withoutNulls()
        } else {
            linkedMapOf("type" to "playbackState", "name" to "paused")
        }

    fun cmTime(seconds: Double): Map<String, Any?> =
        linkedMapOf("value" to Math.round(seconds * 1000), "timescale" to 1000L, "flags" to 1L, "epoch" to 0L)

    private fun range(start: Double, duration: Double) = linkedMapOf("start" to cmTime(start), "duration" to cmTime(duration))

    private fun Map<String, Any?>.withoutNulls(): Map<String, Any?> {
        fun strip(value: Any?): Any? = when (value) {
            is Map<*, *> -> value.entries.filter { it.value != null }.associateTo(linkedMapOf()) { it.key.toString() to strip(it.value) }
            is List<*> -> value.filterNotNull().map(::strip)
            else -> value
        }
        @Suppress("UNCHECKED_CAST")
        return strip(this) as Map<String, Any?>
    }

    private fun seconds(time: Map<*, *>): Double? {
        val value = (time["value"] as? Number)?.toDouble() ?: return null
        val timescale = (time["timescale"] as? Number)?.toDouble()?.takeIf { it > 0 } ?: return null
        return value / timescale
    }
}
