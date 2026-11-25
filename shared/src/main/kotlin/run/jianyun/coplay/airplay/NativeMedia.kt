package run.jianyun.coplay.airplay

import android.util.Log
import java.nio.ByteBuffer

internal object NativeMedia {
    private val load: Result<Unit> by lazy {
        runCatching { System.loadLibrary("carplay_media") }
            .onFailure { runCatching { Log.w("coplay-usb", "native media library unavailable: $it") } }
    }

    val available: Boolean get() = load.isSuccess

    fun requireAvailable() = load.getOrThrow()

    @JvmStatic external fun healthCreate(): LongArray
    @JvmStatic external fun pipeSampleNextFrame(handle: Long)
    @JvmStatic external fun healthStep(token: LongArray, previous: LongArray?, event: Int, nowMs: Long, values: LongArray?): String?

    val loadError: Throwable? get() = load.exceptionOrNull()

    @JvmStatic external fun hidTouchReport(ids: IntArray, xy: DoubleArray, down: BooleanArray): ByteArray
    @JvmStatic external fun hidKnobReport(select: Boolean, home: Boolean, back: Boolean, x: Int, y: Int, wheel: Int): ByteArray
    @JvmStatic external fun hidIndexReport(index: Int): ByteArray
    @JvmStatic external fun hidIndexPressRelease(index: Int): ByteArray
    @JvmStatic external fun hidDescriptor(kind: Int, xMax: Int, yMax: Int): ByteArray

    @JvmStatic external fun wirelessRunCreate(): Long
    @JvmStatic external fun wirelessRunQuery(token: Long, field: Int): Int
    @JvmStatic external fun wirelessRunTransition(token: Long, event: Int): Long

    @JvmStatic external fun chachaOpen(
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
        aadOffset: Int,
        aadLength: Int,
        input: ByteArray,
        inputOffset: Int,
        inputLength: Int,
        out: ByteArray,
        outOffset: Int,
    ): Int

    @JvmStatic external fun startVideo(fd: Int, key: ByteArray, callbacks: NativeStreamCallbacks, route: Long = 0L): Long

    @JvmStatic external fun videoRouteCreate(): Long
    @JvmStatic external fun videoRouteSetTargets(handle: Long, targets: LongArray)
    @JvmStatic external fun videoRouteDestroy(handle: Long)
    @JvmStatic external fun videoTouchSent(sentAtNanos: Long)
    @JvmStatic external fun videoTouchFrame(nowNanos: Long): Long

    @JvmStatic external fun startAudio(fd: Int, key: ByteArray, streamType: Int, callbacks: NativeStreamCallbacks, route: Long): Long

    @JvmStatic external fun stop(handle: Long)

    @JvmStatic external fun bufferedCreate(sampleRate: Int): Long
    @JvmStatic external fun bufferedEngineCreate(): LongArray
    @JvmStatic external fun bufferedEngineStep(state: Long, operation: Int, eligibility: Long, facts: Int): LongArray
    @JvmStatic external fun bufferedStart(handle: Long, fd: Int, key: ByteArray, callbacks: NativeStreamCallbacks): Long
    @JvmStatic external fun bufferedNext(handle: Long, nowNanos: Long, out: LongArray): Long
    @JvmStatic external fun bufferedCommit(handle: Long, generation: Long): Boolean
    @JvmStatic external fun bufferedPlan(method: String, body: Map<String, Any?>): LongArray
    @JvmStatic external fun bufferedControl(handle: Long, op: Int, hasTimestamp: Boolean, timestamp: Long, rate: Int,
        ntpSeconds: Long, ntpFraction: Long, nowNanos: Long, out: LongArray)
    @JvmStatic external fun bufferedAnchor(snapshot: LongArray): Map<String, Any?>?
    @JvmStatic external fun bufferedFeedback(type: Int, sampleRate: Int, position: Long, connectionId: Any?,
        ntp: java.math.BigInteger, nowNanos: Long): Map<String, Any?>
    @JvmStatic external fun bufferedDestroy(handle: Long): Boolean

