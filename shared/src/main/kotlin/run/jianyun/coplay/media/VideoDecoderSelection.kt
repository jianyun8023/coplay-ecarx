package run.jianyun.coplay.media

import run.jianyun.coplay.airplay.NativeMedia

internal fun isSoftwareDecoderName(name: String): Boolean =
    NativeVideoPolicy.softwareName(name.map { it.uppercaseChar().lowercaseChar() }.joinToString(""))

internal data class InstalledDecoder(val name: String, val software: Boolean, val alias: Boolean = false)

internal fun defaultHardwareDecoder(decoders: List<InstalledDecoder>): String? =
    decoders.getOrNull(NativeVideoPolicy.select(decoderFlags(decoders), false))?.name

internal fun softwareFallbackDecoder(decoders: List<InstalledDecoder>): String? =
    decoders.getOrNull(NativeVideoPolicy.select(decoderFlags(decoders), true))?.name

internal fun preferredDefaultDecoder(decoders: List<InstalledDecoder>, software: Boolean, hardwareFailed: Boolean): String? =
    decoders.getOrNull(NativeVideoPolicy.defaultDecoder(decoderFlags(decoders), software, hardwareFailed))?.name

internal fun <T> createWithRetries(
    delaysMillis: List<Long>,
    sleep: (Long) -> Unit,
    onRetry: (attempt: Int, failure: Exception) -> Unit = { _, _ -> },
    create: () -> T,
): T {
    var retry: LongArray? = null
    while (true) {
        try {
            return create()
        } catch (failure: Exception) {
            val state = retry ?: NativeVideoPolicy.retryCreate().also { retry = it }
            val attempt = NativeVideoPolicy.retryAttempt(state, delaysMillis.size)
            if (attempt == 0) throw failure
            onRetry(attempt, failure)
            sleep(delaysMillis[NativeVideoPolicy.retryCommit(state)])
        }
    }
}

internal data class HardwareDecoderProbe(val name: String, val dueNanos: Long, val intervalMillis: Long) {
    fun failed(nowNanos: Long): HardwareDecoderProbe {
        val next = NativeVideoPolicy.probe(nowNanos, intervalMillis, true)
        return copy(dueNanos = next[0], intervalMillis = next[1])
    }

    fun isDue(nowNanos: Long): Boolean = NativeVideoPolicy.probeDue(dueNanos, nowNanos)

    companion object {
        const val FIRST_INTERVAL_MILLIS = 2_000L
        const val MAX_INTERVAL_MILLIS = 30_000L

        fun start(name: String, nowNanos: Long, intervalMillis: Long = FIRST_INTERVAL_MILLIS): HardwareDecoderProbe {
            val plan = NativeVideoPolicy.probe(nowNanos, intervalMillis, false)
            return HardwareDecoderProbe(name, plan[0], plan[1])
        }
    }
}

private fun decoderFlags(decoders: List<InstalledDecoder>): IntArray =
    decoders.map { (if (it.software) 1 else 0) or (if (it.alias) 2 else 0) }.toIntArray()

internal fun videoCodecNameFlags(name: String): Int =
    NativeVideoPolicy.nameFlags(name.map { it.uppercaseChar().lowercaseChar() }.joinToString(""))

internal object NativeVideoPolicy {
    init { NativeMedia.requireAvailable() }
    @JvmStatic external fun nameFlags(folded: String): Int
    @JvmStatic external fun operatingRate(type: Int, labelled: Boolean, frameRate: Int): Int
    @JvmStatic external fun workerWait(drains: Boolean, last: Long, now: Long): Long
    @JvmStatic external fun prefersSoftware(sdk: Int, hevc: Boolean, requested: Boolean): Boolean
    @JvmStatic external fun defaultDecoder(flags: IntArray, software: Boolean, hardwareFailed: Boolean): Int
    @JvmStatic external fun softwareOutcome(owner: LongArray, hardware: Boolean, software: Boolean, preferred: Boolean, sameHardware: Boolean): Int
    @JvmStatic external fun configurationCreate(rate: Int, vendorRefused: Boolean): LongArray
    @JvmStatic external fun configurationBegin(owner: LongArray, rate: Int, flags: Int, sdk: Int)
    @JvmStatic external fun configurationNext(owner: LongArray): IntArray
    @JvmStatic external fun configurationResult(owner: LongArray, success: Boolean): Int
    @JvmStatic external fun configurationQuery(owner: LongArray, field: Int): Long
    @JvmStatic external fun configurationEvent(owner: LongArray, event: Int, a: Int, flags: Int): Int
    @JvmStatic external fun formatFlags(owner: LongArray, tuned: Boolean, vendorRequested: Boolean, sdk: Int, advertised: Boolean, nameFlags: Int): Int
    @JvmStatic external fun softwareName(folded: String): Boolean
    @JvmStatic external fun select(flags: IntArray, software: Boolean): Int
    @JvmStatic external fun probe(nowNanos: Long, intervalMillis: Long, failed: Boolean): LongArray
    @JvmStatic external fun probeDue(dueNanos: Long, nowNanos: Long): Boolean
    @JvmStatic external fun retryCreate(): LongArray
    @JvmStatic external fun retryAttempt(token: LongArray, delayCount: Int): Int
    @JvmStatic external fun retryCommit(token: LongArray): Int
}
