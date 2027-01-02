package run.jianyun.coplay

import android.net.Uri
import run.jianyun.coplay.mediacenter.MediaCenterSessionEngine
import run.jianyun.coplay.mediacenter.EcarxMediaCenterTransport
import java.util.concurrent.TimeUnit
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.content.BroadcastReceiver
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import run.jianyun.coplay.airplay.CarPlayMediaButton
import run.jianyun.coplay.airplay.AirPlaySession
import run.jianyun.coplay.diagnostics.diagnosticTimestamp
import run.jianyun.coplay.hud.EcarxCapabilities
import run.jianyun.coplay.hud.EcarxKeyBroadcasts
import run.jianyun.coplay.compat.AudioFocusRequestCompat
import run.jianyun.coplay.media.CarPlayNowPlaying
import run.jianyun.coplay.media.AndroidMediaSink
import run.jianyun.coplay.media.MediaKeyFacts
import run.jianyun.coplay.media.MediaKeyInput
import run.jianyun.coplay.media.MediaKeyRoute
import run.jianyun.coplay.media.MediaOwnership
import run.jianyun.coplay.media.MediaPresence
import run.jianyun.coplay.media.OwnershipEffects
import run.jianyun.coplay.media.OwnershipFacts
import run.jianyun.coplay.media.OwnershipSchedule
import run.jianyun.coplay.media.OwnershipView
import run.jianyun.coplay.orchestration.CarPlayController
import java.util.concurrent.Executors
import java.util.concurrent.Executor
import kotlin.math.roundToInt

internal object CarPlayMediaSession {
    private const val TAG = "CoPlay-MediaKeys"
    private const val ACTIONS = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
        PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS

