package run.jianyun.coplay.media

import android.content.Context
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import android.view.Surface
import run.jianyun.coplay.airplay.AudioFormat
import run.jianyun.coplay.airplay.AudioStreamId
import run.jianyun.coplay.airplay.MediaPacket
import run.jianyun.coplay.airplay.MediaSink
import run.jianyun.coplay.telecom.PhoneAudioRoute
import run.jianyun.coplay.airplay.MicrophoneConfig
import run.jianyun.coplay.airplay.NativeVideoRoute
import run.jianyun.coplay.airplay.NativeAudioRoute
import run.jianyun.coplay.airplay.VideoCodec
import run.jianyun.coplay.airplay.VideoStreamEvent
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class AndroidMediaSink(
    surface: Surface? = null,
    private val videoWidth: Int = 1280,
    private val videoHeight: Int = 720,
    private val clusterVideoWidth: Int = 0,
    private val clusterVideoHeight: Int = 0,
    private val preferSoftwareHevcDecoder: Boolean = false,
    private val advancedAudioChannelMapping: Boolean = false,
    private val audioFocusEnabled: Boolean = false,
    private val audioFocusAutoYield: Boolean = true,
    private val mediaChannel: Int = 0,
    private val navigationChannel: Int = 0,
    navigationAttenuationDb: Int = 0,
    context: Context? = null,
    private val navigationStreamType: Int = AudioChannelMapper.DEFAULT_NAVIGATION_STREAM_TYPE,
    onScreenStreamActiveChanged: ((Int, Boolean) -> Unit)? = null,
    private val mediaBufferMillis: Int = MediaAudioBuffer.DEFAULT_MILLIS,
    private val onAudioDiagnostic: (String) -> Unit = {},
    private val onMediaAudioChanged: (Boolean) -> Unit = {},
    private val callEchoCancellation: Boolean = false,
    private val callVoiceFilter: Boolean = false,
    private val callSpeakerphone: () -> Boolean = { false },
    private val mainVideoFrameRate: Int = 0,
    private val vendorLowLatencyDecoder: Boolean = false,
    navigationPromptAudioFocus: Boolean = false,
    private val navigationFollowsIphone: Boolean = false,
    private val debugLogsEnabled: () -> Boolean = { false },
) : MediaSink {
    private val callEchoReferences = ConcurrentHashMap<AudioStreamId, EchoReference>()
    private val appContext = context?.applicationContext
    private val diagnosticId = "${android.os.Process.myPid()}/${System.identityHashCode(this)}"
    private val health = MediaHealth { onAudioDiagnostic("$it owner=$diagnosticId") }
    fun diagnosticReport(): String = health.snapshot() + " owner=$diagnosticId\n" + audioStateReport("\n")

    fun audioStateReport(separator: String = " | "): String =
        audioFocusCoordinator.diagnosticReport() + separator + navigationPromptFocus.diagnosticReport() +
        " iphoneDuck=$iphoneDucking followsIphone=$navigationFollowsIphone" +
        " navigationOutputs=" + audioRenderers.values.filter { isNavigationStream(it.format) }
            .joinToString(prefix = "[", postfix = "]") { it.navigationDiagnostic() } +
        separator + "Audio outputs nowNs=${System.nanoTime()} mediaStream=${hasMediaAudio()} samples=" +
        audioRenderers.values.mapNotNull { it.lastOutputSample }.joinToString(prefix = "[", postfix = "]")

    fun canReselectMediaSource(): Boolean = hasMediaAudio() && !mediaPlaybackSuspended() && !iphoneDucking &&
        microphoneUplinks.isEmpty() && audioRenderers.values.all {
            it.format.audioType == "media" || (isNavigationStream(it.format) && !it.navigationAudible)
        }

    override fun requestVideoFrameSample(): Boolean = synchronized(videoOwnershipLock) {
        videoDecoders[MAIN_SCREEN_TYPE]?.sampleNextFrame() ?: false
    }
    private val audioManager = appContext?.getSystemService(AudioManager::class.java)
    var onPermanentMediaFocusLoss: () -> Boolean = { false }
    private val audioFocusCoordinator: AudioFocusCoordinator = AudioFocusCoordinator(
        appContext,
        audioFocusEnabled,
        audioFocusAutoYield,
        onAudioDiagnostic,
        onMediaFocusLost = { onPermanentMediaFocusLoss() },
        onMediaFocusGranted = { navigationPromptFocus.onMediaFocusGranted() },
    )

    private val navigationPromptFocus = NavigationPromptFocus(
        appContext,
        promptFocusEnabled = navigationPromptAudioFocus,
        audioFocusEnabled = audioFocusEnabled,
        attributes = { AudioRouteAttributes.navigation(promptRoute()) },
        mixingWithMusic = {
            navigationFollowsIphone && !iphoneDucking && promptRoute() == NavigationAudioRoute.MUSIC_STREAM
        },
        mediaHoldsFocus = audioFocusCoordinator::mediaHoldsFocus,
        report = onAudioDiagnostic,
    )

    @Volatile private var iphoneDucking = false

    private fun navigationRoute(): Int = NavigationAudioRoute.choose(navigationFollowsIphone, navigationChannel, iphoneDucking)

    @Volatile private var followingNavigationRenderer: AudioRenderer? = null

    private fun promptRoute(): Int = if (iphoneDucking) navigationRoute()
        else followingNavigationRenderer?.navigationRoute ?: navigationRoute()

    override fun onAudioDuck(ducked: Boolean) {
        iphoneDucking = ducked
        if (ducked) navigationPromptFocus.onDuck() else navigationPromptFocus.onUnduck()
        runCatching { onAudioDiagnostic("Audio: phone duck=$ducked mediaStream=${hasMediaAudio()} " +
            "mediaFocus=${audioFocusCoordinator.mediaHoldsFocus()} promptFocus=${navigationPromptFocus.state()}") }
    }

    private fun navigationAttenuationFor(route: Int): Int =
        if (navigationFollowsIphone && route == NavigationAudioRoute.MUSIC_STREAM) {
            appContext?.let(CarNavigationVolume::relativeDb) ?: navigationAttenuationDb
        } else navigationAttenuationDb

    private fun isNavigationStream(format: AudioFormat): Boolean = AudioChannelMapper.map(
        audioType = format.audioType,
        payloadType = format.payloadType,
        mode = if (advancedAudioChannelMapping) AudioChannelMappingMode.AUTOMOTIVE_BUS else AudioChannelMappingMode.MOBILE_COMPATIBLE,
    ).channel == AudioChannel.NAVIGATION

    private fun navigationPromptState(): String =
        "iphoneDuck=$iphoneDucking promptFocus=${navigationPromptFocus.state()}"

    fun onMediaAudioFocusChanged(change: Int) {
        audioFocusCoordinator.onExternalFocusChange(change)
    }

    fun onMediaPlaybackResumed() {
        audioFocusCoordinator.onMediaPlaybackResumed()
    }

    fun onMediaSessionReset() {
        audioFocusCoordinator.resetMediaSuspension()
    }

    fun suspendMediaOutput() {
        audioFocusCoordinator.suspendMediaOutput()
    }

    fun mediaPlaybackSuspended(): Boolean = audioFocusCoordinator.mediaPlaybackSuspended()

    fun hasMediaAudio(): Boolean = synchronized(mediaAudioTypes) { mediaAudioTypes.isNotEmpty() }

    private val screenStateLock = Any()
    private val activeScreenTypes = mutableSetOf<Int>()
    private var defaultSurface = surface
    @Volatile private var screenStreamActiveChanged = onScreenStreamActiveChanged
    private val surfaces = ConcurrentHashMap<Int, Surface>()
    private val videoDecoders = ConcurrentHashMap<Int, VideoDecoder>()
    private val nativeVideoRoutes = HashMap<Int, NativeVideoRoute>()
    private val videoOwnershipLock = Any()
    private var videoClosed = false
    private val videoReleasedListeners = ArrayList<() -> Unit>()
    private val closingVideoDecoders = ConcurrentHashMap.newKeySet<VideoDecoder>()
    internal var detachTimeoutNanos = 2_000_000_000L
    internal var videoFanoutFactory: (Int, Int, (String) -> Unit) -> VideoFanout = { w, h, r -> GlVideoFanout(w, h, r) }
    internal var detachGraceNanos = 500_000_000L
    private val mediaAudioTypes = mutableSetOf<AudioStreamId>()
    private val audioRoutes = ConcurrentHashMap<AudioStreamId, NativeAudioRoute>()
    private val audioRenderers = ConcurrentHashMap<AudioStreamId, AudioRenderer>()
    private val startedAudioStreams = mutableSetOf<AudioStreamId>()
    private var audioClosed = false
    @Volatile private var navigationAttenuationDb = NavigationAudioGain.clamp(navigationAttenuationDb)

    fun setNavigationAttenuationDb(db: Int) {
        navigationAttenuationDb = NavigationAudioGain.clamp(db)
        audioRenderers.values.forEach { it.setNavigationAttenuationDb(navigationAttenuationFor(it.navigationRoute)) }
    }
    private val microphoneUplinks = ConcurrentHashMap<AudioStreamId, MicrophoneUplink>()
    private val microphoneConfigHandoffs = ConcurrentHashMap<AudioStreamId, Long>()
    private val audioModeLock = Any()
    private var communicationModeStream: AudioStreamId? = null
    private var communicationModeActive = false
    private var callSpeaker: CallSpeaker? = null
    private var earpieceFallbackTried = false
    private var micHeld: run.jianyun.coplay.hud.EcarxMicPolicy.Held? = null
    private var microphoneClosed = false
    private val pendingVideoCodec = ConcurrentHashMap<Int, VideoCodec>()
    private val videoRecoveryHandlers = ConcurrentHashMap<Int, () -> Unit>()
    private val videoDiagnosticHandlers = ConcurrentHashMap<Int, (String) -> Unit>()
    private val videoEventHandlers = ConcurrentHashMap<Int, (VideoStreamEvent) -> Unit>()
    private val recoveryPending = ConcurrentHashMap.newKeySet<Int>()
    private val mirrorLock = Any()
    private var laneVisionSurface: Surface? = null
    private val mirrorSurfaces = HashMap<Pair<Int, String>, Surface>()
    private val mirrorDecoders = HashMap<Pair<Int, String>, VideoDecoder>()
    private val lastVideoConfig = ConcurrentHashMap<Int, Pair<VideoCodec, ByteArray>>()
    private val recoveryExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "carplay-video-recovery").apply { isDaemon = true }
    }

    override fun setVideoRecoveryHandler(type: Int, handler: () -> Unit) {
        videoRecoveryHandlers[type] = handler
    }

    override fun setVideoDiagnosticHandler(type: Int, handler: (String) -> Unit) {
        videoDiagnosticHandlers[type] = handler
    }

    override fun setVideoEventHandler(type: Int, handler: (VideoStreamEvent) -> Unit) {
        videoEventHandlers[type] = handler
    }

    internal fun hasActiveOutputSurface(type: Int): Boolean = synchronized(videoOwnershipLock) {
        !videoClosed && (
            surfaces[type] != null ||
                (type == MAIN_SCREEN_TYPE && (defaultSurface != null || laneVisionSurface != null)) ||
                synchronized(mirrorLock) { mirrorSurfaces.keys.any { it.first == type } }
            )
    }

    private fun requestVideoRecovery(type: Int) {
        if (!hasActiveOutputSurface(type) || !recoveryPending.add(type)) return
        try {
            recoveryExecutor.execute {
                try {
                    if (hasActiveOutputSurface(type)) videoRecoveryHandlers[type]?.invoke()
                } catch (error: Exception) {
                    Log.w("coplay-usb", "Video keyframe request failed", error)
                } finally {
                    recoveryPending.remove(type)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            recoveryPending.remove(type)
        }
    }

    fun setSurface(type: Int, surface: Surface) {
        synchronized(videoOwnershipLock) {
            if (videoClosed) return
            surfaces[type] = surface
            videoDecoders[type]?.setSurface(surface)
        }
    }

    fun clearSurface(type: Int, surface: Surface) {
        synchronized(videoOwnershipLock) {
            if (surfaces.remove(type, surface)) videoDecoders[type]?.setSurface(null)
        }
    }

    fun beginSurfaceDetach(surface: Surface): SurfaceDetach {
        val deadline = System.nanoTime() + detachTimeoutNanos
        val requests = ArrayList<SurfaceDetachRequest>()
        val steps = ArrayList<() -> Boolean>()
        synchronized(videoOwnershipLock) {
            surfaces.entries.removeIf { it.value === surface }
            if (defaultSurface === surface) defaultSurface = null
            for ((type, decoder) in videoDecoders.entries.toList()) {
                val request = decoder.requestDetach(surface)
                requests += request
                steps += { settleDetach(type, decoder, request, deadline) }
            }
            closingVideoDecoders.removeIf { it.exited }
            closingVideoDecoders.toList().forEach { closing -> steps += { closing.awaitExitUntil(deadline + detachGraceNanos) } }
        }
        return SurfaceDetach(requests, steps)
    }

    class SurfaceDetach internal constructor(
        internal val requests: List<SurfaceDetachRequest>,
        private val steps: List<() -> Boolean>,
    ) {
        fun await(): Boolean = steps.map { it() }.all { it }
    }

    private fun settleDetach(type: Int, decoder: VideoDecoder, request: SurfaceDetachRequest, deadline: Long): Boolean {
        if (decoder.awaitDetach(request, deadline)) return true
        Log.w("coplay-usb", "Video detach not confirmed in time type=$type; closing that decoder")
        videoDiagnosticHandlers[type]?.invoke("surface detach not confirmed; decoder closed")
        retire(type, decoder)
        return decoder.awaitExitUntil(deadline + detachGraceNanos)
    }

    private fun retire(type: Int, decoder: VideoDecoder) {
        synchronized(videoOwnershipLock) {
            if (videoDecoders[type] !== decoder && decoder !in closingVideoDecoders) return
            closingVideoDecoders += decoder
            videoDecoders.remove(type, decoder)
            decoder.close()
            updateNativeVideoRoute(type)
        }
    }

    fun awaitVideoReleased(timeoutMillis: Long): Boolean {
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        val closing = synchronized(videoOwnershipLock) { closingVideoDecoders.toList() }
        return closing.map { it.awaitExitUntil(deadline) }.all { it }
    }

    fun whenVideoReleased(onReleased: () -> Unit) {
        val alreadyReleased = synchronized(videoOwnershipLock) {
            check(videoClosed) { "close before observing video release" }
            if (videoDecoders.isEmpty() && closingVideoDecoders.isEmpty()) true
            else {
                videoReleasedListeners += onReleased
                false
            }
        }
        if (alreadyReleased) runCatching(onReleased)
    }

    private fun onVideoDecoderExit(decoder: VideoDecoder) {
        val listeners = synchronized(videoOwnershipLock) {
            closingVideoDecoders -= decoder
            val exitedTypes = videoDecoders.entries.filter { it.value === decoder }.map { it.key }
            exitedTypes.forEach { videoDecoders.remove(it, decoder); updateNativeVideoRoute(it) }
            if (videoClosed && videoDecoders.isEmpty() && closingVideoDecoders.isEmpty()) {
                videoReleasedListeners.toList().also { videoReleasedListeners.clear() }
            } else emptyList()
        }
        listeners.forEach { runCatching(it) }
    }


    @Volatile var mainVideoReceived = false
        private set

    fun liveVideoCounters(): LiveVideoCounters? = videoDecoders[MAIN_SCREEN_TYPE]?.liveCounters()

    fun refreshPicture(type: Int) {
        videoDecoders[type]?.refreshPicture()
    }

    fun setLaneVisionSurface(surface: Surface?) = synchronized(videoOwnershipLock) {
        if (videoClosed || laneVisionSurface === surface) return@synchronized
        laneVisionSurface = surface
        videoDecoders[MAIN_SCREEN_TYPE]?.setMirror(LANE_VISION_MIRROR, surface)
    }

    fun setMirrorSurface(type: Int, key: String, surface: Surface?) {
        synchronized(videoOwnershipLock) {
            if (videoClosed) return
            val id = type to key
            synchronized(mirrorLock) {
                if (surface != null && mirrorSurfaces[id] === surface) return
                mirrorDecoders.remove(id)?.close()
                if (surface == null) mirrorSurfaces.remove(id) else mirrorSurfaces[id] = surface
            }
            if (mirrorsShareDecoder(type)) {
                videoDecoders[type]?.setMirror(key, surface)
                return
            }
            if (surface != null) lastVideoConfig[type]?.let { (codec, data) -> mirrorDecoders(type).forEach { it.configure(codec, data) } }
            updateNativeVideoRoute(type)
        }
    }

    private fun mirrorDecoders(type: Int): List<VideoDecoder> = synchronized(videoOwnershipLock) {
        if (videoClosed || mirrorsShareDecoder(type)) return emptyList()
        synchronized(mirrorLock) {
            if (mirrorSurfaces.isEmpty()) return emptyList()
            mirrorSurfaces.filterKeys { it.first == type }.map { (id, surface) ->
                mirrorDecoders.getOrPut(id) { newVideoDecoder(type, surface, " stream=$type mirror=${id.second}") }
            }
        }
    }

    fun setScreenStreamActiveChangedListener(listener: ((Int, Boolean) -> Unit)?) {
        synchronized(screenStateLock) {
            screenStreamActiveChanged = listener
            activeScreenTypes.forEach { listener?.invoke(it, true) }
        }
    }

    val mainScreenReceiving: Boolean
        get() = synchronized(screenStateLock) { MAIN_SCREEN_TYPE in activeScreenTypes && mainVideoReceived }

    override fun onVideoCodec(type: Int, codec: VideoCodec) {
        synchronized(videoOwnershipLock) {
            if (!videoClosed) pendingVideoCodec[type] = codec
        }
    }

    override fun onNativeVideoRoute(type: Int, route: NativeVideoRoute) {
        synchronized(videoOwnershipLock) {
            if (videoClosed) { route.disconnect(); return }
            nativeVideoRoutes.put(type, route)?.disconnect()
            updateNativeVideoRoute(type)
        }
    }

    private fun updateNativeVideoRoute(type: Int) {
        val route = nativeVideoRoutes[type] ?: return
        val decoders = mirrorDecoders(type) + videoDecoder(type)
        route.setTargets { decoders.map { it.retainNativeTarget() }.toLongArray() }
    }

    override fun onVideoReceiving(type: Int) {
        if (type == MAIN_SCREEN_TYPE) mainVideoReceived = true
    }

    override fun onVideoConfig(type: Int, codecData: ByteArray) {
        synchronized(videoOwnershipLock) {
            if (videoClosed) return
            val codec = pendingVideoCodec[type] ?: VideoCodec.H264
            lastVideoConfig[type] = codec to codecData
            videoDecoder(type).configure(codec, codecData)
            mirrorDecoders(type).forEach { it.configure(codec, codecData) }
        }
    }

    override fun onVideoFrame(type: Int, naluBytes: ByteArray) {
        if (type == MAIN_SCREEN_TYPE) mainVideoReceived = true
        synchronized(videoOwnershipLock) {
            if (videoClosed) return
            videoDecoder(type).submit(naluBytes)
            mirrorDecoders(type).forEach { it.submit(naluBytes) }
        }
    }

    override fun onVideoFrame(type: Int, naluBytes: ByteArray, senderNanos: Long, arrivalNanos: Long) {
        if (type == MAIN_SCREEN_TYPE) mainVideoReceived = true
        synchronized(videoOwnershipLock) {
            if (videoClosed) return
            videoDecoder(type).submit(naluBytes, senderNanos, arrivalNanos)
            mirrorDecoders(type).forEach { it.submit(naluBytes) }
        }
    }

    override fun onVideoFrame(type: Int, frame: MediaPacket, senderNanos: Long, arrivalNanos: Long) {
        if (type == MAIN_SCREEN_TYPE) mainVideoReceived = true
        synchronized(videoOwnershipLock) {
            if (videoClosed) { frame.release(); return }
            mirrorDecoders(type).forEach { it.submit(frame.share()) }
            videoDecoder(type).submit(frame, senderNanos, arrivalNanos)
        }
    }

    override fun onScreenStreamActive(type: Int, active: Boolean) {
        synchronized(videoOwnershipLock) {
            if (videoClosed) return
            if (!active) {
                nativeVideoRoutes.remove(type)?.disconnect()
                videoRecoveryHandlers -= type
                videoDiagnosticHandlers -= type
                videoEventHandlers -= type
                videoDecoders[type]?.let { retire(type, it) }
                synchronized(mirrorLock) {
                    mirrorDecoders.keys.filter { it.first == type }.forEach { mirrorDecoders.remove(it)?.close() }
                }
                lastVideoConfig.remove(type)
                pendingVideoCodec.remove(type)
            }
        }
        synchronized(screenStateLock) {
            if (!active && type == MAIN_SCREEN_TYPE) mainVideoReceived = false
            if (active) activeScreenTypes.add(type) else activeScreenTypes.remove(type)
            screenStreamActiveChanged?.invoke(type, active)
        }
    }

    @Synchronized
    override fun onNativeAudioRoute(id: AudioStreamId, format: AudioFormat, route: NativeAudioRoute) {
        if (audioClosed) { route.disconnect(); return }
        audioRoutes.put(id, route)?.takeIf { it !== route }?.retire()
        route.setQueue { audioRenderers[id]?.retainNativeQueue() ?: 0L }
    }

    override fun onAudioQueueEvent(id: AudioStreamId, kind: Int, value: Long, extra: Long) {
        audioRenderers[id]?.queueEvent(kind, value, extra)
    }

    @Synchronized
    override fun onAudioStarted(id: AudioStreamId, format: AudioFormat, firstSample: Int) {
        if (audioClosed) return
        startedAudioStreams += id
        audioRenderer(id, format).also { renderer ->
            renderer.start()
            audioRoutes[id]?.setQueue(renderer::retainNativeQueue)
        }
        if (format.audioType == "media") updateMediaAudio(id, true)
        runCatching { onAudioDiagnostic("Audio: stream start type=${id.type} codec=${format.codec} " +
            "mediaStream=${hasMediaAudio()} iphoneDuck=$iphoneDucking") }
    }

    @Synchronized
    override fun onAudioRtp(id: AudioStreamId, format: AudioFormat, rtp: ByteArray, sample: Int) {
        if (audioClosed || id !in startedAudioStreams) return
        audioRenderer(id, format).submit(rtp, sample)
    }

    @Synchronized
    override fun onAudioPacket(id: AudioStreamId, format: AudioFormat, rtp: MediaPacket, sample: Int) {
        if (audioClosed || id !in startedAudioStreams) { rtp.release(); return }
        audioRenderer(id, format).submit(rtp, sample)
    }

    override fun onAudioStopped(id: AudioStreamId) {
        val retired = synchronized(this) {
            startedAudioStreams -= id
            audioRoutes.remove(id)?.disconnect()
            val renderer = audioRenderers.remove(id)
            if (followingNavigationRenderer === renderer) followingNavigationRenderer = null
            renderer?.close()
            callEchoReferences.remove(id)
            updateMediaAudio(id, false)
            renderer
        }
        if (retired?.awaitCallOutputRelease() == false) {
            Log.w("coplay-usb", "audio phone output release wait expired stream=$id")
        }
    }

    private fun updateMediaAudio(id: AudioStreamId, active: Boolean) {
        val (before, after) = synchronized(mediaAudioTypes) {
            val before = mediaAudioTypes.isNotEmpty()
            if (active) mediaAudioTypes.add(id) else mediaAudioTypes.remove(id)
            before to mediaAudioTypes.isNotEmpty()
        }
        if (before != after) onMediaAudioChanged(after)
    }

    override fun onMicrophoneStarted(id: AudioStreamId, config: MicrophoneConfig) {
        synchronized(audioModeLock) {
            if (microphoneClosed) return
            reportMicrophoneState(id, "before-start")
            if (config.audioType == "telephony" && audioManager != null) {
                if (communicationModeStream == null) communicationModeStream = id
                if (communicationModeStream == id && requestMicArbitration(id, config)) return
            }
            startMicrophoneCapture(id, config)
        }
    }

    private fun startMicrophoneCapture(id: AudioStreamId, config: MicrophoneConfig) {
        try {
            if (config.audioType == "telephony") enterCommunicationMode(id)
            val fingerprint = microphoneFingerprint(config)
            val keyFingerprint = config.key.joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
            val handoff = microphoneConfigHandoffs.getOrPut(id) { NativeMicrophone.uplinkConfigCreate() }
            val existing = microphoneUplinks[id]
            var seedNonce = 0L
            if (existing != null) {
                val decision = NativeMicrophone.uplinkConfigDecide(handoff, fingerprint, keyFingerprint)
                if (decision == 0) {
                    existing.start()
                    return
                }
                if (decision == 2) seedNonce = existing.currentNonce()
                microphoneUplinks.remove(id, existing)
                existing.close()
            }
            val uplink = MicrophoneUplink(config, onAudioDiagnostic,
                speakerphoneCall = false,
                echoReferenceSource = { if (config.audioType == TELEPHONY_AUDIO_TYPE) callEchoReferences[id] else null },
                audioManager = audioManager,
                initialNonce = seedNonce,
                onCaptureState = { reportMicrophoneState(id, "capture") })
            if (!uplink.start()) {
                restoreAudioMode(id)
                return
            }
            microphoneUplinks[id] = uplink
            NativeMicrophone.uplinkConfigCommit(handoff, fingerprint, keyFingerprint)
        } catch (error: Exception) {
            Log.e("coplay-usb", "microphone start failed stream=$id", error)
            MicrophoneCaptureStats.reportStartFailure(config, error, onAudioDiagnostic)
            onMicrophoneStopped(id)
        }
    }

    private fun microphoneFingerprint(config: MicrophoneConfig): String = buildString {
        append(config.audioType).append('|').append(config.sampleRate).append('|').append(config.channels)
        append('|').append(config.payloadType).append('|').append(config.frameMillis)
        append('|').append(config.host.hostAddress ?: "").append('|').append(config.port)
        append('|').append(config.codec).append('|').append(config.bitrate ?: -1)
        append('|').append(config.key.joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) })
    }

    override fun onMicrophoneStopped(id: AudioStreamId) {
        synchronized(audioModeLock) {
            try {
                microphoneUplinks.remove(id)?.close()
                microphoneConfigHandoffs.remove(id)?.let { NativeMicrophone.uplinkConfigDestroy(it) }
            } finally {
                restoreAudioMode(id)
                reportMicrophoneState(id, "stopped")
            }
        }
    }

    private fun reportMicrophoneState(id: AudioStreamId, phase: String) {
        val manager = audioManager ?: return
        val mode = runCatching { manager.mode.toString() }.getOrDefault("unknown")
        val mute = runCatching { manager.isMicrophoneMute.toString() }.getOrDefault("unknown")
        runCatching {
            onAudioDiagnostic("Microphone: environment stream=$id phase=$phase mode=$mode microphoneMute=$mute")
        }
    }

    private fun enterCommunicationMode(id: AudioStreamId) {
        val manager = audioManager ?: return
        synchronized(audioModeLock) {
            if (communicationModeActive || (communicationModeStream != null && communicationModeStream != id)) return
            val before = manager.mode
            manager.mode = AudioManager.MODE_IN_COMMUNICATION
            apply820MicParameters(manager, enabled = true)
            communicationModeStream = id
            communicationModeActive = true
            earpieceFallbackTried = false
            val speakerRequested = runCatching(callSpeakerphone).getOrDefault(false)
            if (speakerRequested) callSpeaker = CallSpeaker.on(manager)
            Log.i("coplay-usb", "audio mode $before -> ${manager.mode} for communication stream=$id")
            runCatching {
                onAudioDiagnostic("Audio: mode entered communication from=$before" +
                    " now=${manager.mode} stream=$id" +
                    if (speakerRequested) " loudspeaker=${callSpeaker != null}" else "")
            }
        }
    }

    private fun moveCallToLoudspeaker(id: AudioStreamId) {
        val manager = audioManager ?: return
        val line = synchronized(audioModeLock) {
            if (communicationModeStream != id || callSpeaker != null || earpieceFallbackTried) return
            earpieceFallbackTried = true
            callSpeaker = CallSpeaker.on(manager)
            "Audio: call routed to the earpiece; loudspeaker=${callSpeaker != null} stream=$id"
        }
        runCatching { onAudioDiagnostic(line) }
    }

    private fun requestMicArbitration(id: AudioStreamId, config: MicrophoneConfig): Boolean {
        if (micHeld != null) return true
        val context = appContext ?: return false
        val policy = run.jianyun.coplay.hud.EcarxMicPolicy
        micHeld = policy.requestMic(context, policy.REQUEST_TYPE_CALL, object :
            run.jianyun.coplay.hud.EcarxMicPolicy.Listener {
            override fun onResume() {
                synchronized(audioModeLock) {
                    if (!microphoneClosed && communicationModeStream == id) startMicrophoneCapture(id, config)
                }
            }
            override fun onAbort(requestType: Int) {
                synchronized(audioModeLock) {
                    if (communicationModeStream == id) {
                        try {
                            microphoneUplinks.remove(id)?.close()
                        } finally {
                            restoreCommunicationMode(id)
                        }
                    }
                }
            }
            override fun onFallback(reason: String) { onResume() }
            override fun onDiagnostic(line: String) {
                runCatching { onAudioDiagnostic("$line stream=$id") }
            }
        })
        runCatching {
            onAudioDiagnostic("Audio: ECARX mic policy stream=$id policyAvailable=${micHeld != null}" +
                " requestType=CALL(2) ${policy.describe()}")
        }
        return micHeld != null
    }

    private fun releaseMicArbitration(id: AudioStreamId) {
        val held = micHeld
        micHeld = null
        held?.release()
        if (held == null) runCatching {
            onAudioDiagnostic("Audio: ECARX mic released held=false ok=true stream=$id")
        }
    }

    private fun apply820MicParameters(manager: AudioManager, enabled: Boolean) {
        for (parameter in if (enabled) {
            listOf("hicar_enable=true", "AudioControlMode=01121001", "ASR_AEC=ON")
        } else {
            listOf("hicar_enable=false", "AudioControlMode=01121000", "ASR_AEC=OFF")
        }) {
            runCatching { manager.setParameters(parameter) }.onFailure { error ->
                Log.w("coplay-usb", "could not set $parameter", error)
                runCatching {
                    onAudioDiagnostic("Audio: 820 mic parameter $parameter failed=${error.javaClass.simpleName}")
                }
            }
        }
    }

    private fun restoreAudioMode(id: AudioStreamId?) {
        synchronized(audioModeLock) {
            val active = communicationModeStream ?: return
            if (id != null && id != active) return
            communicationModeStream = null
            try {
                restoreCommunicationMode(active)
            } finally {
                releaseMicArbitration(active)
            }
        }
    }

    private fun restoreCommunicationMode(id: AudioStreamId) {
        if (!communicationModeActive) return
        communicationModeActive = false
        val manager = audioManager ?: return
        callSpeaker?.restore()
        callSpeaker = null
        val line = try {
            manager.mode = AudioManager.MODE_NORMAL
            Log.i("coplay-usb", "audio mode restored to ${manager.mode}")
            "Audio: mode restored requested=${AudioManager.MODE_NORMAL} now=${manager.mode} stream=$id"
        } catch (error: RuntimeException) {
            Log.w("coplay-usb", "could not restore audio mode", error)
            val currentMode = runCatching { manager.mode.toString() }.getOrDefault("unknown")
            "Audio: mode restore failed requested=${AudioManager.MODE_NORMAL} now=$currentMode" +
                " error=${error.javaClass.simpleName}"
        }
        apply820MicParameters(manager, enabled = false)
        runCatching { onAudioDiagnostic(line) }
    }

    fun close() {
        synchronized(this) { audioClosed = true }
        synchronized(audioModeLock) { microphoneClosed = true }
        synchronized(videoOwnershipLock) {
            videoClosed = true
            laneVisionSurface = null
            nativeVideoRoutes.values.forEach { it.disconnect() }
            nativeVideoRoutes.clear()
            videoDecoders.entries.toList().forEach { (type, decoder) -> retire(type, decoder) }
            synchronized(mirrorLock) {
                mirrorDecoders.values.forEach(VideoDecoder::close)
                mirrorDecoders.clear()
                mirrorSurfaces.clear()
            }
        }
        synchronized(screenStateLock) {
            activeScreenTypes.forEach { screenStreamActiveChanged?.invoke(it, false) }
            activeScreenTypes.clear()
            screenStreamActiveChanged = null
        }
        videoRecoveryHandlers.clear()
        videoDiagnosticHandlers.clear()
        videoEventHandlers.clear()
        recoveryExecutor.shutdownNow()
        audioFocusCoordinator.close()
        navigationPromptFocus.close()
        synchronized(this) {
            audioClosed = true
            startedAudioStreams.clear()
            audioRoutes.values.forEach(NativeAudioRoute::disconnect)
            audioRoutes.clear()
            audioRenderers.values.forEach(AudioRenderer::close)
            audioRenderers.clear()
            followingNavigationRenderer = null
            callEchoReferences.clear()
            val hadMedia = synchronized(mediaAudioTypes) { mediaAudioTypes.isNotEmpty().also { mediaAudioTypes.clear() } }
            if (hadMedia) onMediaAudioChanged(false)
        }
        synchronized(audioModeLock) {
            try {
                microphoneUplinks.values.forEach(MicrophoneUplink::close)
            } finally {
                microphoneUplinks.clear()
                microphoneConfigHandoffs.values.forEach(NativeMicrophone::uplinkConfigDestroy)
                microphoneConfigHandoffs.clear()
                restoreAudioMode(null)
            }
        }
        if (health.finish()) {
            runCatching { onAudioDiagnostic(audioFocusCoordinator.diagnosticReport()) }
            runCatching { onAudioDiagnostic(navigationPromptFocus.diagnosticReport()) }
        }
    }

    private fun videoDecoder(type: Int): VideoDecoder = synchronized(videoOwnershipLock) {
        videoDecoders[type] ?: run {
            val decoder = newVideoDecoder(type, surfaces[type] ?: defaultSurface, startImmediately = false)
            videoDecoders[type] = decoder
            if (type == MAIN_SCREEN_TYPE) laneVisionSurface?.let { decoder.setMirror(LANE_VISION_MIRROR, it) }
            if (mirrorsShareDecoder(type)) synchronized(mirrorLock) {
                mirrorSurfaces.filterKeys { it.first == type }.forEach { (id, surface) -> decoder.setMirror(id.second, surface) }
            }
            lastVideoConfig[type]?.let { (codec, data) -> decoder.configure(codec, data) }
            decoder.start()
            decoder
        }
    }

    @Volatile private var vendorLowLatencyRefused = false

    private fun newVideoDecoder(type: Int, surface: Surface?, statsLabel: String? = null, startImmediately: Boolean = true): VideoDecoder {
        val cluster = type == CLUSTER_SCREEN_TYPE && clusterVideoWidth > 0 && clusterVideoHeight > 0
        lateinit var video: VideoDecoder
        video = VideoDecoder(
            type,
            surface,
            if (cluster) clusterVideoWidth else videoWidth,
            if (cluster) clusterVideoHeight else videoHeight,
            preferSoftwareHevcDecoder,
            requestKeyFrame = { requestVideoRecovery(type) },
            debugLogsEnabled = debugLogsEnabled,
            health = health,
            report = diagnostic@{
                if (it.startsWith("frame sample ") && (statsLabel != null || videoDecoders[type] !== video)) return@diagnostic
                val message = if (type == CLUSTER_SCREEN_TYPE && (statsLabel != null || videoDecoders[type] !== video)) "inactive decoder $it" else it
                videoDiagnosticHandlers[type]?.invoke(message)
            },
            onEvent = event@{
                if (statsLabel != null || videoDecoders[type] !== video) return@event
                videoEventHandlers[type]?.invoke(it)
            },
            statsLabel = statsLabel,
            onExit = ::onVideoDecoderExit,
            operatingRate = videoOperatingRate(type, statsLabel, mainVideoFrameRate),
            vendorLowLatency = vendorLowLatencyDecoder,
            vendorLowLatencyRefusedEarlier = vendorLowLatencyRefused,
            onVendorLowLatencyRefused = { vendorLowLatencyRefused = true },
            fanoutFactory = videoFanoutFactory,
        )
        if (startImmediately) video.start()
        return video
    }

    @Synchronized
    private fun audioRenderer(id: AudioStreamId, format: AudioFormat): AudioRenderer {
        check(!audioClosed) { "audio sink closed" }
        val existing = audioRenderers[id]
        if (existing?.format == format && !existing.isTerminal) return existing
        existing?.also { if (followingNavigationRenderer === it) followingNavigationRenderer = null }?.close()
        val echoReference = if (callEchoCancellation && format.audioType == TELEPHONY_AUDIO_TYPE && format.sampleRate > 0 &&
            !PhoneAudioRoute.carPlayCallsUseCarAudio()) {
            EchoReference(format.sampleRate).also { callEchoReferences[id] = it }
        } else {
            callEchoReferences.remove(id)
            null
        }
        val followRoute = navigationFollowsIphone && isNavigationStream(format)
        val route = if (followRoute) navigationRoute() else navigationChannel
        if (followRoute) runCatching {
            onAudioDiagnostic("Audio: navigation route=${NavigationAudioRoute.label(route)} iphoneDuck=$iphoneDucking")
        }
        return AudioRenderer(
            format,
            advancedAudioChannelMapping,
            audioFocusEnabled,
            mediaChannel,
            route,
            audioFocusCoordinator,
            navigationStreamType,
            mediaBufferMillis,
            onAudioDiagnostic,
            speakerphoneCall = false,
            echoReference = echoReference,
            voiceFilter = callVoiceFilter && format.audioType == TELEPHONY_AUDIO_TYPE,
            outputDeviceResolver = { id ->
                runCatching {
                    audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.firstOrNull { it.id == id }
                }.getOrNull()
            },
        ).also {
            it.health = health
            it.debugLogsEnabled = debugLogsEnabled
            it.navigationPromptState = ::navigationPromptState
            it.onNavigationAudio = { audible ->
                if (audible) it.setNavigationAttenuationDb(navigationAttenuationFor(it.navigationRoute))
                navigationPromptFocus.onNavigationAudio(audible)
            }
            if (followRoute) {
                followingNavigationRenderer = it
                it.navigationRouteWanted = ::navigationRoute
                it.onNavigationRouteChanged = { moved -> it.setNavigationAttenuationDb(navigationAttenuationFor(moved)) }
            }
            it.setNavigationAttenuationDb(navigationAttenuationFor(route))
            if (format.audioType == TELEPHONY_AUDIO_TYPE) it.onRoutedToEarpiece = { moveCallToLoudspeaker(id) }
            it.onExit = { exited -> onAudioRendererExit(id, exited) }
            audioRenderers[id] = it
            if (id in startedAudioStreams) it.start()
            audioRoutes[id]?.setQueue(it::retainNativeQueue)
            it.setNavigationAttenuationDb(navigationAttenuationFor(route))
        }
    }

    @Synchronized
    private fun onAudioRendererExit(id: AudioStreamId, renderer: AudioRenderer) {
        if (!audioClosed && renderer.isTerminal && audioRenderers[id] === renderer) {
            audioRoutes[id]?.disconnect()
        }
    }

    private companion object {
        const val TELEPHONY_AUDIO_TYPE = "telephony"
    }
}

internal fun MediaFormat.intOrNull(key: String): Int? =
    if (!containsKey(key)) {
        null
    } else {
        try {
            getInteger(key)
        } catch (_: Exception) {
            null
        }
    }
