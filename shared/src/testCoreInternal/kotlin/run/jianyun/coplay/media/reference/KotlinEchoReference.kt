package run.jianyun.coplay.media.reference

import kotlin.math.abs
import kotlin.math.sign

internal class KotlinEchoReference(val sampleRate: Int, capacityMillis: Int = 2_000) {
    private val ring = ShortArray(sampleRate * capacityMillis / 1000)
    private var written = 0L
    private var anchorSample = NOT_PLAYING
    private var anchorNs = 0L
    private var cursor = NOT_PLAYING
    private var settled = false
    private val errors = LongArray(ERROR_WINDOW)
    private var errorAt = 0
    private var errorCount = 0

    @Synchronized
    fun append(pcm: ByteArray, offset: Int, length: Int, channels: Int, pendingFrames: Long?, nowNs: Long) =
        appendFrames(length, channels, pendingFrames, nowNs) { at -> (pcm[offset + at + 1].toInt() shl 8) or (pcm[offset + at].toInt() and 0xff) }

    @Synchronized
    fun append(pcm: java.nio.ByteBuffer, offset: Int, length: Int, channels: Int, pendingFrames: Long?, nowNs: Long) =
        appendFrames(length, channels, pendingFrames, nowNs) { at -> (pcm.get(offset + at + 1).toInt() shl 8) or (pcm.get(offset + at).toInt() and 0xff) }

    private inline fun appendFrames(length: Int, channels: Int, pendingFrames: Long?, nowNs: Long, sampleAt: (Int) -> Int) {
        val frameBytes = 2 * channels
        for (frame in 0 until length / frameBytes) {
            val base = frame * frameBytes
            var sum = 0
            for (channel in 0 until channels) {
                sum += sampleAt(base + channel * 2)
            }
            ring[(written % ring.size).toInt()] = (sum / channels).toShort()
            written++
        }
        if (pendingFrames == null) {
            anchorSample = NOT_PLAYING
        } else {
            anchorSample = written - pendingFrames.coerceIn(0L, written)
            anchorNs = nowNs
        }
    }

    @Synchronized
    fun reset() {
        written = 0
        anchorSample = NOT_PLAYING
        cursor = NOT_PLAYING
    }

    @Synchronized
    fun read(out: ShortArray, endNs: Long): Boolean {
        if (anchorSample == NOT_PLAYING) {
            cursor = NOT_PLAYING
            out.fill(0)
            return false
        }
        val estimate = anchorSample + Math.floorDiv((endNs - anchorNs) * sampleRate, 1_000_000_000L) - out.size
        val start = steer(estimate)
        cursor = start + out.size
        val oldest = maxOf(0L, written - ring.size)
        var heard = false
        for (i in out.indices) {
            val sample = start + i
            out[i] = if (sample in oldest until written) {
                heard = true
                ring[(sample % ring.size).toInt()]
            } else {
                0
            }
        }
        return heard
    }

    private fun steer(estimate: Long): Long {
        if (cursor == NOT_PLAYING) {
            cursor = estimate
            settled = false
            errorCount = 0
            return cursor
        }
        errors[errorAt] = estimate - cursor
        errorAt = (errorAt + 1) % errors.size
        if (errorCount < errors.size) errorCount++
        if (errorCount == errors.size) {
            val mean = errors.sum() / errors.size
            when {
                abs(mean) > sampleRate * RESYNC_MILLIS / 1000L -> {
                    cursor = estimate
                    settled = false
                    errorCount = 0
                }
                !settled -> {
                    cursor += mean
                    settled = true
                    errorCount = 0
                }
                abs(mean) > sampleRate * SLEW_MILLIS / 1000L -> cursor += mean.sign
            }
        }
        return cursor
    }

    private companion object {
        const val NOT_PLAYING = Long.MIN_VALUE
        const val ERROR_WINDOW = 10
        const val SLEW_MILLIS = 5
        const val RESYNC_MILLIS = 20
    }
}
