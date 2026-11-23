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

/** CarPlay's main screen stream type. */
internal const val MAIN_SCREEN_TYPE = 110
internal const val CLUSTER_SCREEN_TYPE = 111

/**
 * The operating rate requested from a stream's decoder, 0 for none: the main screen asks for the frame
 * rate the iPhone is asked for ([frameRate], the frame-rate setting). At 60 fps on my Tang, the Qualcomm
 * decoder's median time from queueing a frame to dequeueing its output was 8.5–9 ms lower with it.
 * Mirrors and the cluster stream keep the format they had.
 */
internal fun videoOperatingRate(type: Int, statsLabel: String?, frameRate: Int): Int =
    NativeVideoPolicy.operatingRate(type, statsLabel != null, frameRate)

internal data class DecoderAttempt(
    val codecName: String?,
    val tuned: Boolean,
    val operatingRate: Int = 0,
)

/** Qualcomm's private request can be submitted to older OMX drivers, including on API 28.
 * Picture order is separate: do not request it here without a guarantee of no reordered frames.
 */
internal const val QTI_LOW_LATENCY_PARAMETER = "vendor.qti-ext-dec-low-latency.enable"
internal fun vendorLowLatencyKeys(codecName: String): List<String> =
    if (videoCodecNameFlags(codecName) and 1 != 0) listOf(QTI_LOW_LATENCY_PARAMETER) else emptyList()

