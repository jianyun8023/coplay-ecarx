package run.jianyun.coplay.media

import android.graphics.PixelFormat
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import run.jianyun.coplay.hud.HudPublicationState
import run.jianyun.coplay.hud.NativeHudPublication
import run.jianyun.coplay.hud.NavigationOutputWorker
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class LaneVisionReplayDeviceTest {
    private class Sample(
        val at: Long,
        val capture: Long,
        val convert: Long,
        val queue: Long,
        val recognize: Long,
        val handoff: Long,
        val apply: Long,
        val total: Long,
        val confirmed: Int,
        val state: String,
        val reason: String,
        val analysis: String,
    )

    @Test fun replayRecordedNavigationVideo() {
        val arguments = InstrumentationRegistry.getArguments()
        val path = arguments.getString("laneVideo")
        assumeNotNull(path)
        val mode = arguments.getString("laneMode") ?: "cached"
        val split = mode != "inline"
        val cached = mode == "cached"
        val seconds = arguments.getString("laneSeconds")?.toLongOrNull() ?: 120L
        val width = 1920
        val height = 1080

        val lock = Any()
        val publication = HudPublicationState().apply {
            guidanceActive = true
            hudActive = true
            setLaneVisionOutputs(preview = true, publish = true)
            setLaneVisionActive(true)
        }
        val output = NavigationOutputWorker("replay-output") {}
        val analysis = NavigationOutputWorker("replay-analysis") {}
        output.start {}
        analysis.start {}
        val samples = ConcurrentLinkedQueue<Sample>()
        val analyzer = if (cached) NativeHudPublication.createLaneAnalyzer() else 0L

        fun apply(at: Long, frame: Long, pixelsReady: Long, converted: Long, started: Long, analyzed: Long, kind: String) {
            val entered: Long
            val done: Long
            val status = synchronized(lock) {
                entered = System.nanoTime()
                publication.recognizeLaneFrame(at, "高德地图", frame)
                done = System.nanoTime()
                publication.laneVisionStatus()
            }
            samples += Sample(at, pixelsReady - at, converted - pixelsReady, started - converted, analyzed - started,
                entered - analyzed, done - entered, done - at, status.confirmedLanes, status.state.name, status.reason.name, kind)
        }

        val capture = HandlerThread("replay-capture").apply { start() }
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ input ->
            input.acquireLatestImage()?.use { image ->
                val at = image.timestamp
                val plane = image.planes.single()
                val pixelsReady = System.nanoTime()
                val frame = NativeHudPublication.captureLaneFrame(plane.buffer.slice(), image.width, image.height, plane.rowStride)
                val converted = System.nanoTime()
                val release = if (frame == 0L) null else ({ NativeHudPublication.releaseLaneFrame(frame) })
                if (split) {
                    var started = converted
                    var analyzed = converted
                    var kind = "none"
                    analysis.handOffLatest(output, release, prepare = {
                        started = System.nanoTime()
                        if (frame != 0L) {
                            val code = NativeHudPublication.analyzeLaneFrame(analyzer, frame, System.nanoTime() - at)
                            kind = listOf("none", "full", "region", "reused").getOrElse(code) { "none" }
                        }
                        analyzed = System.nanoTime()
                    }) { apply(at, frame, pixelsReady, converted, started, analyzed, kind) }
                } else {
                    output.submit(release, latestOnly = true) { apply(at, frame, pixelsReady, converted, converted, converted, "inline") }
                }
            }
        }, Handler(capture.looper))

        val running = AtomicBoolean(true)
        val routeWaits = ConcurrentLinkedQueue<Long>()
        val pollWaits = ConcurrentLinkedQueue<Long>()
        val routeProbe = Thread {
            while (running.get()) {
                val submitted = System.nanoTime()
                output.submit { synchronized(lock) { routeWaits += System.nanoTime() - submitted } }
                Thread.sleep(100)
            }
        }
        val pollProbe = Thread {
            while (running.get()) {
                val asked = System.nanoTime()
                synchronized(lock) { pollWaits += System.nanoTime() - asked }
                Thread.sleep(250)
            }
        }

        val fanout = GlVideoFanout(width, height)
        val extractor = MediaExtractor().apply { setDataSource(path!!) }
        val track = (0 until extractor.trackCount).first {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")
        }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        var rendered = 0
        val cpuStart = Process.getElapsedCpuTime()
        val wallStart = System.nanoTime()
        try {
            fanout.setMirror(LANE_VISION_MIRROR, reader.surface)
            codec.configure(format, fanout.input, null, 0)
            codec.start()
            routeProbe.start()
            pollProbe.start()
            val info = MediaCodec.BufferInfo()
            val deadline = wallStart + TimeUnit.SECONDS.toNanos(seconds)
            var firstPts = -1L
            var inputDone = false
            while (System.nanoTime() < deadline) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(5_000)
                    if (index >= 0) {
                        val size = extractor.readSampleData(codec.getInputBuffer(index)!!, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = codec.dequeueOutputBuffer(info, 5_000)
                if (index < 0) continue
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    codec.releaseOutputBuffer(index, false)
                    break
                }
                if (firstPts < 0) firstPts = info.presentationTimeUs
                val wait = wallStart + (info.presentationTimeUs - firstPts) * 1_000 - System.nanoTime()
                if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
                codec.releaseOutputBuffer(index, true)
                rendered++
            }
        } finally {
            running.set(false)
            routeProbe.join(3_000)
            pollProbe.join(3_000)
            runCatching { codec.stop() }
            codec.release()
            extractor.release()
            fanout.close()
            val stopped = CountDownLatch(1)
            Handler(capture.looper).post { reader.close(); stopped.countDown() }
            assertTrue(stopped.await(3, TimeUnit.SECONDS))
            capture.quitSafely()
            capture.join(3_000)
            val analysisClosed = CountDownLatch(1)
            analysis.clear { NativeHudPublication.releaseLaneAnalyzer(analyzer); analysisClosed.countDown() }
            assertTrue(analysisClosed.await(3, TimeUnit.SECONDS))
            val closed = CountDownLatch(1)
            output.clear { publication.close(); closed.countDown() }
            assertTrue(closed.await(3, TimeUnit.SECONDS))
        }
        val wallMs = (System.nanoTime() - wallStart) / 1_000_000
        val cpuMs = Process.getElapsedCpuTime() - cpuStart

        val rows = samples.toList()
        assertTrue("the replay must deliver lane samples", rows.isNotEmpty())
        val directory = checkNotNull(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null))
        val table = File(directory, "lane-replay-$mode.tsv")
        table.printWriter().use { out ->
            out.println("sampleNs\tcaptureUs\tconvertUs\tqueueUs\trecognizeUs\thandoffUs\tapplyUs\ttotalUs\tconfirmed\tstate\treason\tanalysis")
            rows.forEach {
                out.println("${it.at}\t${it.capture / 1000}\t${it.convert / 1000}\t${it.queue / 1000}\t${it.recognize / 1000}\t" +
                    "${it.handoff / 1000}\t${it.apply / 1000}\t${it.total / 1000}\t${it.confirmed}\t${it.state}\t${it.reason}\t${it.analysis}")
            }
        }
        fun summary(name: String, values: List<Long>) {
            if (values.isEmpty()) return
            val sorted = values.map { it / 1000 }.sorted()
            fun at(q: Int) = sorted[(sorted.size * q / 100).coerceAtMost(sorted.lastIndex)]
            Log.i(TAG, "mode=$mode $name samples=${sorted.size} medianUs=${at(50)} p90Us=${at(90)} p99Us=${at(99)} maxUs=${sorted.last()}")
        }
        summary("capture", rows.map { it.capture })
        summary("convert", rows.map { it.convert })
        summary("queue", rows.map { it.queue })
        summary("recognize", rows.map { it.recognize })
        for (kind in listOf("full", "region", "reused", "skipped")) summary("recognize-$kind", rows.filter { it.analysis == kind }.map { it.recognize })
        summary("handoff", rows.map { it.handoff })
        summary("apply", rows.map { it.apply })
        summary("total", rows.map { it.total })
        val gaps = rows.zipWithNext { a, b -> b.at - a.at }
        summary("sampleGap", gaps)
        summary("routeEventWait", routeWaits.toList())
        summary("lockPollWait", pollWaits.toList())
        Log.i(TAG, "mode=$mode wallMs=$wallMs cpuMs=$cpuMs rendered=$rendered applied=${rows.size} " +
            "analysis=${rows.groupingBy { it.analysis }.eachCount()} confirmedSamples=${rows.count { it.confirmed > 0 }} gapsOver1s=${gaps.count { it >= 1_000_000_000L }} table=$table")
    }

    private companion object {
        const val TAG = "LaneVisionReplay"
    }
}