    private val mainHandler = Handler(Looper.getMainLooper())
    private val artworkQueue = NowPlayingArtworkQueue(
        worker = Executors.newSingleThreadExecutor { task ->
            Thread(task, "coplay-now-playing-artwork").apply { isDaemon = true }
        },
        main = Executor { mainHandler.post(it) },
        decode = ::decodeAmbientArtwork,
        publish = ::onArtworkDecoded,
        discard = { it.bitmap.recycle() },
    )
    private var artworkOwner: Any? = null
    private val ambientColorCache = LinkedHashMap<Int, Int?>()
    private var initialAlbumRecovery = InitialAlbumRecovery()
    private var initialAlbumRetry: Runnable? = null
    private var controller: CarPlayController? = null
    private var hyLog: Process? = null
    private var hyLogGroup: HySiriKey? = null
    private var hyLogPrefs: SharedPreferences? = null
    private var lastHyPress = -1L
    private val hyLogPreferenceChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        synchronized(this) { refreshHyLogLocked() }
    }
    private var activePhoneSession: AirPlaySession? = null
    private var connectingPhoneSession: AirPlaySession? = null
    private var session: MediaSession? = null
    private var focusRequest: AudioFocusRequestCompat? = null
    private var focusOwner: Any? = null
    private var focusEventRevision = 0L
    private var focusHeld = false
    private var transientFocusInterrupted = false
    private var appContext: Context? = null
    private var mediaAudioActive = false
    private var androidActivation = "IDLE"
    private val retryAndroidActivation = Runnable {
        synchronized(this) {
            if (controller != null && outputMode == MediaSessionMode.ANDROID &&
                (mediaAudioActive || activePhoneSession != null || connectingPhoneSession != null) && session == null) {
                updateLocked(mediaAudioActive)
            }
        }
    }
    private var nowPlaying = CarPlayNowPlaying()
    private var elapsedUpdatedAt = 0L
    private var artwork: Bitmap? = null
    private var artworkUri: Uri? = null
    private var lastHyPublication: Pair<CarPlayNowPlaying, Uri?>? = null
    @Volatile private var outputMode = MediaSessionMode.ANDROID
    private var clusterArtworkServer: ClusterArtworkServer? = null
    private var lastClusterArtworkReport = "Cluster artwork HTTP: not started"
    private var lastArtworkReceived = "none"
    private var lastArtworkDecoded = "none"
    private val clusterArtworkUris = LinkedHashMap<Int, android.net.Uri>()
    private val artworkCache = LinkedHashMap<Int, Bitmap?>()
    private val deferred = ArrayDeque<() -> Unit>()
    private val presence = MediaPresence()
    private var ownership: MediaOwnership? = null
    private var commandAttempts = 0L
    private var commandsSent = 0L
    private var lastCommand = "none"

    internal data class NowPlayingUiSnapshot(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val sourceApp: String? = null,
        val durationMillis: Long? = null,
        val elapsedMillis: Long? = null,
        val elapsedUpdatedAtMs: Long = 0L,
        val playing: Boolean = false,
        val artwork: Bitmap? = null,
        val artworkId: Int? = null,
        val connected: Boolean = false,
    ) {
        fun currentElapsedMillis(nowElapsedRealtimeMs: Long = SystemClock.elapsedRealtime()): Long? {
            val base = elapsedMillis ?: return null
            val extrapolated = if (playing && elapsedUpdatedAtMs > 0L && nowElapsedRealtimeMs >= elapsedUpdatedAtMs) {
                base + (nowElapsedRealtimeMs - elapsedUpdatedAtMs)
            } else {
                base
            }
            val cap = durationMillis?.takeIf { it > 0L }
            return if (cap != null) extrapolated.coerceIn(0L, cap) else extrapolated.coerceAtLeast(0L)
        }
    }

    private val uiListeners = java.util.concurrent.CopyOnWriteArrayList<(NowPlayingUiSnapshot) -> Unit>()

    fun addUiListener(listener: (NowPlayingUiSnapshot) -> Unit) {
        if (!uiListeners.contains(listener)) uiListeners.add(listener)
    }

    fun removeUiListener(listener: (NowPlayingUiSnapshot) -> Unit) {
        uiListeners.remove(listener)
    }

    @Synchronized
    fun uiSnapshot(): NowPlayingUiSnapshot = NowPlayingUiSnapshot(
        title = nowPlaying.title,
        artist = nowPlaying.artist,
        album = nowPlaying.album,
        sourceApp = nowPlaying.sourceApp,
        durationMillis = nowPlaying.durationMillis,
        elapsedMillis = nowPlaying.elapsedMillis,
        elapsedUpdatedAtMs = elapsedUpdatedAt,
        playing = nowPlaying.playing,
        artwork = artwork?.takeUnless { it.isRecycled },
        artworkId = nowPlaying.artworkTransferId,
        connected = controller != null && (activePhoneSession != null || CarPlayBackgroundSession.active),
    )

    private fun notifyUiListenersLocked() {
        if (uiListeners.isEmpty()) return
        val snapshot = uiSnapshot()
        mainHandler.post {
            for (listener in uiListeners) listener(snapshot)
        }
    }

    fun dispatchUiMediaCommand(index: Int): Boolean {
        val current = synchronized(this) { controller } ?: return false
        routeMediaKey(current, MediaKeyInput.ReceiverUi(index), index, "home-ui")
        return true
    }

    @Synchronized
    fun diagnosticReport(): String =
        "Android media session: controllerAttached=${controller != null} created=${session != null} " +
            "active=${session?.isActive == true} activation=$androidActivation connecting=${connectingPhoneSession != null} " +
            "mediaAudioActive=$mediaAudioActive focusHeld=$focusHeld " +
            "transientFocusInterrupted=$transientFocusInterrupted titlePresent=${!nowPlaying.title.isNullOrBlank()} " +
            "artistPresent=${!nowPlaying.artist.isNullOrBlank()} artworkDecoded=${artwork != null} " +
            "iphonePlaying=${nowPlaying.playing} elapsedMs=${nowPlaying.elapsedMillis} durationMs=${nowPlaying.durationMillis}\n" +
            "Media ownership: session=${ownership != null} held=${ownershipViewLocked().held} displaced=${presence.displaced}\n" +
            "CarPlay media dispatch since process start: attempts=$commandAttempts sent=$commandsSent last=[$lastCommand]\n" +
            "ECARX voice key: shortPressBroadcastRegistered=${voiceKeyReceiver != null}\n" +
            "HY input log: group=${hyLogGroup?.label ?: "off"} " +
            "readLogsGranted=${appContext?.checkSelfPermission(android.Manifest.permission.READ_LOGS) == PackageManager.PERMISSION_GRANTED}"

    private inline fun <T> locked(block: () -> T): T =
        try { synchronized(this, block) } finally { if (!Thread.holdsLock(this)) runDeferred() }

    private fun later(action: () -> Unit) { deferred.addLast(action) }

    private fun runDeferred() {
        while (true) (synchronized(this) { deferred.removeFirstOrNull() } ?: return)()
    }

    private fun sinkFor(expected: CarPlayController) =
        CarPlayBackgroundSession.snapshot()?.takeIf { it.controller === expected }?.sink

    fun attach(context: Context, next: CarPlayController): Unit = locked {
        if (controller !== next) releaseLocked(controller)
        if (controller !== next || artworkOwner == null) {
            outputMode = MediaSessionSettings.mode(context)
            externalSiriKey.reset()
            artworkOwner = artworkQueue.newSession()
        }
        appContext = context.applicationContext
        controller = next
        if (EcarxCapabilities.detect(context).identified) EnvironmentBroadcastDiagnostics.start(context)
        if (outputMode == MediaSessionMode.ECARX) beginMediaCenter(context, next)
        GeelyWheelKeys.start(context)
        next.playbackListener = { playing ->
            onIphonePlaying(next, playing)
        }
        next.nowPlayingListener = { update ->
            val facts = ownershipFacts(next)
            locked {
                if (controller === next) {
                    stepOwnershipLocked(next, "now-playing") {
                        it.nowPlaying(presence, update.playing, update.elapsedMillis, update.title, update.album, update.artist, facts)
                    }
                    onNowPlayingChanged(next)
                    val sameTrack = !albumTrackChanged(nowPlaying, update)
                    val nextArtworkUri = clusterArtworkUris[update.artworkTransferId]
                        ?: artworkUri.takeIf { sameTrack }
                    publishMediaCenter(update, nextArtworkUri, "metadata-received")
                }
            }
        }
        next.artworkListener = { id, bytes -> onArtworkChanged(next, id, bytes) }
        val retained = next.nowPlayingSnapshot()
        onNowPlayingChanged(next)
        next.matchingArtworkSnapshot(retained.artworkTransferId)?.let { onArtworkChanged(next, it.id, it.bytes) }
    }

    fun detach(expected: CarPlayController?): Unit = locked {
        if (expected == null || controller !== expected) return
        expected.playbackListener = null
        expected.nowPlayingListener = null
        expected.artworkListener = null
        controller = null
        GeelyWheelKeys.stop()
        releaseLocked(expected)
    }

    fun onMediaAudioChanged(active: Boolean) {
        val (owner, current) = synchronized(this) { artworkOwner to controller }
        if (owner == null) return
        mainHandler.post {
            val facts = current?.let(::ownershipFacts)
            locked {
                if (artworkOwner !== owner) return@locked
                updateLocked(active)
                if (current != null && facts != null) stepOwnershipLocked(current, if (active) "stream-started" else "stream-ended") {
                    if (active) it.mediaStreamStarted(presence, facts) else it.mediaStreamEnded(presence, facts)
                }
            }
        }
    }

    private fun onIphonePlaying(expected: CarPlayController, playing: Boolean) {
        MediaPowerDiagnostics.note("iPhone playing=$playing ${MediaPowerDiagnostics.screenState(appContext)}")
        if (!playing) return
        mainHandler.post {
            synchronized(this) {
                if (controller === expected && mediaAudioActive) regainFocusLocked(onIphonePlaybackResume = true)
            }
        }
    }

    private fun onNowPlayingChanged(expected: CarPlayController) {
        mainHandler.post {
            synchronized(this) {
                if (controller !== expected) return@synchronized
                val update = expected.nowPlayingSnapshot()
                val previousArtwork = artwork
                val previousArtworkUri = artworkUri
                val previousId = nowPlaying.artworkTransferId
                val nextId = update.artworkTransferId
                val trackChanged = albumTrackChanged(nowPlaying, update)
                if (trackChanged) {
                    if (previousId != null) {
                        ambientColorCache.remove(previousId)
                        if (previousId != nextId) {
                            artworkCache.remove(previousId)
                            clusterArtworkUris.remove(previousId)
                        }
                    }
                    artwork = artworkCache[nextId]
                    artworkUri = clusterArtworkUris[nextId]
                } else if (nextId != previousId) {
                    artworkCache[nextId]?.let { cached ->
                        artwork = cached
                        artworkUri = clusterArtworkUris[nextId]
                    }
                } else if (artwork == null && nextId != null) {
                    artwork = artworkCache[nextId]
                    artworkUri = clusterArtworkUris[nextId]
                }
                if (nowPlaying.elapsedMillis != update.elapsedMillis) elapsedUpdatedAt = SystemClock.elapsedRealtime()
                val metadataChanged = metadataChanged(nowPlaying, update) ||
                    artwork !== previousArtwork || artworkUri != previousArtworkUri
                nowPlaying = update
                val nextArtworkUri = artworkUri ?: clusterArtworkUris[update.artworkTransferId]
                publishMediaCenter(update, nextArtworkUri, "metadata-applied")
                updateInitialAlbumRecovery(expected)
                if (metadataChanged) {
                    session?.setMetadata(androidMetadata(update, artwork, artworkUri))
                }
                publishPlaybackStateLocked()
                publishHyDisplayLocked()
                notifyUiListenersLocked()
            }
        }
    }

    @Synchronized
    private fun onArtworkChanged(expected: CarPlayController, id: Int, bytes: ByteArray) {
        if (controller !== expected) return
        lastArtworkReceived = "id=$id bytes=${bytes.size} at=${diagnosticTimestamp()}"
        artworkOwner?.let { artworkQueue.submit(it, id, bytes) }
    }

    @Synchronized
    private fun onArtworkDecoded(expected: Any, id: Int, result: AmbientArtwork?) {
        val decoded = result?.bitmap
        if (artworkOwner !== expected) {
            decoded?.recycle()
            return
        }
        lastArtworkDecoded = "id=$id decoded=${decoded != null} width=${decoded?.width ?: 0} height=${decoded?.height ?: 0} pngBytes=${result?.png?.size ?: 0}"
        if (decoded == null) {
            Log.i(TAG, "artwork decode failed reference=$id; retaining cover")
            controller?.let(::updateInitialAlbumRecovery)
            return
        }
        clusterArtworkUris.remove(id)
        val uri = publishClusterArtwork(result.png)
        if (uri != null) {
            clusterArtworkUris[id] = uri
            while (clusterArtworkUris.size > MAX_CACHED_ARTWORK) clusterArtworkUris.remove(clusterArtworkUris.keys.first())
        }
        artworkCache.remove(id)
        artworkCache[id] = decoded
        ambientColorCache.remove(id)
        ambientColorCache[id] = result.color
        while (ambientColorCache.size > MAX_CACHED_ARTWORK) ambientColorCache.remove(ambientColorCache.keys.first())
        while (artworkCache.size > MAX_CACHED_ARTWORK) artworkCache.remove(artworkCache.keys.first())
        if (nowPlaying.artworkTransferId == id) {
            val artworkChanged = artwork !== decoded || artworkUri != uri
            artwork = decoded
            artworkUri = uri
            if (artworkChanged) {
                publishMediaCenter(nowPlaying, uri, "artwork-decoded")
                session?.setMetadata(androidMetadata(nowPlaying, artwork, artworkUri))
                publishHyDisplayLocked()
                notifyUiListenersLocked()
            }
            controller?.let(::updateInitialAlbumRecovery)
        }
    }

    private fun publishClusterArtwork(png: ByteArray): Uri? = runCatching {
        val server = clusterArtworkServer ?: ClusterArtworkServer().also { clusterArtworkServer = it }
        Uri.parse(server.publish(png))
    }.onFailure {
        lastClusterArtworkReport = "Cluster artwork HTTP: startup/publish failed=${it.javaClass.simpleName}"
        Log.w(TAG, "Cluster artwork HTTP handoff failed", it)
    }.getOrNull()

    @Synchronized
    fun artworkDiagnosticReport(): String =
        "Cluster artwork: ownerActive=${controller != null} received=[$lastArtworkReceived] decoded=[$lastArtworkDecoded]\n" +
            (clusterArtworkServer?.diagnosticReport() ?: lastClusterArtworkReport)

    private fun hasCurrentAlbumColor(): Boolean =

        nowPlaying.artworkTransferId?.let { ambientColorCache.containsKey(it) } == true

    private fun albumRecoveryEnabled(): Boolean = appContext != null

    private fun logAlbumRecoveryEvents(recovery: InitialAlbumRecovery) {
        recovery.takeEvents().forEach { Log.i(TAG, "album recovery=$it") }
        if (!recovery.timerPending) {
            initialAlbumRetry?.let(mainHandler::removeCallbacks)
            initialAlbumRetry = null
        }
    }

    private fun updateInitialAlbumRecovery(expected: CarPlayController) {
        val recovery = initialAlbumRecovery
        val schedule = recovery.observe(nowPlaying, hasCurrentAlbumColor(), ::albumRecoveryEnabled)
        logAlbumRecoveryEvents(recovery)
        if (!schedule) return
        initialAlbumRetry?.let(mainHandler::removeCallbacks)
        initialAlbumRetry = null
        val token = recovery.pendingToken
        Log.i(TAG, "album recovery=scheduled reference=${nowPlaying.artworkTransferId}")
        val retry = Runnable {
            synchronized(this) {
                if (controller !== expected || initialAlbumRecovery !== recovery) return@Runnable
                val begin = recovery.beginRequest(token, nowPlaying, hasCurrentAlbumColor(), ::albumRecoveryEnabled)
                logAlbumRecoveryEvents(recovery)
                if (!begin) return@Runnable
                artworkQueue.execute(Runnable { expected.refreshInitialNowPlaying(
                    stillNeeded = {
                        synchronized(this) {
                            val needed = controller === expected && initialAlbumRecovery === recovery &&
                                recovery.stillNeeded(token, nowPlaying, hasCurrentAlbumColor(), ::albumRecoveryEnabled)
                            if (initialAlbumRecovery === recovery) logAlbumRecoveryEvents(recovery)
                            needed
                        }
                    },
                    beforeSend = {
                        synchronized(this) {
                            val claimed = controller === expected && initialAlbumRecovery === recovery &&
                                recovery.claimSend(token, nowPlaying, hasCurrentAlbumColor(), ::albumRecoveryEnabled)
                            if (initialAlbumRecovery === recovery) logAlbumRecoveryEvents(recovery)
                            if (claimed) Log.i(TAG, "album recovery=requested reference=${nowPlaying.artworkTransferId}")
                            claimed
                        }
                    },
                    onFinished = { result ->
                        synchronized(this) {
                            if (controller === expected && initialAlbumRecovery === recovery) {
                                recovery.finished(token)
                                val state = when (result) {
                                    CarPlayController.InitialAlbumRefreshResult.SENT -> "sent"
                                    CarPlayController.InitialAlbumRefreshResult.FAILED -> "failed"
                                    else -> "skipped reason=${result.name.lowercase()}"
                                }
                                Log.i(TAG, "album recovery=$state")
                                logAlbumRecoveryEvents(recovery)
                            }
                        }
                    },
                ) })
            }
        }
        initialAlbumRetry = retry
        mainHandler.postDelayed(retry, 2000)
    }

    private fun regainFocusLocked() = regainFocusLocked(onIphonePlaybackResume = false)

    private fun regainFocusLocked(onIphonePlaybackResume: Boolean) {
        val request = focusRequest ?: return
        if (transientFocusInterrupted && !onIphonePlaybackResume) return
        if (focusHeld && !transientFocusInterrupted) return
        val audio = appContext?.getSystemService(AudioManager::class.java) ?: return
        focusHeld = request.request(audio) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (focusHeld) {
            transientFocusInterrupted = false
            forwardGrantedFocusLocked()
        }
        Log.i(TAG, "audio focus regained=$focusHeld")
    }

    private fun updateLocked(active: Boolean) {
        val context = appContext ?: return
        if (controller == null) return
        mediaAudioActive = active
        mainHandler.removeCallbacks(retryAndroidActivation)
        if ((active || activePhoneSession != null || connectingPhoneSession != null) && session == null) {
            if (outputMode == MediaSessionMode.ECARX || mediaCenterEngine.cleanForOtherBackend()) {
                start(context)
                androidActivation = "ACTIVE"
            } else {
                val cleanup = mediaCenterEngine.snapshot()
                val restartRequired = cleanup.uncertain && cleanup.phase == "CLEANUP_UNCERTAIN"
                androidActivation = when {
                    restartRequired -> "BLOCKED_ECARX_RESTART_REQUIRED"
                    cleanup.uncertain -> "BLOCKED_ECARX_CLEANUP_UNCERTAIN"
                    else -> "WAITING_ECARX_CLEANUP"
                }
                if (!restartRequired) mainHandler.postDelayed(retryAndroidActivation, 1_000L)
            }
        } else if (session == null) androidActivation = "IDLE"
        if (active) regainFocusLocked()
        publishPlaybackStateLocked()
        publishHyDisplayLocked()
    }

    private fun start(context: Context) {
        val expectedController = controller ?: return
        val rendererOwnsFocus = AirPlayPersistence.loadAudioFocusEnabled(context)
        val focusDisabled = outputMode == MediaSessionMode.ECARX || rendererOwnsFocus ||
            AirPlayPersistence.loadDisableMediaKeyAudioFocus(context)
        transientFocusInterrupted = false
        focusHeld = false
        if (focusDisabled) {
            focusOwner = null
            focusRequest = null
        } else {
            val owner = Any().also { focusOwner = it }
            focusEventRevision = 0L
            val request = AudioFocusRequestCompat(
                AudioManager.AUDIOFOCUS_GAIN,
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
                { change -> onFocusChanged(expectedController, owner, change) },
                mainHandler,
            )
            focusRequest = request
        }
        val currentSession = MediaSession(context, "CoPlay CarPlay")
        val expectedOwner = artworkOwner
        callback = CarPlayMediaCallback(
            notUsed = ::notUsed,
            acceptsHardwareKeys = outputMode == MediaSessionMode.ANDROID,
        ) { index, source, hardware ->
            val current = synchronized(this) {
                controller === expectedController && artworkOwner === expectedOwner &&
                    connectingPhoneSession == null && session != null
            }
            if (current) routeMediaKey(expectedController, MediaKeyInput.VehicleKey(index, hardware), index, source)
        }
        session = currentSession.apply {
            setCallback(callback, mainHandler)
            setMetadata(androidMetadata(nowPlaying, artwork, artworkUri))
            isActive = !ownershipViewLocked().held
        }
        Log.i(TAG, "media keys active focusDisabled=$focusDisabled rendererOwnsFocus=$rendererOwnsFocus")
        WheelKeyLog.note("media keys active focusDisabled=$focusDisabled rendererOwnsFocus=$rendererOwnsFocus")
    }

    private fun forwardGrantedFocusLocked() {
        val expectedController = controller ?: return
        val owner = focusOwner ?: return
        val revision = focusEventRevision
        mainHandler.post { onFocusChanged(expectedController, owner, AudioManager.AUDIOFOCUS_GAIN, revision) }
    }

    private fun onFocusChanged(expectedController: CarPlayController, owner: Any, change: Int,
        grantedRevision: Long? = null) {
        val current = synchronized(this) {
            if (controller !== expectedController || focusOwner !== owner ||
                (grantedRevision != null && grantedRevision != focusEventRevision)) false
            else {
                focusEventRevision += 1
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> {
                        focusHeld = false
                        transientFocusInterrupted = false
                    }
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> transientFocusInterrupted = true
                    AudioManager.AUDIOFOCUS_GAIN -> {
                        focusHeld = true
                        transientFocusInterrupted = false
                    }
                }
                true
            }
        }
        if (!current) return
        Log.i(TAG, "audio focus change=$change")
        MediaPowerDiagnostics.note("Audio focus change=$change iphonePlaying=${synchronized(this) { nowPlaying.playing }} " +
            MediaPowerDiagnostics.screenState(appContext))
        WheelKeyLog.note("media keys audio focus change=$change")
        val background = CarPlayBackgroundSession.snapshot()
        if (background?.controller === expectedController) background.sink.onMediaAudioFocusChanged(change)
    }

    private fun releaseLocked(released: CarPlayController?) {
        ownership?.let(mainHandler::removeCallbacksAndMessages)
        ownership = null
        released?.let { applyOwnershipLocked(it, null, MediaOwnership.end(presence), "session-end") }
        hyLogPrefs?.unregisterOnSharedPreferenceChangeListener(hyLogPreferenceChanged)
        hyLogPrefs = null
        refreshHyLogLocked()
        lastHyPress = -1L
        mainHandler.removeCallbacks(retryAndroidActivation)
        androidActivation = "IDLE"
        activePhoneSession = null
        connectingPhoneSession = null
        EnvironmentBroadcastDiagnostics.stop()
        releaseVoiceKeyLocked()
        endMediaCenter()
        outputMode = MediaSessionMode.ANDROID
        focusOwner = null
        artworkOwner = null
        initialAlbumRetry?.let(mainHandler::removeCallbacks)
        initialAlbumRetry = null
        initialAlbumRecovery = InitialAlbumRecovery()
        ambientColorCache.clear()
        artworkQueue.clear()
        session?.let {
            it.isActive = false
            it.release()
        }
        session = null
        callback = null
        lastHyPublication = null
        mediaAudioActive = false
        nowPlaying = CarPlayNowPlaying()
        publishMediaCenter(nowPlaying, reason = "clear")
        artwork = null
        artworkUri = null
        artworkCache.clear()
        clusterArtworkUris.clear()
        clusterArtworkServer?.let {
            it.close()
            lastClusterArtworkReport = it.diagnosticReport()
        }
        clusterArtworkServer = null
        focusRequest?.let { request -> appContext?.getSystemService(AudioManager::class.java)?.let(request::abandon) }
        focusRequest = null
        focusHeld = false
        transientFocusInterrupted = false
        notifyUiListenersLocked()
    }

    private fun publishPlaybackStateLocked() {
        val connecting = outputMode == MediaSessionMode.ANDROID && connectingPhoneSession != null && activePhoneSession == null
        val playing = if (nowPlaying.elapsedMillis != null || nowPlaying.title != null) {
            nowPlaying.playing
        } else {
            mediaAudioActive
        }
        session?.setPlaybackState(
            PlaybackState.Builder()
                .setActions(ACTIONS)
                .setState(
                    if (connecting) PlaybackState.STATE_CONNECTING else if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    nowPlaying.elapsedMillis ?: PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                    if (playing) 1f else 0f,
                    elapsedUpdatedAt,
                )
                .build(),
        )
    }

    private fun publishHyDisplayLocked() {
        if (outputMode != MediaSessionMode.ANDROID || session?.isActive != true) return
        val context = appContext ?: return
        if (!MediaSessionSettings.hyArtworkBroadcast(context)) {
            lastHyPublication = null
            return
        }
        val retained = controller?.nowPlayingSnapshot() ?: return
        if (metadataChanged(nowPlaying, retained) || nowPlaying.playing != retained.playing) return
        if (nowPlaying == CarPlayNowPlaying()) return
        val uri = artworkUri
        val publication = nowPlaying.copy(elapsedMillis = null, artworkTransferId = null) to uri
        if (lastHyPublication == publication) return
        lastHyPublication = publication
        HyMediaDisplay.publish(context, nowPlaying, uri)
    }

    private fun send(target: CarPlayController, index: Int, source: String) {
        val sent = target.sendMediaButton(index)
        synchronized(this) {
            commandAttempts++
            if (sent) commandsSent++
            lastCommand = "source=$source index=$index sent=$sent at=${diagnosticTimestamp()}"
        }
        Log.i(TAG, "media key $source -> CarPlay $index sent=$sent")
        MediaPowerDiagnostics.note("Media command source=$source index=$index sent=$sent " +
            "iphonePlaying=${synchronized(this) { nowPlaying.playing }}")
        WheelKeyLog.note("media key $source -> CarPlay $index sent=$sent")
    }

    private fun notUsed(source: String) {
        Log.i(TAG, "media key $source not used by CarPlay")
        WheelKeyLog.note("media key $source not used by CarPlay")
    }

    internal fun onVehicleKey(expected: CarPlayController?, index: Int, headUnitHandles: Boolean, source: String): MediaKeyRoute =
        routeMediaKey(expected, MediaKeyInput.VehicleKey(index, headUnitHandles), index, source)

    internal fun onSystemPause(): Boolean =
        routeMediaKey(null, MediaKeyInput.SystemPause, CarPlayMediaButton.PAUSE, "system-pause") == MediaKeyRoute.FORWARD

    private fun onMediaCenterKey(expected: CarPlayController, index: Int) {
        val input = when (index) {
            CarPlayMediaButton.PAUSE -> MediaKeyInput.HeadUnitPause
            CarPlayMediaButton.NEXT, CarPlayMediaButton.PREVIOUS -> MediaKeyInput.HeadUnitSkip
            else -> MediaKeyInput.HeadUnitPlay
        }
        routeMediaKey(expected, input, index, "mediacenter")
    }

    private fun routeMediaKey(expected: CarPlayController?, input: MediaKeyInput, index: Int, source: String): MediaKeyRoute {
        val current = expected ?: synchronized(this) { controller } ?: return MediaKeyRoute.DROP
        val sink = sinkFor(current)
        val headUnitKeys = usesMediaCenter()
        val entry = mediaCenterOwner
        val facts = MediaKeyFacts(
            headUnitKeys = headUnitKeys,
            headUnitRegistered = entry != null && entry.controller === current && mediaCenterEngine.ownsCallbacks(entry),
            schedulerSuspended = sink?.mediaPlaybackSuspended() == true,
            foreignMusic = headUnitKeys && input is MediaKeyInput.VehicleKey && foreignMusic(sink),
        )
        val now = SystemClock.elapsedRealtime()
        return locked {
            if (controller !== current) return@locked MediaKeyRoute.DROP
            val route = MediaOwnership.route(ownershipViewLocked(), input, facts)
            when (route) {
                MediaKeyRoute.FORWARD -> later { send(current, index, source) }
                MediaKeyRoute.DROP -> later { notRouted(source, index) }
                MediaKeyRoute.SELECT -> mediaCenterOwner?.let(mediaCenterEngine::select)
                MediaKeyRoute.RESUME_THEN_PLAY -> stepOwnershipLocked(current, "resume-$source") {
                    it.userResume(presence, OwnershipFacts(facts.schedulerSuspended, now))
                }
            }
            route
        }
    }

    private fun foreignMusic(sink: AndroidMediaSink?): Boolean {
        val audio = synchronized(this) { appContext }?.getSystemService(AudioManager::class.java) ?: return false
        return audio.isMusicActive && sink?.hasMediaAudio() != true
    }

    private fun notRouted(source: String, index: Int) {
        Log.i(TAG, "media key $source index=$index dropped")
        WheelKeyLog.note("media key $source index=$index dropped")
    }

    fun onMediaFocusLost(expected: CarPlayController): Boolean = mainHandler.post {
        val facts = ownershipFacts(expected)
        locked { stepOwnershipLocked(expected, "focus-lost") { it.focusLost(presence, facts) } }
    }

    fun onOutputAttached(sink: AndroidMediaSink) {
        if (synchronized(this) { MediaOwnership.outputAttached(presence) }.suspendOutput) sink.suspendMediaOutput()
    }

    fun onUserExit() {
        synchronized(this) { presence.userExit() }
    }

    private fun ownershipFacts(expected: CarPlayController) =
        OwnershipFacts(sinkFor(expected)?.mediaPlaybackSuspended() == true, SystemClock.elapsedRealtime())

    private fun ownershipViewLocked(): OwnershipView = OwnershipView.capture(ownership, presence)

    private inline fun stepOwnershipLocked(expected: CarPlayController, reason: String, event: (MediaOwnership) -> OwnershipEffects) {
        val owner = ownership?.takeIf { controller === expected } ?: return
        applyOwnershipLocked(expected, owner, event(owner), reason)
    }

    private fun applyOwnershipLocked(expected: CarPlayController, owner: MediaOwnership?, effects: OwnershipEffects, reason: String) {
        if (effects == OwnershipEffects()) return
        Log.i(TAG, "media ownership reason=$reason $effects displaced=${presence.displaced}")
        MediaPowerDiagnostics.note("Media ownership reason=$reason pause=${effects.sendPause} play=${effects.sendPlay} " +
            "yield=${effects.yieldSource} reclaim=${effects.reclaim} displaced=${presence.displaced}")
        if (owner != null) effects.schedule?.let { scheduleOwnershipTimer(expected, owner, it) }
        if (effects.reclaim) mediaCenterOwner?.let(mediaCenterEngine::reclaim)
        if (effects.yieldSource || effects.reclaim || effects.presenceChanged) {
            session?.isActive = !ownershipViewLocked().held
            publishMediaCenter(nowPlaying, artworkUri, "ownership")
        }
        if (effects.suspendOutput) later { sinkFor(expected)?.suspendMediaOutput() }
        if (effects.sessionReset) later { sinkFor(expected)?.onMediaSessionReset() }
        if (effects.resumeOutput) later { sinkFor(expected)?.onMediaPlaybackResumed() }
        if (effects.sendPause) later { send(expected, CarPlayMediaButton.PAUSE, "ownership-$reason") }
        if (effects.sendPlay) later { send(expected, CarPlayMediaButton.PLAY, "ownership-$reason") }
    }

    private fun scheduleOwnershipTimer(expected: CarPlayController, owner: MediaOwnership, schedule: OwnershipSchedule) {
        mainHandler.postAtTime({
            val facts = ownershipFacts(expected)
            locked {
                if (ownership === owner) stepOwnershipLocked(expected, "timer") {
                    it.timer(presence, schedule.timer, schedule.generation, facts)
                }
            }
        }, owner, SystemClock.uptimeMillis() + schedule.delayMillis)
    }

    private val externalSiriKey = WheelSiriKey()
    private var voiceKeyReceiver: BroadcastReceiver? = null
    private var voiceKeySession: AirPlaySession? = null
    private var delayedVoiceSiri: Runnable? = null

    internal fun onSessionConnecting(expected: CarPlayController, candidate: AirPlaySession): Unit = locked {
        if (controller !== expected || outputMode != MediaSessionMode.ANDROID || activePhoneSession != null) return
        val context = appContext ?: return
        if (artworkOwner == null) attach(context, expected)
        connectingPhoneSession = candidate
        updateLocked(false)
    }

    internal fun onSessionActive(expected: CarPlayController, session: AirPlaySession) {
        val facts = ownershipFacts(expected)
        locked { sessionActiveLocked(expected, session, facts) }
    }

    private fun sessionActiveLocked(expected: CarPlayController, session: AirPlaySession, facts: OwnershipFacts) {
        if (controller !== expected || expected.activeAirPlaySession() !== session) return
        val context = appContext ?: return
        connectingPhoneSession = null
        if (activePhoneSession !== session) {
            if (activePhoneSession != null) releaseLocked(controller)
            if (artworkOwner == null) attach(context, expected)
            activePhoneSession = session
            val (owner, effects) = MediaOwnership.start(presence, facts)
            ownership = owner
            applyOwnershipLocked(expected, owner, effects, "session-start")
            if (outputMode == MediaSessionMode.ANDROID && Build.VERSION.SDK_INT == 28) {
                hyLogPrefs = context.getSharedPreferences(MediaSessionSettings.PREFS, Context.MODE_PRIVATE)
                hyLogPrefs?.registerOnSharedPreferenceChangeListener(hyLogPreferenceChanged)
                refreshHyLogLocked()
            }
        }
        updateLocked(mediaAudioActive)
        notifyUiListenersLocked()
        if (outputMode == MediaSessionMode.ECARX) publishMediaCenter(nowPlaying, artworkUri, "session-active")
        if (voiceKeySession === session) return
        releaseVoiceKeyLocked()
        if (!usesMediaCenter() || !EcarxCapabilities.detect(context).identified) return
        voiceKeySession = session
        externalSiriKey.reset()
        val ownedPress = MediaSessionSettings.voiceKeyPress(context)
        voiceKeyReceiver = runCatching {
            EcarxKeyBroadcasts.registerVoice(
                context,
                takesPress = { MediaSessionSettings.wheelSiriEnabled(context) &&
                    it == MediaSessionSettings.voiceKeyPress(context).type },
                shouldHandle = {
                    synchronized(this) {
                        val eligible = MediaSessionSettings.wheelSiriEnabled(context) &&
                            controller === expected && voiceKeySession === session &&
                            expected.activeAirPlaySession() === session && !inCall(context)
                        if (!eligible) {
                            externalSiriKey.reset()
                            delayedVoiceSiri?.let(mainHandler::removeCallbacks)
                            delayedVoiceSiri = null
                        }
                        eligible
                    }
                },
            ) { ordered ->
                synchronized(this) {
                    val press = MediaSessionSettings.voiceKeyPress(context).name.lowercase()
                    if (!ordered) {
                        WheelKeyLog.note("ECARX voice $press press ordered=false queued=false")
                        return@synchronized
                    }
                    val assignedVoice = WheelZoomSettings.key(context, WheelZoomSettings.Role.SIRI)?.takeIf {
                        WheelZoomSettings.siriKey(context) && CarPlayMediaButton.opensSiri(it.code)
                    }
                    if (assignedVoice != null && WheelZoomSettings.siriDoublePress(context)) {
                        val interval = WheelZoomSettings.siriDoublePressIntervalMillis(context)
                        val action = externalSiriKey.onDoublePress(SystemClock.uptimeMillis(), interval.toLong())
                        if (action == WheelSiriKey.DoublePressAction.CONFIRMED) {
                            val delay = WheelZoomSettings.siriTriggerDelayMillis(context)
                            delayedVoiceSiri?.let(mainHandler::removeCallbacks)
                            val request = Runnable {
                                synchronized(this) delayed@{
                                    delayedVoiceSiri = null
                                    if (!MediaSessionSettings.wheelSiriEnabled(context) ||
                                        controller !== expected || voiceKeySession !== session ||
                                        expected.activeAirPlaySession() !== session || inCall(context) ||
                                        !WheelZoomSettings.isSiriKey(context, assignedVoice) ||
                                        !WheelZoomSettings.siriDoublePress(context)) return@delayed
                                    val queued = expected.requestSiri()
                                    WheelKeyLog.note("ECARX voice double press queued=$queued intervalMs=$interval delayMs=$delay")
                                }
                            }
                            delayedVoiceSiri = request
                            mainHandler.postDelayed(request, delay.toLong())
                        }
                        WheelKeyLog.note("ECARX voice double press action=$action")
                    } else {
                        delayedVoiceSiri?.let(mainHandler::removeCallbacks)
                        delayedVoiceSiri = null
                        val queued = externalSiriKey.opens(SystemClock.uptimeMillis()) && expected.requestSiri()
                        WheelKeyLog.note("ECARX voice $press press ordered=true queued=$queued")
                    }
                }
            }
        }.onFailure {
            WheelKeyLog.note("ECARX voice registration failed=${it.javaClass.simpleName}")
        }.getOrNull()
        if (voiceKeyReceiver == null) voiceKeySession = null
        WheelKeyLog.note("ECARX voice press registered=${voiceKeyReceiver != null} " +
            "owning=${ownedPress.name.lowercase()} priority=${Int.MAX_VALUE}")
    }

    internal fun onSessionEnded(session: AirPlaySession): Unit = locked {
        if (activePhoneSession === session || connectingPhoneSession === session) releaseLocked(controller)
        else if (voiceKeySession === session) releaseVoiceKeyLocked()
    }

    @Synchronized
    internal fun ecarxVoiceKeyActive(): Boolean = voiceKeyReceiver != null

    private fun releaseVoiceKeyLocked() {
        delayedVoiceSiri?.let(mainHandler::removeCallbacks)
        delayedVoiceSiri = null
        externalSiriKey.reset()
        voiceKeyReceiver?.let { receiver ->
            runCatching { appContext?.unregisterReceiver(receiver) }
                .onSuccess { WheelKeyLog.note("ECARX voice short press unregistered") }
                .onFailure { WheelKeyLog.note("ECARX voice unregister failed=${it.javaClass.simpleName}") }
        }
        voiceKeyReceiver = null
        voiceKeySession = null
    }

    @Synchronized
    internal fun onExternalSiriKey(keyCode: Int = CarPlayMediaButton.ECARX_VOICE_200231): Boolean {
        if (appContext?.let(::shouldHandleSiriKey) != true) return false
        if (voiceKeyReceiver != null && CarPlayMediaButton.opensSiri(keyCode)) return false
        return requestSiriFromAction()
    }

    private fun refreshHyLogLocked() {
        val context = appContext ?: return
        val group = if (hyLogPrefs != null && MediaSessionSettings.wheelSiriEnabled(context) &&
            context.checkSelfPermission(android.Manifest.permission.READ_LOGS) == PackageManager.PERMISSION_GRANTED)
            MediaSessionSettings.hySiriKey(context) else null
        if (group == hyLogGroup) return
        hyLog?.destroy()
        hyLog = null
        hyLogGroup = null
        if (group == null) return
        try {
            hyLog = HySiriInputLog.start(group) { source, time ->
                synchronized(this) {
                    if (hyLog === source && controller?.activeAirPlaySession() === activePhoneSession &&
                        MediaSessionSettings.wheelSiriEnabled(context) && MediaSessionSettings.hySiriKey(context) == group) {
                        val sent = requestHySiriPress(time)
                        WheelKeyLog.note("HY background Siri group=${group.label} sent=$sent")
                    }
                }
            }
            hyLogGroup = group
        } catch (failure: java.io.IOException) {
            WheelKeyLog.note("HY background input log unavailable: ${failure.javaClass.simpleName}")
        }
    }

    @Synchronized
    private fun requestHySiriPress(time: Long): Boolean {
        if (time > 0) {
            if (time <= lastHyPress) return false
            lastHyPress = time
        }
        return requestSiriFromAction()
    }

    internal fun handleHySiriKey(event: KeyEvent, keys: HySiriKeys): Boolean? {
        val context = appContext ?: return null
        return keys.handle(context, event,
            enabled = outputMode == MediaSessionMode.ANDROID && MediaSessionSettings.wheelSiriEnabled(context) &&
                controller?.activeAirPlaySession() != null,
            calling = inCall(context)) { requestHySiriPress(event.eventTime) }
    }

    @Synchronized
    internal fun requestSiriFromAction(): Boolean {
        val active = controller ?: return false
        if (active.activeAirPlaySession() == null) return false
        if (appContext?.let(::inCall) == true) return false
        if (!externalSiriKey.opens(android.os.SystemClock.uptimeMillis())) return false
        return runCatching { active.requestSiri() }.getOrDefault(false)
    }

    private var callback: CarPlayMediaCallback? = null

    internal fun metadataChanged(previous: CarPlayNowPlaying, next: CarPlayNowPlaying): Boolean =
        previous.copy(elapsedMillis = null, playing = false, artworkTransferId = null) !=
            next.copy(elapsedMillis = null, playing = false, artworkTransferId = null)

    internal fun androidMetadata(info: CarPlayNowPlaying, artwork: Bitmap? = null, artworkUri: Uri? = null): MediaMetadata =
        MediaMetadata.Builder().apply {
            info.title?.let {
                putString(MediaMetadata.METADATA_KEY_TITLE, it)
                putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, it)
            }
            info.artist?.let {
                putString(MediaMetadata.METADATA_KEY_ARTIST, it)
                putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, it)
            }
            info.album?.let { putString(MediaMetadata.METADATA_KEY_ALBUM, it) }
            info.durationMillis?.let { putLong(MediaMetadata.METADATA_KEY_DURATION, it) }
            info.sourceApp?.let { putString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION, it) }
            artwork?.let {
                putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it)
                putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, it)
            }
            artworkUri?.toString()?.let {
                putString(MediaMetadata.METADATA_KEY_ART_URI, it)
                putString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI, it)
                putString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI, it)
            }
        }.build()

    private data class AmbientArtwork(val bitmap: Bitmap, val color: Int?, val png: ByteArray)

    private fun decodeAmbientArtwork(bytes: ByteArray): AmbientArtwork? {
        val bitmap = decodeArtwork(bytes) ?: return null
        val png = java.io.ByteArrayOutputStream().use { output ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                bitmap.recycle()
                return null
            }
            output.toByteArray()
        }
        return AmbientArtwork(bitmap, null, png)
    }

    private fun decodeArtwork(bytes: ByteArray): Bitmap? {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..MAX_ARTWORK_SOURCE_DIMENSION ||
            bounds.outHeight !in 1..MAX_ARTWORK_SOURCE_DIMENSION
        ) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_ARTWORK_DIMENSION * 2) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: return null
        return squareArtwork(decoded).also { square -> if (square !== decoded) decoded.recycle() }
    }

    internal fun squareArtwork(source: Bitmap): Bitmap {
        val largest = maxOf(source.width, source.height)
        if (source.width == source.height && largest <= MAX_ARTWORK_DIMENSION) return source
        val side = minOf(largest, MAX_ARTWORK_DIMENSION)
        val scale = side.toFloat() / largest
        val width = (source.width * scale).roundToInt().coerceAtLeast(1)
        val height = (source.height * scale).roundToInt().coerceAtLeast(1)
        val left = (side - width) / 2
        val top = (side - height) / 2
        return Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).also { square ->
            Canvas(square).drawBitmap(
                source,
                null,
                Rect(left, top, left + width, top + height),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
        }
    }

    private const val MAX_ARTWORK_DIMENSION = 384
    private const val MAX_ARTWORK_SOURCE_DIMENSION = 8_192
    private const val MAX_CACHED_ARTWORK = 4
    private val mediaCenterLock = Any()
    private var lastMediaPublication: CarPlayNowPlaying? = null
    private var lastMediaArtwork: Uri? = null
    private var mediaPublicationCount = 0L
    private var mediaProgressOnlyCount = 0L
    private val mediaPublicationEvents = ArrayDeque<String>()
    private data class MediaCenterOwner(val context: Context, val controller: CarPlayController)
    @Volatile private var mediaCenterOwner: MediaCenterOwner? = null
    private val mediaCenterMain = Handler(Looper.getMainLooper())
    private val mediaCenterWorker = Executors.newSingleThreadExecutor { Thread(it, "carplay-mediacenter").apply { isDaemon = true } }
    private val mediaCenterTimer = Executors.newSingleThreadScheduledExecutor { Thread(it, "carplay-mediacenter-watch").apply { isDaemon = true } }
    private val mediaCenterEngine = MediaCenterSessionEngine(mediaCenterWorker, { identity, valid ->
        val entry = identity as MediaCenterOwner
        EcarxMediaCenterTransport(entry.context, { command -> dispatchMediaCenter(entry, command) }, valid)
    })
    private var mediaCenterTicking = false

    private fun beginMediaCenter(context: Context, controller: CarPlayController): Unit = synchronized(mediaCenterLock) {
        endMediaCenter()
        val entry = MediaCenterOwner(context.applicationContext, controller)
        mediaCenterOwner = entry
        lastMediaPublication = null
        lastMediaArtwork = null
        if (!mediaCenterTicking) {
            mediaCenterTicking = true
            mediaCenterTimer.scheduleAtFixedRate({ mediaCenterEngine.tick() }, 1, 1, TimeUnit.SECONDS)
        }
    }

    private fun endMediaCenter(): Unit = synchronized(mediaCenterLock) {
        val previous = mediaCenterOwner ?: return@synchronized
        val event = "elapsedMs=${SystemClock.elapsedRealtime()} reason=owner-stop artwork=${lastMediaArtwork != null}->false"
        while (mediaPublicationEvents.size >= 32) mediaPublicationEvents.removeFirst()
        mediaPublicationEvents.addLast(event)
        Log.i(TAG, "ECARX media request $event")
        mediaCenterOwner = null
        mediaCenterEngine.stop(previous)
    }

    private fun publishMediaCenter(now: CarPlayNowPlaying, artwork: Uri? = null, reason: String = "metadata") {
        val view = ownershipView()
        synchronized(mediaCenterLock) { publishMediaCenter(now, artwork, reason, view) }
    }

    private fun publishMediaCenter(now: CarPlayNowPlaying, artwork: Uri?, reason: String, view: OwnershipView) {
        val entry = mediaCenterOwner ?: return
        val publication = now.copy(artworkTransferId = null)
        val previous = lastMediaPublication
        val trackChanged = previous != null && albumTrackChanged(previous, publication)
        val artworkChanged = artwork != lastMediaArtwork
        mediaPublicationCount++
        if (previous != null && !metadataChanged(previous, publication) && previous.playing == publication.playing &&
            !artworkChanged && previous.elapsedMillis != publication.elapsedMillis) {
            mediaProgressOnlyCount++
        }
        if (previous == null || trackChanged || artworkChanged || reason == "clear") {
            val event = "elapsedMs=${SystemClock.elapsedRealtime()} reason=$reason trackChanged=$trackChanged " +
                "reference=${now.artworkTransferId ?: -1} artwork=${lastMediaArtwork != null}->${artwork != null} " +
                "uriChanged=$artworkChanged playing=${now.playing}"
            while (mediaPublicationEvents.size >= 32) mediaPublicationEvents.removeFirst()
            mediaPublicationEvents.addLast(event)
            Log.i(TAG, "ECARX media request $event")
        }
        lastMediaPublication = publication
        lastMediaArtwork = artwork
        mediaCenterEngine.update(MediaCenterSessionEngine.Desired(entry, now, artwork, view) {
            mediaCenterOwner === entry && outputMode == MediaSessionMode.ECARX &&
                CarPlayBackgroundSession.active &&
                CarPlayBackgroundSession.snapshot()?.controller === entry.controller
        })
    }

    internal fun usesMediaCenter(): Boolean = outputMode == MediaSessionMode.ECARX

    internal fun reselectMediaSource(complete: (Boolean?) -> Unit) {
        val entry = mediaCenterOwner ?: return complete(null)
        val sink = sinkFor(entry.controller) ?: return complete(null)
        fun record(stage: String) {
            MediaPowerDiagnostics.note("Audio reselect $stage ${AudioDiagnosticSnapshot.levels(entry.context)}")
            sink.audioStateReport("\n").lineSequence().forEach {
                MediaPowerDiagnostics.note("Audio reselect $stage $it")
            }
        }
        mediaCenterEngine.reselect(entry, ready = {
            record("before")
            sink.canReselectMediaSource() && !ownershipView().held && !inCall(entry.context)
        }) { accepted ->
            MediaPowerDiagnostics.note("Audio reselect requestPlay=${accepted ?: "unavailable"} " +
                "phase=${mediaCenterEngine.snapshot().phase} confirmedByHardware=unknown")
            mainHandler.post { complete(accepted) }
            if (accepted != null) mediaCenterTimer.schedule({
                if (mediaCenterOwner === entry && sinkFor(entry.controller) === sink) record("after")
            }, 6, TimeUnit.SECONDS)
        }
    }

    internal fun ownershipView(): OwnershipView = synchronized(this) { ownershipViewLocked() }

    internal fun shouldHandleSiriKey(context: Context): Boolean =
        MediaSessionSettings.wheelSiriEnabled(context) &&
            (outputMode != MediaSessionMode.ANDROID || !EcarxCapabilities.detect(context).identified)

    private fun dispatchMediaCenter(entry: MediaCenterOwner, command: Int): Boolean {
        if (mediaCenterOwner !== entry || !mediaCenterEngine.ownsCallbacks(entry)) return false
        if (command == EcarxMediaCenterTransport.SELECT_SOURCE && !mediaCenterEngine.canSelect(entry)) return false
        mediaCenterMain.post {
            if (mediaCenterOwner !== entry || !mediaCenterEngine.ownsCallbacks(entry)) return@post
            if (command == EcarxMediaCenterTransport.SELECT_SOURCE) {
                routeMediaKey(entry.controller, MediaKeyInput.HeadUnitSourceSelect, command, "mediacenter-select")
            } else onMediaCenterKey(entry.controller, command)
        }
        return true
    }

    fun mediaCenterDiagnosticReport(): String = synchronized(mediaCenterLock) {
        val current = mediaCenterOwner
        val state = mediaCenterEngine.snapshot()
        "ECARX MediaCenter session=${if (current == null) "NO_SESSION" else "ACTIVE"} " +
            "phase=${state.phase} reason=${state.detail} registered=${state.registered} " +
            "playbackAccepted=${state.accepted} playClaimed=${state.claimed} artworkSupported=${state.artworkSupported} uncertain=${state.uncertain}\n" +
            "Media output active=$outputMode saved=${appContext?.let(MediaSessionSettings::mode)}\n" +
            "ECARX media requests=$mediaPublicationCount progressOnly=$mediaProgressOnlyCount (requests may coalesce)\n" +
            mediaPublicationEvents.joinToString("\n") + "\n" + EnvironmentBroadcastDiagnostics.report()
    }
}

internal class CarPlayMediaCallback(
    private val notUsed: (source: String) -> Unit = {},
    private val acceptsHardwareKeys: Boolean = true,
    private val send: (index: Int, source: String, hardware: Boolean) -> Unit,
) : MediaSession.Callback() {
    override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
        if (!acceptsHardwareKeys) return false
        @Suppress("DEPRECATION")
        val event = mediaButtonIntent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
        val press = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        val index = CarPlayMediaButton.forKeyCode(event.keyCode)
        if (index == null) {
            if (press) notUsed(KeyEvent.keyCodeToString(event.keyCode))
            return super.onMediaButtonEvent(mediaButtonIntent)
        }
        if (press) send(index, KeyEvent.keyCodeToString(event.keyCode), true)
        return true
    }

    override fun onPlay() = send(CarPlayMediaButton.PLAY, "play", false)
    override fun onPause() = send(CarPlayMediaButton.PAUSE, "pause", false)
    override fun onSkipToNext() = send(CarPlayMediaButton.NEXT, "next", false)
    override fun onSkipToPrevious() = send(CarPlayMediaButton.PREVIOUS, "previous", false)

}
