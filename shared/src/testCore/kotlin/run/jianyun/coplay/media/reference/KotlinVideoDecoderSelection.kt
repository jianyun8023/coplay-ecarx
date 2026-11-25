package run.jianyun.coplay.media.reference

internal fun isSoftwareDecoderName(name: String): Boolean =
    SOFTWARE_DECODER_PREFIXES.any { name.startsWith(it, ignoreCase = true) }

private val SOFTWARE_DECODER_PREFIXES = listOf("OMX.google.", "c2.android.")

internal data class KotlinInstalledDecoder(val name: String, val software: Boolean, val alias: Boolean = false)

internal fun defaultHardwareDecoder(decoders: List<KotlinInstalledDecoder>): String? =
    decoders.firstOrNull { !it.software && !it.alias }?.name

internal fun softwareFallbackDecoder(decoders: List<KotlinInstalledDecoder>): String? =
    decoders.firstOrNull { it.software && !it.alias }?.name

internal fun <T> createWithRetries(
    delaysMillis: List<Long>,
    sleep: (Long) -> Unit,
    onRetry: (attempt: Int, failure: Exception) -> Unit = { _, _ -> },
    create: () -> T,
): T {
    var attempt = 0
    while (true) {
        try {
            return create()
        } catch (failure: Exception) {
            if (attempt >= delaysMillis.size) throw failure
            onRetry(attempt + 1, failure)
            sleep(delaysMillis[attempt++])
        }
    }
}

internal data class KotlinHardwareDecoderProbe(val name: String, val dueNanos: Long, val intervalMillis: Long) {
    fun failed(nowNanos: Long): KotlinHardwareDecoderProbe {
        val next = (intervalMillis * 2).coerceAtMost(MAX_INTERVAL_MILLIS)
        return copy(dueNanos = nowNanos + next * 1_000_000L, intervalMillis = next)
    }

    companion object {
        const val FIRST_INTERVAL_MILLIS = 2_000L
        const val MAX_INTERVAL_MILLIS = 30_000L

        fun start(name: String, nowNanos: Long, intervalMillis: Long = FIRST_INTERVAL_MILLIS) =
            KotlinHardwareDecoderProbe(name, nowNanos + intervalMillis * 1_000_000L, intervalMillis)
    }
}
