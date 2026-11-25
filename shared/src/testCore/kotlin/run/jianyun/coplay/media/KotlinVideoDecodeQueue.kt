@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package run.jianyun.coplay.media

import run.jianyun.coplay.airplay.HeapPacket
import run.jianyun.coplay.airplay.MediaPacket
import run.jianyun.coplay.airplay.VideoCodec
import java.util.concurrent.LinkedBlockingQueue

internal class KotlinVideoReferenceChain {
    var needsKeyFrame = true
        private set
    fun reset() { needsKeyFrame = true }
    fun accepts(bytes: ByteArray, codec: VideoCodec): Boolean =
        !needsKeyFrame || KotlinVideoCodecReference.isRandomAccess(bytes, codec)
    fun accepts(annexB: MediaPacket, codec: VideoCodec): Boolean = !needsKeyFrame ||
        if (annexB.flags and MediaPacket.FLAG_ANNEX_B != 0) {
            annexB.flags and (if (codec == VideoCodec.H265) MediaPacket.FLAG_RANDOM_ACCESS_H265 else MediaPacket.FLAG_RANDOM_ACCESS_H264) != 0
        } else KotlinVideoCodecReference.isRandomAccess(annexB.toByteArray(), codec)
    fun onQueued() { needsKeyFrame = false }
}

internal class KotlinVideoDecodeQueue(
    private val maxFrames: Int = 60,
    private val maxBytes: Int = 8 * 1024 * 1024,
) {
    data class Frame(
        val packet: MediaPacket,
        val receivedNs: Long = System.nanoTime(),
        val senderNanos: Long = 0L,
        val arrivalNanos: Long = 0L,
    ) {
        constructor(nalus: ByteArray, receivedNs: Long = System.nanoTime(), senderNanos: Long = 0L, arrivalNanos: Long = 0L) :
            this(HeapPacket(nalus), receivedNs, senderNanos, arrivalNanos)

        val nalus: ByteArray get() = packet.toByteArray()
    }
    data object Resync

    private val jobs = LinkedBlockingQueue<Any>()
    private var drained = false

    data class Backlog(val pendingFrames: Int, val newestPendingReceivedNs: Long?)

    @Synchronized fun backlogAfterCurrent(): Backlog {
        var frames = 0
        var newest: Long? = null
        for (job in jobs) {
            val frame = job as? Frame ?: break
            frames++
            newest = newest?.let { maxOf(it, frame.receivedNs) } ?: frame.receivedNs
        }
        return Backlog(frames, newest)
    }

    @Synchronized fun offer(job: VideoJob) { jobs.offer(job) }

    @Synchronized fun offer(resync: Resync) { jobs.offer(resync) }

    @Synchronized fun offer(frame: Frame) {
        if (drained) { frame.packet.release(); return }
        val frames = jobs.filterIsInstance<Frame>()
        if (frames.size >= maxFrames || frames.sumOf { it.packet.size.toLong() } + frame.packet.size > maxBytes) {
            discardFrames()
            jobs.offer(Resync)
        }
        if (frame.packet.size > maxBytes) { frame.packet.release(); return }
        jobs.offer(frame)
    }

    @Synchronized fun resyncPending(): Boolean {
        for (job in jobs) {
            if (job === Resync) return true
            if (job !is Frame) return false
        }
        return false
    }

    @Synchronized fun discardCurrentChain() {
        val iterator = jobs.iterator()
        while (iterator.hasNext()) {
            when (val job = iterator.next()) {
                is Frame -> { iterator.remove(); job.packet.release() }
                is Resync -> iterator.remove()
                else -> return
            }
        }
    }

    @Synchronized fun discardFrames() {
        jobs.removeIf { job ->
            (job is Frame || job is Resync).also { if (it) (job as? Frame)?.packet?.release() }
        }
    }

    fun poll(timeoutMillis: Long): Any? = jobs.poll(timeoutMillis, java.util.concurrent.TimeUnit.MILLISECONDS)

    @Synchronized fun drain(): List<Any> {
        drained = true
        return ArrayList<Any>().also { jobs.drainTo(it) }
    }
}