    @JvmStatic external fun audioFormatBits(bits: Long): IntArray
    @JvmStatic external fun audioRouteCreate(clockRate: Int, direct: Boolean): Long
    const val LEASE_AUDIO = 0
    const val LEASE_MICROPHONE = 1
    const val LEASE_SCREEN = 2
    @JvmStatic external fun outputLeaseAcquire(epoch: Long, holder: Long, kind: Int, type: Int, audioType: String)
    @JvmStatic external fun outputLeaseRelease(epoch: Long, holder: Long, kind: Int, type: Int, audioType: String): Boolean
    @JvmStatic external fun audioRouteSetQueue(handle: Long, retainedQueue: Long)
    @JvmStatic external fun audioRouteRetire(handle: Long)
    @JvmStatic external fun audioRouteFeedback(handle: Long, reported: Long, nowNs: Long): LongArray?
    @JvmStatic external fun audioRouteFeedbackEntry(
        handle: Long, type: Int, nowNs: Long, latencyMs: Int, connection: Any?, timestamp: Any?,
    ): Any?
    @JvmStatic external fun audioRouteAnchor(handle: Long, firstSample: Int, originNs: Long)
    @JvmStatic external fun audioRouteDestroy(handle: Long)
    @JvmStatic external fun audioQueueRetain(handle: Long): Long
    @JvmStatic external fun audioQueueRelease(handle: Long)
    @JvmStatic external fun audioQueueEvent(handle: Long, out: LongArray): Boolean
    @JvmStatic external fun audioQueueStats(handle: Long, out: LongArray, reset: Boolean)
    @JvmStatic external fun audioQueueCreate(clockRate: Int, media: Boolean): Long
    @JvmStatic external fun audioQueuePush(handle: Long, packet: Long, sample: Int, arrivedNanos: Long): Int
    @JvmStatic external fun audioQueuePoll(handle: Long, out: LongArray, timeoutMillis: Long): Long
    @JvmStatic external fun audioQueueSize(handle: Long): Int
    @JvmStatic external fun audioQueuePending(handle: Long, droppedSnapshot: LongArray?): Long
    @JvmStatic external fun audioQueueArrivals(handle: Long, sinceNanos: Long, nowNanos: Long, sampleRate: Int): Double
    @JvmStatic external fun audioQueueDestroy(handle: Long, finalStats: LongArray?)

    @JvmStatic external fun clockCreate(sampleRate: Int, targetFrames: Long, integral: Double, measuresTarget: Boolean): Long
    @JvmStatic external fun clockSample(handle: Long, queuedFrames: Long, nowNanos: Long,
        compressedFrames: Long, headMoving: Boolean, arrivedFrameNanos: Double)
    @JvmStatic external fun clockRateDue(handle: Long, nowNanos: Long): Int
    @JvmStatic external fun clockQuery(handle: Long, what: Int): Long
    @JvmStatic external fun clockLearned(set: Boolean, value: Double): Double
    @JvmStatic external fun clockDestroy(handle: Long)

    @JvmStatic external fun vehicleStatusPayload(rangeKm: Int, rangeWarning: Boolean, batteryPercent: Double,
        currentChargeWh: Long, maxChargeWh: Long, energyMask: Int, maxRangeKm: Int, charging: Boolean): ByteArray?

    @JvmStatic external fun packetSize(handle: Long): Int
    @JvmStatic external fun packetRetain(handle: Long)
    @JvmStatic external fun packetRelease(handle: Long)
    @JvmStatic external fun packetCopyInto(handle: Long, offset: Int, length: Int, target: ByteBuffer, position: Int): Int
    @JvmStatic external fun packetRead(handle: Long, offset: Int, length: Int, out: ByteArray, outOffset: Int): Boolean
    @JvmStatic external fun packetWrap(bytes: ByteArray, length: Int): Long

