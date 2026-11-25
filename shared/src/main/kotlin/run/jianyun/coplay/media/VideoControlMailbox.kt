package run.jianyun.coplay.media

import android.view.Surface

internal sealed interface VideoJob {
    data class Config(val codec: run.jianyun.coplay.airplay.VideoCodec, val codecData: ByteArray) : VideoJob
    data class SurfaceChanged(val surface: Surface?) : VideoJob
    data class MirrorChanged(val key: String, val surface: Surface?) : VideoJob
    data class DetachSurface(val request: SurfaceDetachRequest) : VideoJob
    data object RefreshPicture : VideoJob
    data class NativeEvent(val kind: Int, val detail: String?, val numberA: Long, val numberB: Long) : VideoJob
}

internal class VideoControlMailbox {
    private val lock = Object()
    private val jobs = ArrayDeque<VideoJob>()

    fun offer(job: VideoJob) = synchronized(lock) {
        jobs.addLast(job)
        lock.notifyAll()
    }

    @Throws(InterruptedException::class)
    fun poll(timeoutMillis: Long): VideoJob? = synchronized(lock) {
        if (Thread.interrupted()) throw InterruptedException()
        jobs.removeFirstOrNull()?.let { return@synchronized it }
        var remaining = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        while (remaining > 0) {
            val start = System.nanoTime()
            java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(lock, remaining)
            jobs.removeFirstOrNull()?.let { return@synchronized it }
            remaining -= System.nanoTime() - start
        }
        null
    }

    fun drain(): List<VideoJob> = synchronized(lock) {
        ArrayList(jobs).also { jobs.clear() }
    }
}