/** Serial platform control for the Rust NDK video loop; the worker owns configuration and surfaces. */
internal class VideoDecoder(
    streamType: Int,
    surface: Surface?,
    private val width: Int,
    private val height: Int,
    private val preferSoftwareHevcDecoder: Boolean,
    private val requestKeyFrame: () -> Unit,
    private val report: (String) -> Unit,
    /** The named decode-loop facts this decoder delivers to the stream; diagnostic text stays with [report]. */
    private val onEvent: (VideoStreamEvent) -> Unit = {},
    statsLabel: String? = null,
    /** Called on the worker as its last step, after it has released its codec. */
    private val onExit: (VideoDecoder) -> Unit = {},
    operatingRate: Int = 0,
    /** Set [vendorLowLatencyKeys] on the tuned configure attempts. */
    private val vendorLowLatency: Boolean = false,
    /** Another decoder of this sink had to drop [vendorLowLatency]; this one starts without it. */
    vendorLowLatencyRefusedEarlier: Boolean = false,
    /** Called when this decoder drops [vendorLowLatency], so the sink's later decoders skip it. */
    private val onVendorLowLatencyRefused: () -> Unit = {},
    private val debugLogsEnabled: () -> Boolean = { false },
    private val health: MediaHealth? = null,
    /** Draws this decoder's pictures onto its surface and its mirrors while it has any ([setMirror]). */
    private val fanoutFactory: (width: Int, height: Int, report: (String) -> Unit) -> VideoFanout =
        { w, h, r -> GlVideoFanout(w, h, r) },
) : Closeable {
    // Worker only: the cached debug-log switch for the periodic stats line.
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
    // Guards [pipe] against [submit] and [liveCounters] once the worker has destroyed it.
    private val pipeLock = Any()
    private var pipeAlive = true
    // The decoder the pipe runs, by name, null while it has none; and whether the pipe keeps frames for
    // one (there is a surface). Worker only.
    @Volatile private var nativeCodecName: String? = null
    private var pipeAccepting = surface != null
    @Volatile private var running = true
    private var outputSurface: Surface? = surface
    // The stream's mirrors and, while there are any, the fanout the codec renders to instead of
    // [outputSurface]; the fanout then draws onto [outputSurface] and every mirror. Worker only.
    private val mirrors = LinkedHashMap<String, Surface>()
    private var fanout: VideoFanout? = null
    private val configuration = DecoderConfigurationPolicy(operatingRate, vendorLowLatencyRefusedEarlier)
    private val operatingRate get() = configuration.operatingRate
    private val configuredRate get() = configuration.configuredRate
    private val configuredVendorLowLatency get() = configuration.configuredVendorLowLatency
    private val vendorLowLatencyRefused get() = configuration.vendorLowLatencyRefused
    // Installed decoders per MIME type, read once: the list does not change while the app runs.
    private val installedDecoders = HashMap<String, List<InstalledDecoder>>()
    // Set within one configure pass once the hardware decoder could not be created even after its retries;
    // the pass then goes to the software decoder instead of creating the hardware one again per attempt.
    private var hardwareCreateFailed: Boolean
        get() = configuration.hardwareCreateFailed
        set(value) { configuration.hardwareCreateFailed = value }
    // While the stream decodes in software because the hardware was busy: when to check for it again.
    private var hardwareProbe: HardwareDecoderProbe? = null
    private val hardwareProbeIntervalMillis get() = configuration.probeIntervalMillis
    private var failureReports = 0
    // The main screen keeps the historical log format; other screens are labelled.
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
        thread.start()
    }

    fun configure(codec: VideoCodec, codecData: ByteArray) {
        // On the receiver's thread, before the keyframe that follows: the pipe must not feed it to the old decoder.
        synchronized(pipeLock) { if (pipeAlive) pipe.hold(true) }
        queue.offer(VideoJob.Config(codec, codecData))
    }

    fun submit(nalus: ByteArray, senderNanos: Long = 0L, arrivalNanos: Long = 0L) =
        submit(HeapPacket(nalus), senderNanos, arrivalNanos)

    /** Takes ownership of [frame]: the worker releases it once fed or dropped. */
    fun submit(frame: MediaPacket, senderNanos: Long = 0L, arrivalNanos: Long = 0L) {
        synchronized(pipeLock) { if (pipeAlive) pipe.submit(frame, senderNanos, arrivalNanos) else frame.release() }
    }

    fun retainNativeTarget(): Long = synchronized(pipeLock) {
        if (pipeAlive) pipe.retainTarget() else 0L
    }

    fun setSurface(surface: Surface?) {
        queue.offer(VideoJob.SurfaceChanged(surface))
    }

    /** Also shows this stream on [surface] under [key], from the same decoded pictures; null stops it. */
    fun setMirror(key: String, surface: Surface?) {
        queue.offer(VideoJob.MirrorChanged(key, surface))
    }

    /** Asks the worker to stop rendering to [surface]. */
    fun requestDetach(surface: Surface): SurfaceDetachRequest {
        check(Thread.currentThread() !== thread) { "detach from the decoder worker" }
        return SurfaceDetachRequest(surface).also { queue.offer(VideoJob.DetachSurface(it)) }
    }

    /** True once [request] is confirmed or the worker has exited; false when [deadlineNanos] passed first. */
    fun awaitDetach(request: SurfaceDetachRequest, deadlineNanos: Long): Boolean =
        request.await(deadlineNanos - System.nanoTime(), workerAlive = thread::isAlive)

    /** True once the worker has exited, so its codec is released. */
    val exited: Boolean get() = !thread.isAlive

    /**
     * After [close], waits until [deadlineNanos] for the worker to release its codec and exit. An
     * interrupt does not end the wait early; it is restored before returning.
     */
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
                        // Once per new surface, so it skips the rate limit an earlier request may still hold.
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
            // Worker shut down.
        } finally {
            running = false
            releaseDecoder()
            runCatching { pipe.drainStats(null, health, ended = true) }
            synchronized(pipeLock) {
                if (pipeAlive) pipe.destroy()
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

    /** Moves the running native codec to [surface]; throws when it cannot. */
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

    /** What the native decode loop asks of the worker; see [NativeVideoPipe]. */
    private fun onPipeEvent(kind: Int, detail: String?, numberA: Long, numberB: Long) {
        when (kind) {
            NativeVideoPipe.EVENT_FRAME_SAMPLE -> {
                // The named fact carries the sampled timestamp, the decoder epoch and this decoder's
                // identity as fields; the diagnostic line below only keeps its historical format.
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
        // Retire the active experimental mode before recreating the decoder.
        if (error is IllegalStateException) {
            dropVendorLowLatency("codec failed during $stage")
        }
        // A codec can accept the rate and still fail once it runs (start errors may surface on
        // later calls): one that failed before its first frame with it is not given it again.
        if (configuration.dropsRateAfterFailure(error is MediaCodec.CodecException)) {
            dropOperatingRate("codec failed before its first frame")
        }
        releaseDecoder()
        requestKeyFrameIfDue()
    }

    /** [resetChain] false only when the pipe asks for a decoder for the keyframe it holds. */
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
        // Retire only this failure's chain; a newer Config may already have delivered its only IDR.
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
            // Hardware sessions are freed asynchronously, so retry creation before selecting software.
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

    /** Resolve an unnamed attempt; null keeps the platform's own decoder choice. */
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

    /** Whether a software decoder took over only because the hardware was busy; if so, look for it again later. */
    private fun noteSoftwareFallback(mime: String, codecName: String) {
        val hardware = defaultHardwareDecoder(installedDecoders(mime))
        if (!configuration.probesHardware(hardware != null, isSoftwareDecoderName(codecName), prefersSoftware(mime),
                hardware != null && codecName.equals(hardware, ignoreCase = true))) return
        val probe = HardwareDecoderProbe.start(checkNotNull(hardware), System.nanoTime(), hardwareProbeIntervalMillis)
        hardwareProbe = probe
        // A probe that finds the hardware free but whose decoder then fails again waits longer next time.
        configuration.advanceProbeInterval()
        report("software decoder fallback decoder=$codecName hardware=$hardware unavailable; " +
            "next hardware check in ${probe.intervalMillis} ms")
    }

    /** Worker only: once the hardware decoder can be created again, rebuild the stream on it at the next keyframe. */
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

    /** Completes [request] once the codec no longer renders to its surface, whatever happens here. */
    private fun detach(request: SurfaceDetachRequest): Unit {
        var outcome = DetachOutcome.RELEASED
        val sharing = fanout
        if (sharing != null) {
            // The codec renders to the fanout: only the fanout lets go of the surface, and the codec keeps its state.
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

    /** Mirrors: one decoder for all of them, through a fanout that also draws onto the stream's own surface. */
    private fun changeMirror(key: String, surface: Surface?): Unit {
        if (surface == null) {
            if (mirrors.remove(key) == null) return
        } else {
            if (mirrors[key] === surface) return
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
                // Leaves the stream's own surface at once, so the fanout can draw there.
                try {
                    setCodecSurface(sharing.input)
                } catch (error: Exception) {
                    Log.w(TAG, "video decoder could not move to the fanout; reconfiguring", error)
                    releaseDecoder()
                }
            }
            fanout = sharing
            sharing.setPrimary(outputSurface)
            report("mirrors share this decoder mirrors=${mirrors.size}")
        } catch (error: Exception) {
            if (fanout === sharing) closeFanout() else {
                runCatching(sharing::close)
            }
            throw error
        }
    }

    private fun stopFanout(sharing: VideoFanout) {
        // Frees the stream's own surface before the codec renders there again.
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

    /** After a fanout failure: the codec rendered to it, so it goes too and the next keyframe starts again. */
    private fun closeFanout() {
        val sharing = fanout ?: return
        fanout = null
        updatePipeAccepting()
        releaseDecoder()
        runCatching(sharing::close)
        mirrors.clear()
    }

    /** Where the codec renders: the fanout while the stream has mirrors, else the stream's own surface. */
    private fun codecSurface(): Surface? = fanout?.input ?: outputSurface

    /** [debugLogsEnabled] reads settings; the worker loop checks it at most once a second. */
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
        // A bad decoder can fail again on every frame; exported detail stays bounded per worker.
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
        // Waits before creating a refused hardware decoder again: 0.7 s in all, while frames queue up.
        val HARDWARE_CREATE_RETRY_MILLIS = listOf(100L, 200L, 400L)
        const val VIDEO_IDLE_POLL_MS = 50L
        val START_CODE = byteArrayOf(0x00, 0x00, 0x00, 0x01)
    }
}