    @JvmStatic external fun pcmCreate(sampleRate: Int, channels: Int, voiceFilter: Boolean, codec: Int): Long
    @JvmStatic external fun pcmDestroy(handle: Long)
    @JvmStatic external fun pcmConfiguration(handle: Long): Array<Any>?
    @JvmStatic external fun pcmFeed(handle: Long, packet: Long, size: Int, sample: Int, codec: Any?, host: Any)
    @JvmStatic external fun pcmDrain(handle: Long, codec: Any, info: Any, host: Any)
    @JvmStatic external fun pipeCreate(callbacks: NativeVideoCallbacks,
        trackTouches: Boolean, watchCluster: Boolean): Long
    @JvmStatic external fun pipeRetain(handle: Long): Long
    @JvmStatic external fun pipeConfigure(
        handle: Long, name: String?, mime: String, width: Int, height: Int, keys: Array<String>, values: IntArray,
        csd0: ByteArray?, csd1: ByteArray?, surface: android.view.Surface, hevc: Boolean, reportVendorFormat: Boolean,
        detailOut: Array<String?>,
    ): Int
    @JvmStatic external fun pipeRelease(handle: Long, failedConfigHolds: Int)
    @JvmStatic external fun pipeRequestKeyframe(handle: Long, nowNanos: Long, force: Boolean): Boolean
    @JvmStatic external fun pipeRememberConfiguration(handle: Long, codec: Int, data: ByteArray, hasCodec: Boolean): Int
    @JvmStatic external fun pipeLastConfiguration(handle: Long): ByteArray?
    @JvmStatic external fun pipeSetSurface(handle: Long, surface: android.view.Surface): Int
    @JvmStatic external fun pipeHold(handle: Long, hold: Boolean)
    @JvmStatic external fun pipeSetAccepting(handle: Long, accepting: Boolean, resetChain: Boolean)
    @JvmStatic external fun pipeSubmit(handle: Long, frame: Long, size: Int, flags: Int, senderNanos: Long, arrivalNanos: Long)
    @JvmStatic external fun pipeLive(handle: Long, out: LongArray)
    @JvmStatic external fun pipeTakeStats(handle: Long, out: LongArray, decodeMicros: IntArray): Int
    @JvmStatic external fun pipeDestroy(handle: Long)

    @JvmStatic external fun opusEncoderCreate(bitrate: Int): Long
    @JvmStatic external fun opusEncode(handle: Long, pcm: ByteArray, output: ByteArray): Int
    @JvmStatic external fun opusEncoderDestroy(handle: Long)

    @JvmStatic external fun ncmStart(
        usbFd: Int, inEndpoint: Int, outEndpoint: Int, packetSize: Int, tunFd: Int, hostMac: ByteArray,
        inbound: NativeStreamCallbacks, outbound: NativeStreamCallbacks,
    ): Long
    @JvmStatic external fun ncmTraffic(handle: Long, airPlayPort: Int): String
    @JvmStatic external fun ncmAttemptSince(handle: Long, port: Int, sinceNanos: Long): Boolean
    @JvmStatic external fun ncmLinkOpened(handle: Long): Long
    @JvmStatic external fun ncmStop(handle: Long)

    @JvmStatic external fun outOpen(sampleRate: Int, channels: Int, usage: Int, contentType: Int, capacityFrames: Int): Long
    @JvmStatic external fun outWrite(handle: Long, buffer: ByteBuffer, offset: Int, length: Int): Int
    @JvmStatic external fun outFramesRead(handle: Long): Int
    @JvmStatic external fun outQuery(handle: Long, what: Int): Int
    @JvmStatic external fun outControl(handle: Long, what: Int): Int
    @JvmStatic external fun outSetGain(handle: Long, gain: Float)
    @JvmStatic external fun outSetRate(handle: Long, rate: Int): Int
    @JvmStatic external fun outClose(handle: Long)

    @JvmStatic external fun pcmProcess(handle: Long, buffer: ByteBuffer, length: Int, flags: Int, attenuationDb: Int, peak: Int): Int
}

internal abstract class NativeStreamCallbacks {
    abstract fun onPacket(handle: Long, size: Int, flags: Int, a: Long, b: Long)
    open fun onAudioStarted(sample: Int) {}
    open fun onAudioWire(wire: ByteArray, opened: ByteArray?, sample: Long, error: Int) {}
    open fun onAudioClock(hz: Int) {}
    open fun onAudioQueueEvent(kind: Int, value: Long, extra: Long) {}
    open fun onConfig(bytes: ByteArray) {}
    open fun onReceiving() {}
    /** Logcat: [level] 0 is info, 1 a warning. */
    abstract fun onLog(level: Int, line: String)
    /** A line for the session's diagnostic log (the `Receive:` stats). */
    abstract fun onReport(line: String)
    /** The receive loop ended on its own: [error] is null at end of stream. Not called after [NativeMedia.stop]. */
    abstract fun onEnded(error: String?)
}

internal abstract class NativeVideoCallbacks {
    abstract fun onEvent(kind: Int, detail: String?, numberA: Long, numberB: Long)
}
