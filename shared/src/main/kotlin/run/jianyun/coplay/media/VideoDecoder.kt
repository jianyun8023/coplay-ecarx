package run.jianyun.coplay.media

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import run.jianyun.coplay.airplay.HeapPacket
import run.jianyun.coplay.airplay.MediaPacket
import run.jianyun.coplay.airplay.VideoCodec
import run.jianyun.coplay.airplay.VideoStreamEvent
import java.io.Closeable

internal const val MAIN_SCREEN_TYPE = 110
internal const val CLUSTER_SCREEN_TYPE = 111

internal fun videoOperatingRate(type: Int, statsLabel: String?, frameRate: Int): Int =
    NativeVideoPolicy.operatingRate(type, statsLabel != null, frameRate)

internal data class DecoderAttempt(
    val codecName: String?,
    val tuned: Boolean,
    val operatingRate: Int = 0,
)

internal const val QTI_LOW_LATENCY_PARAMETER = "vendor.qti-ext-dec-low-latency.enable"
internal fun vendorLowLatencyKeys(codecName: String): List<String> =
    if (videoCodecNameFlags(codecName) and 1 != 0) listOf(QTI_LOW_LATENCY_PARAMETER) else emptyList()

internal class VideoDecoder(
    streamType: Int,
    surface: Surface?,
    private val width: Int,
    private val height: Int,
    private val preferSoftwareHevcDecoder: Boolean,
    private val requestKeyFrame: () -> Unit,
    private val report: (String) -> Unit,
    private val onEvent: (VideoStreamEvent) -> Unit = {},
    statsLabel: String? = null,
    private val onExit: (VideoDecoder) -> Unit = {},
    operatingRate: Int = 0,
    private val vendorLowLatency: Boolean = false,
    vendorLowLatencyRefusedEarlier: Boolean = false,
    private val onVendorLowLatencyRefused: () -> Unit = {},
    private val debugLogsEnabled: () -> Boolean = { false },
    private val health: MediaHealth? = null,
    private val fanoutFactory: (width: Int, height: Int, report: (String) -> Unit) -> VideoFanout =
        { w, h, r -> GlVideoFanout(w, h, r) },
) : Closeable {
    private var debugLogsCached = false
    private var debugLogsCheckedNanos = 0L
    private var lastStatsNanos = System.nanoTime()
    private val queue = VideoControlMailbox()
    private val pipe = NativeVideoPipe.create(
        trackTouches = streamType == MAIN_SCREEN_TYPE && statsLabel == null,
        watchCluster = streamType == CLUSTER_SCREEN_TYPE && statsLabel == null,
    ) { kind, detail, numberA, numberB ->
        queue.offer(VideoJob.NativeEvent(kind, detail, numberA, numberB))
    }.apply { setAccepting(surface != null, resetChain = false) }
    private val pipeLock = Any()
    private var pipeAlive = true
    private var started = false
    @Volatile private var nativeCodecName: String? = null
    private var pipeAccepting = surface != null
    @Volatile private var running = true
    private var outputSurface: Surface? = surface
    private val mirrors = LinkedHashMap<String, Surface>()
    private var fanout: VideoFanout? = null
    private val configuration = DecoderConfigurationPolicy(operatingRate, vendorLowLatencyRefusedEarlier)
    private val operatingRate get() = configuration.operatingRate
    private val configuredRate get() = configuration.configuredRate
    private val configuredVendorLowLatency get() = configuration.configuredVendorLowLatency
    private val vendorLowLatencyRefused get() = configuration.vendorLowLatencyRefused
    private val installedDecoders = HashMap<String, List<InstalledDecoder>>()
    private var hardwareCreateFailed: Boolean
        get() = configuration.hardwareCreateFailed
        set(value) { configuration.hardwareCreateFailed = value }
    private var hardwareProbe: HardwareDecoderProbe? = null
    private val hardwareProbeIntervalMillis get() = configuration.probeIntervalMillis
    private var failureReports = 0
    private val stats = VideoStats(statsLabel ?: if (streamType == MAIN_SCREEN_TYPE) "" else " stream=$streamType")
    fun liveCounters(): LiveVideoCounters = synchronized(pipeLock) {
        if (pipeAlive) {
            val native = pipe.live()
            LiveVideoCounters(native[0], native[1], native[2], native[3])
        } else LiveVideoCounters(0, 0, 0, 0)
    }

    fun sampleNextFrame(): Boolean = synchronized(pipeLock) {
        if (!pipeAlive) false else { pipe.sampleNextFrame(); true }
    }

    private val thread = Thread(::run, "carplay-video").apply { isDaemon = true }

    fun start() {
        health?.started()
        synchronized(pipeLock) { started = true }
        thread.start()
    }

    fun configure(codec: VideoCodec, codecData: ByteArray) {
        synchronized(pipeLock) { if (pipeAlive) pipe.hold(true) }
        queue.offer(VideoJob.Config(codec, codecData))
    }

    fun submit(nalus: ByteArray, senderNanos: Long = 0L, arrivalNanos: Long = 0L) =
        submit(HeapPacket(nalus), senderNanos, arrivalNanos)

    fun submit(frame: MediaPacket, senderNanos: Long = 0L, arrivalNanos: Long = 0L) {
        synchronized(pipeLock) { if (pipeAlive) pipe.submit(frame, senderNanos, arrivalNanos) else frame.release() }
    }

    fun retainNativeTarget(): Long = synchronized(pipeLock) {
        if (pipeAlive) pipe.retainTarget() else 0L
    }

    fun setSurface(surface: Surface?) {
        queue.offer(VideoJob.SurfaceChanged(surface))
    }

    fun setMirror(key: String, surface: Surface?) {
        queue.offer(VideoJob.MirrorChanged(key, surface))
    }

    fun requestDetach(surface: Surface): SurfaceDetachRequest {
        check(Thread.currentThread() !== thread) { "detach from the decoder worker" }
        return SurfaceDetachRequest(surface).also { queue.offer(VideoJob.DetachSurface(it)) }
    }

    fun awaitDetach(request: SurfaceDetachRequest, deadlineNanos: Long): Boolean =
        request.await(deadlineNanos - System.nanoTime(), workerAlive = thread::isAlive)

    val exited: Boolean get() = !thread.isAlive

    fun awaitExitUntil(deadlineNanos: Long): Boolean {
        var interrupted = false
        try {
            while (thread.isAlive) {
                val leftMillis = (deadlineNanos - System.nanoTime()) / 1_000_000L
                if (leftMillis <= 0) break
                try { thread.join(leftMillis) } catch (_: InterruptedException) { interrupted = true }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
        return !thread.isAlive
    }

    fun refreshPicture() {
        queue.offer(VideoJob.RefreshPicture)
    }

    override fun close() {
        running = false
        thread.interrupt()
        synchronized(pipeLock) {
            if (!started && pipeAlive) {
                pipe.destroy()
                pipeAlive = false
            }
        }
    }

    private fun run() {
        try {
            while (running) {
                val job = queue.poll(VIDEO_IDLE_POLL_MS)
                try {
                    when (job) {
                        is VideoJob.Config -> try {
                            configureDecoder(job, completingConfigHold = true)
                        } finally {
                            pipe.hold(false)
                        }
                        is VideoJob.SurfaceChanged -> changeSurface(job.surface)
                        is VideoJob.MirrorChanged -> changeMirror(job.key, job.surface)
                        is VideoJob.DetachSurface -> detach(job.request)
                        is VideoJob.NativeEvent -> onPipeEvent(job.kind, job.detail, job.numberA, job.numberB)
                        is VideoJob.RefreshPicture -> if (hasCodec()) {
                            pipe.requestKeyframe(System.nanoTime(), force = true)
                            requestKeyFrame()
                        }
                        null -> Unit
                    }
                    probeHardwareIfDue()
                    if (System.nanoTime() - lastStatsNanos >= 5_000_000_000L) {
                        val verbose = statsLoggingEnabled()
                        pipe.drainStats(if (verbose) stats else null, health)
                        if (verbose) stats.logIfDue()?.let(report)
                        lastStatsNanos = System.nanoTime()
                    }
                    updatePipeAccepting()
                } catch (error: Exception) {
                    onJobFailure(job?.javaClass?.simpleName ?: "drain", error)
                } catch (error: LinkageError) {
                    if (running) reportFailure("stage=${job?.javaClass?.simpleName ?: "drain"}", error)
                    throw error
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            running = false
            releaseDecoder()
            synchronized(pipeLock) {
                if (pipeAlive) {
                    runCatching { pipe.drainStats(null, health, ended = true) }
                    pipe.destroy()
                }
                pipeAlive = false
            }
            fanout?.let { runCatching(it::close) }
            fanout = null
            queue.drain().forEach { job ->
                (job as? VideoJob.DetachSurface)?.request?.complete(DetachOutcome.RELEASED)
            }
            runCatching { onExit(this) }
        }
    }

    private fun hasCodec(): Boolean = nativeCodecName != null

    private fun setCodecSurface(surface: Surface) {
        if (hasCodec()) check(pipe.setSurface(surface)) {
            "native video decoder could not move to the surface"
        }
    }

    private fun updatePipeAccepting() {
        val accepting = codecSurface() != null
        if (accepting == pipeAccepting) return
        pipeAccepting = accepting
        pipe.setAccepting(accepting, resetChain = false)
    }

    private fun onPipeEvent(kind: Int, detail: String?, numberA: Long, numberB: Long) {
        when (kind) {
            NativeVideoPipe.EVENT_FRAME_SAMPLE -> {
                report("frame sample $numberA $numberB ${System.identityHashCode(this)}")
                onEvent(VideoStreamEvent.FrameSampled(numberA, numberB, System.identityHashCode(this)))
            }
            NativeVideoPipe.EVENT_REQUEST_KEYFRAME -> {
                if (codecSurface() != null) requestKeyFrame()
            }
            NativeVideoPipe.EVENT_REPORT -> detail?.let(report)
            NativeVideoPipe.EVENT_LOG -> if (detail?.startsWith("Video recovery") == true) Log.w(TAG, detail) else Log.i(TAG, detail ?: "")
            NativeVideoPipe.EVENT_NEED_DECODER -> if (!hasCodec()) pipe.lastConfiguration()?.let { configureDecoder(it, resetChain = false) }
            NativeVideoPipe.EVENT_RELEASE_DECODER -> releaseDecoder()
            NativeVideoPipe.EVENT_CODEC_ERROR -> onJobFailure("native", IllegalStateException("native video decoder failed: $detail"))
            NativeVideoPipe.EVENT_INPUT_STALLED -> {
                dropVendorLowLatency("video decoder input stalled")
            }
            NativeVideoPipe.EVENT_FIRST_FRAME -> {
                configuration.firstFrame()
                report("first frame rendered")
                onEvent(VideoStreamEvent.FirstFrameRendered)
                if (vendorLowLatency) report("QTI first output released for rendering " +
                    "qtiLowLatencySubmitted=$configuredVendorLowLatency effectiveness=unverified")
                Log.i(TAG, "video decoder rendered first frame $detail decoder=native")
            }
        }
    }

    private fun onJobFailure(stage: String, error: Exception) {
        if (running) Log.e(TAG, "video decoder job failed: $stage", error)
        if (running) reportFailure("stage=$stage", error)
        if (error is IllegalStateException) {
            dropVendorLowLatency("codec failed during $stage")
        }
        if (configuration.dropsRateAfterFailure(error is MediaCodec.CodecException)) {
            dropOperatingRate("codec failed before its first frame")
        }
        releaseDecoder()
        requestKeyFrameIfDue()
    }

    private fun configureDecoder(config: VideoJob.Config, resetChain: Boolean = true, completingConfigHold: Boolean = false) {
        val memory = pipe.rememberConfiguration(config, hasCodec())
        if (memory != 0) {
            if (memory == 1 && debugLogsEnabled()) Log.i(TAG, "video decoder config unchanged; keeping existing decoder")
            return
        }
        if (!resetChain) Log.i(TAG, "video decoder rebuilt for the native pipe's keyframe")
        releaseDecoder()
        val surface = codecSurface() ?: return
        val codec = config.codec
        val codecData = config.codecData
        val mime = if (codec == VideoCodec.H265) MediaFormat.MIMETYPE_VIDEO_HEVC
        else MediaFormat.MIMETYPE_VIDEO_AVC
        val csd = if (codec == VideoCodec.H265) {
            MediaCodecSupport.hevcCodecSpecificData(codecData).takeIf { it.isNotEmpty() }
                ?.let { listOf(it) } ?: emptyList()
        } else {
            val (sps, pps) = MediaCodecSupport.avcParameterSets(codecData)
            listOfNotNull(
                sps.takeIf { it.isNotEmpty() }?.let { START_CODE + it },
                pps.takeIf { it.isNotEmpty() }?.let { START_CODE + it },
            )
        }
        val requestedRate = operatingRate
        val softwareDecoder = softwareDecoderName(mime)
        var configured: String? = null
        var outcome = 0
        configuration.begin(requestedRate, softwareDecoder, Build.VERSION.SDK_INT)
        hardwareProbe = null
        while (true) {
            val attempt = configuration.next(softwareDecoder) ?: break
            configured = tryConfigureNative(mime, csd, surface, attempt)
            outcome = configuration.result(configured != null)
            if (configured != null) break
        }
        if (configured != null) noteSoftwareFallback(mime, configured)
        if (configured == null) {
            report("decoder configuration failed mime=$mime size=${width}x$height")
        }
        if (outcome and 1 != 0) dropOperatingRate("refused at configure")
        configuration.finishedAttempt()
        nativeCodecName = configured
        if (configured == null) pipe.configurationFailed(completingConfigHold)
        configuration.finish(if (configured != null) configuration.successfulRate else 0)
        if (configured != null) {
            val rate = if (requestedRate > 0) " operatingRate=$configuredRate" else ""
            val lowLatency = " qtiLowLatencyRequested=$vendorLowLatency" +
                " qtiLowLatencySubmitted=$configuredVendorLowLatency" +
                " qtiLowLatencyFallback=$vendorLowLatencyRefused effectiveness=unverified"
            report("decoder=$configured mime=$mime size=${width}x$height" +
                "$rate$lowLatency")
            Log.i(
                TAG,
                "video decoder configured name=$configured mime=$mime size=${width}x$height",
            )
        }
    }

    private fun dropVendorLowLatency(reason: String) {
        if (!configuration.declineVendor()) return
        onVendorLowLatencyRefused()
        report("QTI low-latency fallback: $reason; next=without-private-parameters for this session")
    }

    private fun dropOperatingRate(reason: String) {
        report("operating rate $operatingRate dropped: $reason")
        configuration.dropRate()
    }

    private fun tryConfigureNative(
        mime: String,
        csd: List<ByteArray>,
        surface: Surface,
        attempt: DecoderAttempt,
    ): String? {
        while (true) {
            val startedNs = System.nanoTime()
            val requestedName = attempt.codecName ?: nativeDefaultDecoderName(mime)
            val codecName = requestedName ?: "default"
            val keys = LinkedHashMap<String, Int>()
            if (attempt.tuned) {
                keys[MediaFormat.KEY_MAX_INPUT_SIZE] = MAX_INPUT_SIZE
                keys[MediaFormat.KEY_PRIORITY] = 0
                if (attempt.operatingRate > 0) keys[MediaFormat.KEY_OPERATING_RATE] = attempt.operatingRate
            }
            val advertised = attempt.tuned && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && requestedName != null &&
                runCatching {
                    MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { it.name == requestedName }
                        ?.getCapabilitiesForType(mime)?.isFeatureSupported("low-latency") == true
                }.getOrDefault(false)
            val flags = configuration.formatFlags(attempt.tuned, vendorLowLatency, Build.VERSION.SDK_INT, advertised, videoCodecNameFlags(requestedName.orEmpty()))
            val lowLatency = flags and 1 != 0
            if (lowLatency) keys[MediaFormat.KEY_LOW_LATENCY] = 1
            val vendorKeys = if (flags and 2 != 0) listOf(QTI_LOW_LATENCY_PARAMETER) else emptyList()
            vendorKeys.forEach { keys[it] = 1 }
            val privateParameters = vendorKeys.isNotEmpty()
            if (vendorKeys.isNotEmpty()) {
                report("QTI low-latency attempt decoder=$codecName api=${Build.VERSION.SDK_INT} " +
                    "request=${vendorKeys.joinToString { "$it=1" }}")
            }
            val hevc = mime == MediaFormat.MIMETYPE_VIDEO_HEVC
            val retries = if (attempt.codecName == null && requestedName != null) HARDWARE_CREATE_RETRY_MILLIS else emptyList()
            val result = try {
                createWithRetries(retries, sleep = Thread::sleep, onRetry = { tries, failure ->
                    report("hardware decoder $requestedName create failed attempt=$tries ${MediaFailureSummary.describe(failure)}; retrying")
                }) {
                    pipe.configure(requestedName, mime, width, height, keys, csd, surface, hevc, vendorLowLatency).also {
                        if (it.status == -1) throw java.io.IOException("native create failed: ${it.detail}")
                    }
                }
            } catch (failure: Exception) {
                if (attempt.codecName == null) hardwareCreateFailed = true
                if (failure is InterruptedException) Thread.currentThread().interrupt()
                reportFailure("stage=configure phase=create decoder=$codecName native=true mime=$mime", failure)
                return null
            }
            if (result.status != 0) {
                val phase = when (result.status) { -2 -> "configure"; -3 -> "start"; else -> "async" }
                val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000
                reportFailure("stage=configure phase=$phase elapsedMs=$elapsedMs decoder=$codecName " +
                    "qtiRequest=${vendorKeys.joinToString()} tuned=${attempt.tuned} operatingRate=${attempt.operatingRate} " +
                    "mime=$mime native=true", IllegalStateException(result.detail))
                Log.w(TAG, "native video decoder configure failed name=$codecName phase=$phase ${result.detail} " +
                    "tuned=${attempt.tuned} operatingRate=${attempt.operatingRate} mime=$mime size=${width}x$height")
                if (!configuration.retryWithoutPrivateParameters(privateParameters)) return null
                onVendorLowLatencyRefused()
                report("QTI low-latency fallback decoder=$codecName phase=$phase; " +
                    "retry=same-format-without-private-parameters for this session")
                continue
            }
            configuration.noteParameters(privateParameters)
            if (configuredVendorLowLatency) {
                report("QTI low-latency configure/start returned decoder=$codecName; effectiveness=unverified")
            }
            return result.detail?.takeIf { it.isNotEmpty() } ?: codecName
        }
    }

    private fun nativeDefaultDecoderName(mime: String): String? {
        return preferredDefaultDecoder(installedDecoders(mime), prefersSoftware(mime), hardwareCreateFailed)
    }

    private fun softwareDecoderName(mime: String): String? = softwareFallbackDecoder(installedDecoders(mime))

    private fun installedDecoders(mime: String): List<InstalledDecoder> = installedDecoders.getOrPut(mime) {
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder && mime in it.supportedTypes }
                .map { info ->
                    val q = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    InstalledDecoder(
                        name = info.name,
                        software = isSoftwareDecoderName(info.name) || (q && info.isSoftwareOnly),
                        alias = q && info.isAlias,
                    )
                }
        }.getOrDefault(emptyList())
    }

    private fun noteSoftwareFallback(mime: String, codecName: String) {
        val hardware = defaultHardwareDecoder(installedDecoders(mime))
        if (!configuration.probesHardware(hardware != null, isSoftwareDecoderName(codecName), prefersSoftware(mime),
                hardware != null && codecName.equals(hardware, ignoreCase = true))) return
        val probe = HardwareDecoderProbe.start(checkNotNull(hardware), System.nanoTime(), hardwareProbeIntervalMillis)
        hardwareProbe = probe
        configuration.advanceProbeInterval()
        report("software decoder fallback decoder=$codecName hardware=$hardware unavailable; " +
            "next hardware check in ${probe.intervalMillis} ms")
    }

    private fun probeHardwareIfDue() {
        val probe = hardwareProbe ?: return
        if (!hasCodec()) { hardwareProbe = null; return }
        val now = System.nanoTime()
        if (!probe.isDue(now)) return
        val created = runCatching { MediaCodec.createByCodecName(probe.name) }.getOrNull()
        if (created == null) {
            hardwareProbe = probe.failed(now)
            return
        }
        runCatching { created.release() }
        hardwareProbe = null
        report("hardware decoder ${probe.name} available again; leaving the software decoder")
        releaseDecoder()
        requestKeyFrameIfDue()
    }

    private fun prefersSoftware(mime: String): Boolean =
        NativeVideoPolicy.prefersSoftware(Build.VERSION.SDK_INT, mime == MediaFormat.MIMETYPE_VIDEO_HEVC, preferSoftwareHevcDecoder)

    private fun detach(request: SurfaceDetachRequest): Unit {
        var outcome = DetachOutcome.RELEASED
        val sharing = fanout
        if (sharing != null) {
            try {
                if (outputSurface === request.surface) {
                    sharing.setPrimary(null)
                    outputSurface = null
                    updatePipeAccepting()
                }
                mirrors.entries.firstOrNull { it.value === request.surface }?.key?.let { changeMirror(it, null) }
                outcome = DetachOutcome.NOT_RENDERING
            } catch (error: Exception) {
                outputSurface = null
                closeFanout()
                throw error
            } finally {
                request.complete(outcome)
            }
            return
        }
        if (outputSurface !== request.surface) {
            request.complete(DetachOutcome.NOT_RENDERING)
            return
        }
        try {
            outputSurface = null
            updatePipeAccepting()
            releaseDecoder()
            if (debugLogsEnabled()) Log.i(TAG, "video decoder detached from surface")
        } finally {
            request.complete(DetachOutcome.RELEASED)
        }
    }

    private fun changeSurface(surface: Surface?): Unit {
        if (outputSurface === surface) return
        outputSurface = surface
        fanout?.let { sharing ->
            try {
                sharing.setPrimary(surface)
                updatePipeAccepting()
            } catch (error: Exception) {
                closeFanout()
                throw error
            }
            return
        }
        if (surface == null) {
            updatePipeAccepting()
            releaseDecoder()
            if (debugLogsEnabled()) Log.i(TAG, "video decoder detached from surface")
            return
        }
        updatePipeAccepting()
        if (hasCodec()) {
            try {
                setCodecSurface(surface)
                if (debugLogsEnabled()) Log.i(TAG, "video decoder output surface updated")
                return
            } catch (error: Exception) {
                Log.w(TAG, "video decoder output surface update failed; reconfiguring", error)
            }
        }
        releaseDecoder()
        pipe.lastConfiguration()?.let(::configureDecoder)
    }

    private fun changeMirror(key: String, surface: Surface?): Unit {
        if (surface == null) {
            if (mirrors.remove(key) == null) return
        } else {
            if (mirrors[key] === surface && key != LANE_VISION_MIRROR) return
            mirrors[key] = surface
        }
        val sharing = fanout
        when {
            mirrors.isEmpty() -> if (sharing != null) stopFanout(sharing)
            sharing != null -> try {
                sharing.setMirror(key, surface)
            } catch (error: Exception) {
                closeFanout()
                throw error
            }
            else -> startFanout()
        }
    }

    private fun startFanout() {
        val sharing = try {
            fanoutFactory(width, height, report)
        } catch (error: Exception) {
            Log.w(TAG, "video fanout unavailable; mirrors not shown", error)
            report("mirrors unavailable: ${MediaFailureSummary.describe(error)}")
            return
        }
        try {
            mirrors.forEach { (key, surface) -> sharing.setMirror(key, surface) }
            if (hasCodec()) {
                try {
                    setCodecSurface(sharing.input)
                } catch (error: Exception) {
                    Log.w(TAG, "video decoder could not move to the fanout; reconfiguring", error)
                    releaseDecoder()
                }
            }
            fanout = sharing
            sharing.setPrimary(outputSurface)
            if (!hasCodec() && outputSurface == null) {
                updatePipeAccepting()
                pipe.lastConfiguration()?.let(::configureDecoder)
            }
            report("mirrors share this decoder mirrors=${mirrors.size}")
        } catch (error: Exception) {
            if (fanout === sharing) closeFanout() else {
                runCatching(sharing::close)
            }
            throw error
        }
    }

    private fun stopFanout(sharing: VideoFanout) {
        runCatching { sharing.setPrimary(null) }
        fanout = null
        updatePipeAccepting()
        val primary = outputSurface
        if (hasCodec()) {
            if (primary == null) {
                releaseDecoder()
            } else try {
                setCodecSurface(primary)
            } catch (error: Exception) {
                Log.w(TAG, "video decoder could not return to its surface; reconfiguring", error)
                releaseDecoder()
            }
        }
        runCatching(sharing::close)
        report("mirrors stopped; decoder renders to its surface")
    }

    private fun closeFanout() {
        val sharing = fanout ?: return
        fanout = null
        updatePipeAccepting()
        releaseDecoder()
        runCatching(sharing::close)
        mirrors.clear()
    }

    private fun codecSurface(): Surface? = fanout?.input ?: outputSurface

    private fun statsLoggingEnabled(): Boolean {
        val now = System.nanoTime()
        if (debugLogsCheckedNanos == 0L || now - debugLogsCheckedNanos >= DEBUG_LOGS_RECHECK_NS) {
            debugLogsCached = debugLogsEnabled()
            debugLogsCheckedNanos = now
        }
        return debugLogsCached
    }

    private fun requestKeyFrameIfDue() {
        val now = System.nanoTime()
        if (!pipe.requestKeyframe(now, force = false)) return
        requestKeyFrame()
    }

    private fun reportFailure(context: String, error: Throwable) {
        if (failureReports >= 8) return
        failureReports++
        runCatching { report("decoder failed api=${Build.VERSION.SDK_INT} $context " +
            MediaFailureSummary.describe(error)) }
    }

    private fun releaseDecoder() {
        if (nativeCodecName != null) {
            nativeCodecName = null
            pipe.release()
        }
        configuration.released()
    }

    private companion object {
        const val TAG = "coplay-usb"
        const val MAX_INPUT_SIZE = 8 * 1024 * 1024
        const val DEBUG_LOGS_RECHECK_NS = 1_000_000_000L
        val HARDWARE_CREATE_RETRY_MILLIS = listOf(100L, 200L, 400L)
        const val VIDEO_IDLE_POLL_MS = 50L
        val START_CODE = byteArrayOf(0x00, 0x00, 0x00, 0x01)
    }
}
