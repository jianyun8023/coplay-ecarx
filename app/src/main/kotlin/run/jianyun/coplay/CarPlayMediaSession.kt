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
import run.jianyun.coplay.hud.EcarxCapabilities
import run.jianyun.coplay.hud.EcarxKeyBroadcasts
import run.jianyun.coplay.compat.AudioFocusRequestCompat
import run.jianyun.coplay.media.CarPlayNowPlaying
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
    private var mediaPublicationSuspended = false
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
        val hasController = synchronized(this) { controller != null }
        if (!hasController) return false
        send(index, "home-ui")
        return true
    }

    @Synchronized
    fun diagnosticReport(): String =
        "Android media session: controllerAttached=${controller != null} created=${session != null} " +
            "active=${session?.isActive == true} activation=$androidActivation connecting=${connectingPhoneSession != null} " +
            "mediaAudioActive=$mediaAudioActive focusHeld=$focusHeld mediaPublicationSuspended=$mediaPublicationSuspended " +
            "transientFocusInterrupted=$transientFocusInterrupted titlePresent=${!nowPlaying.title.isNullOrBlank()} " +
            "artistPresent=${!nowPlaying.artist.isNullOrBlank()} artworkDecoded=${artwork != null} " +
            "iphonePlaying=${nowPlaying.playing} elapsedMs=${nowPlaying.elapsedMillis} durationMs=${nowPlaying.durationMillis}\n" +
            "CarPlay media dispatch since process start: attempts=$commandAttempts sent=$commandsSent last=[$lastCommand]\n" +
            "ECARX voice key: shortPressBroadcastRegistered=${voiceKeyReceiver != null}\n" +
            "HY input log: group=${hyLogGroup?.label ?: "off"} " +
            "readLogsGranted=${appContext?.checkSelfPermission(android.Manifest.permission.READ_LOGS) == PackageManager.PERMISSION_GRANTED}"

    @Synchronized
    fun attach(context: Context, next: CarPlayController) {
        if (controller !== next) releaseLocked()
        if (controller !== next || artworkOwner == null) {
            outputMode = MediaSessionSettings.mode(context)
            externalSiriKey.reset()
            artworkOwner = artworkQueue.newSession()
        }
        appContext = context.applicationContext
        controller = next
        if (EcarxCapabilities.detect(context).identified) EnvironmentBroadcastDiagnostics.start(context)
        if (outputMode == MediaSessionMode.ECARX && !mediaPublicationSuspended) beginMediaCenter(context, next)
        GeelyWheelKeys.start(context)
        next.playbackListener = { playing ->
            onIphonePlaying(next, playing)
        }
        next.nowPlayingListener = { update ->
            synchronized(this) {
                if (controller === next) {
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

    @Synchronized
    fun detach(expected: CarPlayController?) {
        if (expected == null || controller !== expected) return
        expected.playbackListener = null
        expected.nowPlayingListener = null
        expected.artworkListener = null
        controller = null
        GeelyWheelKeys.stop()
        releaseLocked()
    }

    fun onMediaAudioChanged(active: Boolean) {
        val owner = synchronized(this) { artworkOwner } ?: return
        mainHandler.post { synchronized(this) { if (artworkOwner === owner) updateLocked(active) } }
    }

    @Synchronized
    fun onRendererMediaFocusChanged(expected: CarPlayController, granted: Boolean) {
        val suspended = !granted
        if (controller !== expected || mediaPublicationSuspended == suspended) return
        mediaPublicationSuspended = suspended
        if (suspended) {
            endMediaCenter(clearMetadata = false)
            session?.isActive = false
            androidActivation = "SUSPENDED_FOCUS_LOSS"
            lastHyPublication = null
            return
        }
        if (outputMode == MediaSessionMode.ECARX) appContext?.let { beginMediaCenter(it, expected) }
        applyNowPlayingLocked(expected, forceMetadata = true)
        session?.let {
            it.isActive = true
            androidActivation = "ACTIVE"
        }
        updateLocked(mediaAudioActive)
    }

    private fun onIphonePlaying(expected: CarPlayController, playing: Boolean) {
        MediaPowerDiagnostics.note("iPhone playing=$playing ${MediaPowerDiagnostics.screenState(appContext)}")
        if (!playing) return
        val background = CarPlayBackgroundSession.snapshot()
        if (background?.controller === expected) background.sink.onMediaPlaybackResumed()
        mainHandler.post {
            synchronized(this) {
                if (controller === expected && mediaAudioActive) regainFocusLocked(onIphonePlaybackResume = true)
            }
        }
    }

    private fun onNowPlayingChanged(expected: CarPlayController) {
        mainHandler.post {
            synchronized(this) {
                if (controller === expected) applyNowPlayingLocked(expected)
            }
        }
    }

    private fun applyNowPlayingLocked(expected: CarPlayController, forceMetadata: Boolean = false) {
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
        val metadataChanged = metadataChanged(nowPlaying, update) || artwork !== previousArtwork || artworkUri != previousArtworkUri
        nowPlaying = update
        val nextArtworkUri = artworkUri ?: clusterArtworkUris[nextId]
        publishMediaCenter(update, nextArtworkUri, if (forceMetadata) "focus-granted" else "metadata-applied")
        updateInitialAlbumRecovery(expected)
        if (metadataChanged || forceMetadata) publishAndroidMetadataLocked()
        publishPlaybackStateLocked()
        publishHyDisplayLocked()
        notifyUiListenersLocked()
    }

    @Synchronized
    private fun onArtworkChanged(expected: CarPlayController, id: Int, bytes: ByteArray) {
        if (controller !== expected) return
        lastArtworkReceived = "id=$id bytes=${bytes.size} atEpochMs=${System.currentTimeMillis()}"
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
                val retained = controller?.nowPlayingSnapshot()
                if (!mediaPublicationSuspended && retained?.artworkTransferId == id &&
                    !albumTrackChanged(nowPlaying, retained)) {
                    publishMediaCenter(retained, uri, "artwork-decoded")
                    publishAndroidMetadataLocked()
                    publishHyDisplayLocked()
                }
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
        if (mediaPublicationSuspended) return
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
            hardwareKeysEnabled = { !isMediaCenterActive(expectedController) },
        ) { index, source ->
            synchronized(this) {
                if (controller === expectedController && artworkOwner === expectedOwner &&
                    connectingPhoneSession == null && session != null) send(index, source)
            }
        }
        session = currentSession
        currentSession.setCallback(callback, mainHandler)
        publishAndroidMetadataLocked()
        currentSession.isActive = true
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

    private fun releaseLocked() {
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
        mediaPublicationSuspended = false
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

    private fun publishAndroidMetadataLocked() {
        if (mediaPublicationSuspended) return
        session?.setMetadata(androidMetadata(nowPlaying, artwork, artworkUri))
    }

    private fun publishPlaybackStateLocked() {
        if (mediaPublicationSuspended) return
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

    private fun send(index: Int, source: String) {
        val sent = synchronized(this) { controller }?.sendMediaButton(index) ?: false
        synchronized(this) {
            commandAttempts++
            if (sent) commandsSent++
            lastCommand = "source=$source index=$index sent=$sent atEpochMs=${System.currentTimeMillis()}"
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

    internal fun onExternalMediaKey(index: Int) {
        if (managesVehicleKeys() && !isMediaCenterActive()) send(index, "geely-wheel")
    }

    private fun onMediaCenterKey(expected: CarPlayController, index: Int) {
        if (synchronized(this) { controller === expected }) send(index, "mediacenter")
    }

    private val externalSiriKey = WheelSiriKey()
    private var voiceKeyReceiver: BroadcastReceiver? = null
    private var voiceKeySession: AirPlaySession? = null
    private var delayedVoiceSiri: Runnable? = null

    @Synchronized
    internal fun onSessionConnecting(expected: CarPlayController, candidate: AirPlaySession) {
        if (controller !== expected || outputMode != MediaSessionMode.ANDROID || activePhoneSession != null) return
        val context = appContext ?: return
        if (artworkOwner == null) attach(context, expected)
        connectingPhoneSession = candidate
        updateLocked(false)
    }

    @Synchronized
    internal fun onSessionActive(expected: CarPlayController, session: AirPlaySession) {
        if (controller !== expected || expected.activeAirPlaySession() !== session) return
        val context = appContext ?: return
        connectingPhoneSession = null
        if (activePhoneSession !== session) {
            if (activePhoneSession != null) releaseLocked()
            if (artworkOwner == null) attach(context, expected)
            activePhoneSession = session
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
        if (!managesVehicleKeys() || !EcarxCapabilities.detect(context).identified) return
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

    @Synchronized
    internal fun onSessionEnded(session: AirPlaySession) {
        if (activePhoneSession === session || connectingPhoneSession === session) releaseLocked()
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
    private class MediaCenterOwner(val context: Context, val controller: CarPlayController) {
        @Volatile var clearMetadataOnStop = true
    }
    @Volatile private var mediaCenterOwner: MediaCenterOwner? = null
    private val mediaCenterMain = Handler(Looper.getMainLooper())
    private val mediaCenterWorker = Executors.newSingleThreadExecutor { Thread(it, "carplay-mediacenter").apply { isDaemon = true } }
    private val mediaCenterTimer = Executors.newSingleThreadScheduledExecutor { Thread(it, "carplay-mediacenter-watch").apply { isDaemon = true } }
    private val mediaCenterEngine = MediaCenterSessionEngine(mediaCenterWorker, { identity, valid ->
        val entry = identity as MediaCenterOwner
        EcarxMediaCenterTransport(entry.context, { command -> dispatchMediaCenter(entry, command) }, valid)
    }, clearMetadataOnStop = { (it as MediaCenterOwner).clearMetadataOnStop })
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

    private fun endMediaCenter(clearMetadata: Boolean = true): Unit = synchronized(mediaCenterLock) {
        val previous = mediaCenterOwner ?: return@synchronized
        previous.clearMetadataOnStop = clearMetadata
        mediaCenterOwner = null
        val reason = if (clearMetadata) "owner-stop" else "focus-lost"
        val event = "elapsedMs=${SystemClock.elapsedRealtime()} reason=$reason artwork=${lastMediaArtwork != null}->false"
        while (mediaPublicationEvents.size >= 32) mediaPublicationEvents.removeFirst()
        mediaPublicationEvents.addLast(event)
        Log.i(TAG, "ECARX media request $event")
        mediaCenterEngine.stop(previous)
    }

    private fun publishMediaCenter(now: CarPlayNowPlaying, artwork: Uri? = null, reason: String = "metadata"): Unit = synchronized(mediaCenterLock) {
        val entry = mediaCenterOwner ?: return@synchronized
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
        mediaCenterEngine.update(MediaCenterSessionEngine.Desired(entry, now, artwork) {
            mediaCenterOwner === entry && outputMode == MediaSessionMode.ECARX &&
                CarPlayBackgroundSession.active &&
                CarPlayBackgroundSession.snapshot()?.controller === entry.controller
        })
    }

    internal fun managesVehicleKeys(): Boolean = outputMode == MediaSessionMode.ECARX

    internal fun shouldHandleSiriKey(context: Context): Boolean =
        MediaSessionSettings.wheelSiriEnabled(context) &&
            (outputMode != MediaSessionMode.ANDROID || !EcarxCapabilities.detect(context).identified)

    fun isMediaCenterActive(controller: CarPlayController? = null): Boolean {
        val entry = mediaCenterOwner ?: return false
        return (controller == null || entry.controller === controller) &&
            mediaCenterEngine.ownsMediaKeys(entry)
    }

    private fun dispatchMediaCenter(entry: MediaCenterOwner, command: Int): Boolean {
        if (mediaCenterOwner !== entry || !mediaCenterEngine.ownsCallbacks(entry)) return false
        if (command == EcarxMediaCenterTransport.SELECT_SOURCE && !mediaCenterEngine.canSelect(entry)) return false
        mediaCenterMain.post {
            if (mediaCenterOwner !== entry || !mediaCenterEngine.ownsCallbacks(entry)) return@post
            if (command == EcarxMediaCenterTransport.SELECT_SOURCE) {
                mediaCenterEngine.select(entry)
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
    private val hardwareKeysEnabled: () -> Boolean = { true },
    private val send: (index: Int, source: String) -> Unit,
) : MediaSession.Callback() {
    override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
        @Suppress("DEPRECATION")
        val event = mediaButtonIntent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
        val press = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        val index = CarPlayMediaButton.forKeyCode(event.keyCode)
        if (index == null) {
            if (press) notUsed(KeyEvent.keyCodeToString(event.keyCode))
            return super.onMediaButtonEvent(mediaButtonIntent)
        }
        if (press && hardwareKeysEnabled()) send(index, KeyEvent.keyCodeToString(event.keyCode))
        return true
    }

    override fun onPlay() = send(CarPlayMediaButton.PLAY, "play")
    override fun onPause() = send(CarPlayMediaButton.PAUSE, "pause")
    override fun onSkipToNext() = send(CarPlayMediaButton.NEXT, "next")
    override fun onSkipToPrevious() = send(CarPlayMediaButton.PREVIOUS, "previous")

}
