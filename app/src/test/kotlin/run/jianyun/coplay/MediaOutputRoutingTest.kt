package run.jianyun.coplay

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.media.MediaMetadata
import android.media.AudioManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.view.Surface
import android.view.KeyEvent
import run.jianyun.coplay.airplay.CarPlayMediaButton
import run.jianyun.coplay.airplay.AirPlaySession
import run.jianyun.coplay.hud.EcarxOutputSettings
import run.jianyun.coplay.media.AndroidMediaSink
import run.jianyun.coplay.media.AutoPlayRecovery
import run.jianyun.coplay.media.CarPlayNowPlaying
import run.jianyun.coplay.media.MediaKeyRoute
import run.jianyun.coplay.mediacenter.MediaCenterTransport
import run.jianyun.coplay.mediacenter.EcarxMediaCenterTransport
import run.jianyun.coplay.mediacenter.EcarxMediaCenterTransportTest.InMusicService
import run.jianyun.coplay.mediacenter.EcarxMediaCenterTransportTest.Platform
import run.jianyun.coplay.orchestration.CarPlayController
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.mockito.ArgumentCaptor
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class MediaOutputRoutingTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val engine get() = field(CarPlayMediaSession, "mediaCenterEngine").get(CarPlayMediaSession)!!
    private val controllers = mutableListOf<CarPlayController>()
    private val ecarx = mutableListOf<Transport>()
    private lateinit var savedEngine: Map<String, Any?>
    private var savedTicking = false
    private var savedScheduled = false
    private var savedDirty = false
    private var savedMaster = true
    private var savedFocus = false
    private var savedRendererFocus = true
    private var savedMode = MediaSessionMode.ANDROID
    private var claim = true
    private var accepted = true
    private var registerAction: () -> Unit = {}
    private var unregisterResult = true
    private var unregisterAction: () -> Unit = {}
    private var callbackPlatform: Platform? = null

    @Before fun setup() {
        savedMaster = EcarxOutputSettings.mediaEnabled(app)
        savedFocus = AirPlayPersistence.loadDisableMediaKeyAudioFocus(app)
        savedRendererFocus = AirPlayPersistence.loadAudioFocusEnabled(app)
        savedMode = MediaSessionSettings.mode(app)
        MediaSessionSettings.setMode(app, MediaSessionMode.ECARX)
        EcarxOutputSettings.setMediaEnabled(app, true)
        AirPlayPersistence.saveDisableMediaKeyAudioFocus(app, true)
        CarPlayBackgroundSession.clear()
        savedTicking = field(CarPlayMediaSession, "mediaCenterTicking").getBoolean(CarPlayMediaSession)
        if (savedTicking) {
            val timer = field(CarPlayMediaSession, "mediaCenterTimer").get(CarPlayMediaSession) as ScheduledExecutorService
            timer.shutdownNow()
            assertTrue("a leaked MediaCenter ticker must stop", timer.awaitTermination(5, TimeUnit.SECONDS))
        }
        (field(CarPlayMediaSession, "mediaCenterWorker").get(CarPlayMediaSession) as ExecutorService)
            .submit {}.get(5, TimeUnit.SECONDS)
        field(CarPlayMediaSession, "mediaCenterTicking").setBoolean(CarPlayMediaSession, true)
        savedEngine = listOf("clock", "worker", "factory", "desired", "status", "registeredOwner",
            "operationAt", "operation", "operationOwner", "transport", "currentOwner", "failedOwner", "timedOutOwner",
            "uncertainOwner", "publication", "selectionOwner").associateWith { field(engine, it).get(engine) }
        savedScheduled = (field(engine, "scheduled").get(engine) as AtomicBoolean).get()
        savedDirty = (field(engine, "dirty").get(engine) as AtomicBoolean).get()
        field(engine, "worker").set(engine, Executor { it.run() })
        val factory: (Any, () -> Boolean) -> MediaCenterTransport = { identity, valid ->
            val platform = callbackPlatform
            if (platform == null) Transport().also(ecarx::add)
            else {
                val dispatch = CarPlayMediaSession.javaClass.declaredMethods.single { it.name == "dispatchMediaCenter" }
                    .apply { isAccessible = true }
                EcarxMediaCenterTransport(app, { command ->
                    dispatch.invoke(CarPlayMediaSession, identity, command) as Boolean
                }, valid, platform)
            }
        }
        field(engine, "factory").set(engine, factory)
    }

    @After fun cleanup() {
        field(engine, "worker").set(engine, Executor { it.run() })
        try {
            controllers.forEach(CarPlayMediaSession::detach)
            CarPlayBackgroundSession.clear()
            CarPlayMediaSession.onUserExit()
            shadowOf(Looper.getMainLooper()).idle()
        } finally {
            savedEngine.forEach { (name, value) -> field(engine, name).set(engine, value) }
            (field(engine, "scheduled").get(engine) as AtomicBoolean).set(savedScheduled)
            (field(engine, "dirty").get(engine) as AtomicBoolean).set(savedDirty)
            field(CarPlayMediaSession, "mediaCenterTicking").setBoolean(CarPlayMediaSession, savedTicking)
            EcarxOutputSettings.setMediaEnabled(app, savedMaster)
            AirPlayPersistence.saveDisableMediaKeyAudioFocus(app, savedFocus)
            AirPlayPersistence.saveAudioFocusEnabled(app, savedRendererFocus)
            MediaSessionSettings.setMode(app, savedMode)
        }
    }

    @Test fun oldClusterCardSwitchDoesNotDisableTheSelectedMediaBackend() {
        EcarxOutputSettings.setMediaEnabled(app, false)
        val attached = attach("Selected backend")
        attached.now(song("Selected backend")); tickEngine()
        assertTrue(ecarx.isNotEmpty())
        assertTrue(mediaCenterRegistered(attached.controller))
    }

    @Test fun artworkDiagnosticRequestsRetainTransitionsButDoNotLogProgressOrTrackText() {
        val attached = attach("Private title", 7)
        val initial = song("Private title", 7).copy(elapsedMillis = 30_000)
        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(initial)
        attached.now(initial); shadowOf(Looper.getMainLooper()).idle()
        attached.cover(7, png()); awaitArtwork()
        val events = field(CarPlayMediaSession, "mediaPublicationEvents").get(CarPlayMediaSession) as ArrayDeque<*>
        val before = events.toList()
        val next = song("Private title", 7).copy(elapsedMillis = 30_500)
        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(next)
        attached.now(next); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(before, events.toList())

        val changed = song("Another private title", 8).copy(elapsedMillis = 0)
        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(changed)
        attached.now(changed); shadowOf(Looper.getMainLooper()).idle()
        attached.cover(8, png()); awaitArtwork()
        val report = CarPlayMediaSession.mediaCenterDiagnosticReport()
        assertTrue(report.contains("artwork=true->false"))
        assertTrue(report.contains("artwork=false->true"))
        assertTrue(report.contains("reason=artwork-decoded"))
        assertFalse(report.contains("Private title"))
        assertFalse(report.contains("Another private title"))
        assertFalse(report.contains("http://"))
        assertTrue(events.size <= 32)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun cachedReferenceNeverPublishesAnEmptyCoverDuringMetadataChanges() {
        val attached = attach("First", 7)
        attached.cover(7, png(Color.RED)); awaitArtwork()
        val transport = ecarx.last()
        val uri = transport.frames.last().second
        assertNotNull(uri)
        transport.frames.clear()
        val next = song("Next", 7).copy(artist = "New artist", durationMillis = 123_000)
        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(next)
        attached.now(next); shadowOf(Looper.getMainLooper()).idle()
        assertTrue(transport.frames.isNotEmpty())
        assertTrue(transport.frames.all { it.second == uri })

        attached.cover(7, png(Color.RED)); awaitArtwork()
        assertEquals(uri, transport.frames.last().second)
        attached.cover(7, png(Color.BLUE)); awaitArtwork()
        val replacement = transport.frames.last().second
        assertNotNull(replacement)
        assertNotEquals(uri, replacement)
        val image = java.net.URL(replacement.toString()).openStream().use {
            android.graphics.BitmapFactory.decodeStream(it)
        }!!
        assertEquals(Color.BLUE, image.getPixel(0, 0))
    }

    @Test fun androidSessionPublishesMetadataAndStandardControlsWithMediaCenterDisabled() {
        MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
        EcarxOutputSettings.setMediaEnabled(app, false)
        val attached = attach("Android track", 7)
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        val session = spy(field(CarPlayMediaSession, "session").get(CarPlayMediaSession) as MediaSession)
        field(CarPlayMediaSession, "session").set(CarPlayMediaSession, session)
        attached.cover(7, png()); awaitArtwork(); tickEngine()
        assertTrue(session.isActive)
        assertTrue(CarPlayMediaSession.diagnosticReport().contains("active=true"))
        assertTrue(CarPlayMediaSession.diagnosticReport().contains("titlePresent=true"))
        assertTrue(CarPlayMediaSession.diagnosticReport().contains("artworkDecoded=true"))
        assertFalse(CarPlayMediaSession.diagnosticReport().contains("Android track"))
        val published = ArgumentCaptor.forClass(MediaMetadata::class.java)
        verify(session, atLeastOnce()).setMetadata(published.capture())
        val metadata = published.value
        assertEquals("Android track", metadata.getString(MediaMetadata.METADATA_KEY_TITLE))
        assertNotNull(metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART))
        assertTrue(ecarx.isEmpty())
        assertFalse(mediaCenterRegistered())

        val callback = field(CarPlayMediaSession, "callback").get(CarPlayMediaSession) as MediaSession.Callback
        val dispatchCounts = Regex("attempts=(\\d+) sent=(\\d+)").find(CarPlayMediaSession.diagnosticReport())!!.groupValues
        `when`(attached.controller.sendMediaButton(anyInt())).thenReturn(true)
        clearInvocations(attached.controller)
        callback.onPlay(); callback.onPause(); callback.onSkipToNext(); callback.onSkipToPrevious()
        verify(attached.controller).sendMediaButton(CarPlayMediaButton.PLAY)
        verify(attached.controller).sendMediaButton(CarPlayMediaButton.PAUSE)
        verify(attached.controller).sendMediaButton(CarPlayMediaButton.NEXT)
        verify(attached.controller).sendMediaButton(CarPlayMediaButton.PREVIOUS)
        assertTrue(CarPlayMediaSession.diagnosticReport().contains(
            "attempts=${dispatchCounts[1].toLong() + 4} sent=${dispatchCounts[2].toLong() + 4}"))
        assertTrue(CarPlayMediaSession.diagnosticReport().contains("source=previous"))
        assertTrue(CarPlayMediaSession.diagnosticReport().contains("sent=true at="))
        `when`(attached.controller.sendMediaButton(CarPlayMediaButton.NEXT)).thenReturn(false)
        callback.onSkipToNext()
        assertTrue(CarPlayMediaSession.diagnosticReport().contains(
            "attempts=${dispatchCounts[1].toLong() + 5} sent=${dispatchCounts[2].toLong() + 4}"))
        assertTrue(CarPlayMediaSession.diagnosticReport().contains("sent=false at="))
        `when`(attached.controller.requestSiri()).thenReturn(true)
        `when`(attached.controller.activeAirPlaySession()).thenReturn(mock(run.jianyun.coplay.airplay.AirPlaySession::class.java))
        assertTrue(CarPlayMediaSession.onExternalSiriKey())

        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(song("Android track", 7).copy(playing = false, elapsedMillis = 12_000))
        attached.now(song("Android track", 7).copy(playing = false, elapsedMillis = 12_000))
        shadowOf(Looper.getMainLooper()).idle()
        val states = ArgumentCaptor.forClass(PlaybackState::class.java)
        verify(session, atLeastOnce()).setPlaybackState(states.capture())
        val playback = states.value
        assertEquals(PlaybackState.STATE_PAUSED, playback.state)
        assertEquals(12_000L, playback.position)
        assertTrue("paused media remains controllable", session.isActive)
        assertTrue(CarPlayMediaSession.diagnosticReport().contains("iphonePlaying=false elapsedMs=12000"))
        CarPlayMediaSession.detach(attached.controller)
        assertFalse(session.isActive)
        assertTrue(CarPlayMediaSession.diagnosticReport().contains("controllerAttached=false created=false active=false"))
    }

    @Test fun connectedIdlePhoneAcceptsStandardPlayWithoutMusicOrAudioFocus() {
        MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
        AirPlayPersistence.saveDisableMediaKeyAudioFocus(app, false)
        AirPlayPersistence.saveAudioFocusEnabled(app, false)
        val attached = attach(null)
        assertNull(field(CarPlayMediaSession, "session").get(CarPlayMediaSession))
        val phone = activate(attached)
        val standard = spy(field(CarPlayMediaSession, "session").get(CarPlayMediaSession) as MediaSession)
        field(CarPlayMediaSession, "session").set(CarPlayMediaSession, standard)
        CarPlayMediaSession.onSessionActive(attached.controller, phone)
        val state = ArgumentCaptor.forClass(PlaybackState::class.java)
        verify(standard).setPlaybackState(state.capture())
        assertTrue(standard.isActive)
        assertEquals(PlaybackState.STATE_PAUSED, state.value.state)
        assertEquals(CarPlayNowPlaying(), field(CarPlayMediaSession, "nowPlaying").get(CarPlayMediaSession))
        assertTrue(ecarx.isEmpty())
        val audio = shadowOf(app.getSystemService(AudioManager::class.java))
        assertNull(audio.lastAudioFocusRequest)
        verify(attached.controller, never()).sendMediaButton(anyInt())
        val callback = field(CarPlayMediaSession, "callback").get(CarPlayMediaSession) as MediaSession.Callback
        callback.onPlay()
        verify(attached.controller).sendMediaButton(CarPlayMediaButton.PLAY)
        assertNull(audio.lastAudioFocusRequest)

        CarPlayMediaSession.javaClass.getDeclaredMethod("onIphonePlaying", CarPlayController::class.java,
            Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(CarPlayMediaSession, attached.controller, true)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(audio.lastAudioFocusRequest)
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(audio.lastAudioFocusRequest)
    }

    @Test fun realSetupPublishesConnectingThenConnectedPausedWithoutPlay() {
        MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
        val attached = attach(null)
        val phone = mock(AirPlaySession::class.java)
        CarPlayMediaSession.onSessionConnecting(attached.controller, phone)
        val connectingSession = field(CarPlayMediaSession, "session").get(CarPlayMediaSession) as MediaSession
        val session = spy(connectingSession)
        field(CarPlayMediaSession, "session").set(CarPlayMediaSession, session)
        CarPlayMediaSession.onMediaAudioChanged(false)
        shadowOf(Looper.getMainLooper()).idle()
        val states = ArgumentCaptor.forClass(PlaybackState::class.java)
        verify(session).setPlaybackState(states.capture())
        assertEquals(PlaybackState.STATE_CONNECTING, states.value.state)
        val callback = field(CarPlayMediaSession, "callback").get(CarPlayMediaSession) as MediaSession.Callback
        callback.onPlay()
        verify(attached.controller, never()).sendMediaButton(anyInt())
        `when`(attached.controller.activeAirPlaySession()).thenReturn(phone)
        CarPlayMediaSession.onSessionActive(attached.controller, phone)
        verify(session, times(2)).setPlaybackState(states.capture())
        assertEquals(PlaybackState.STATE_PAUSED, states.value.state)
        verify(attached.controller, never()).sendMediaButton(anyInt())
    }

    @Test fun failedSetupReleasesPendingAndroidSession() {
        MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
        val attached = attach(null)
        val candidate = mock(AirPlaySession::class.java)
        CarPlayMediaSession.onSessionConnecting(attached.controller, candidate)
        val session = field(CarPlayMediaSession, "session").get(CarPlayMediaSession) as MediaSession
        CarPlayMediaSession.onSessionEnded(candidate)
        assertFalse(session.isActive)
        assertNull(field(CarPlayMediaSession, "session").get(CarPlayMediaSession))
        assertNull(field(CarPlayMediaSession, "connectingPhoneSession").get(CarPlayMediaSession))
    }

    @Test fun idleDisconnectReleasesSessionAndSameControllerReconnectRejectsOldEventsAndCallbacks() {
        MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
        val attached = attach(null)
        val firstPhone = activate(attached)
        val first = field(CarPlayMediaSession, "session").get(CarPlayMediaSession) as MediaSession
        val oldCallback = field(CarPlayMediaSession, "callback").get(CarPlayMediaSession) as MediaSession.Callback
        CarPlayMediaSession.onMediaAudioChanged(true)
        CarPlayMediaSession.onSessionEnded(firstPhone)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(first.isActive)
        assertNull(field(CarPlayMediaSession, "session").get(CarPlayMediaSession))
        assertSame(attached.controller, field(CarPlayMediaSession, "controller").get(CarPlayMediaSession))
        val secondPhone = activate(attached)
        val second = field(CarPlayMediaSession, "session").get(CarPlayMediaSession) as MediaSession
        assertNotSame(first, second)
        CarPlayMediaSession.onSessionEnded(firstPhone)
        oldCallback.onPlay()
        assertTrue(second.isActive)
        assertSame(secondPhone, field(CarPlayMediaSession, "activePhoneSession").get(CarPlayMediaSession))
        verify(attached.controller, never()).sendMediaButton(anyInt())
        (field(CarPlayMediaSession, "callback").get(CarPlayMediaSession) as MediaSession.Callback).onPlay()
        verify(attached.controller).sendMediaButton(CarPlayMediaButton.PLAY)

        val replacement = activate(attached)
        val third = field(CarPlayMediaSession, "session").get(CarPlayMediaSession) as MediaSession
        assertFalse(second.isActive)
        CarPlayMediaSession.onSessionEnded(secondPhone)
        assertTrue(third.isActive)
        assertSame(replacement, field(CarPlayMediaSession, "activePhoneSession").get(CarPlayMediaSession))
        CarPlayMediaSession.onSessionEnded(replacement)
        assertFalse(third.isActive)
    }

    @Test fun idleAndroidConnectionRetriesPendingEcarxCleanupWithoutInventingPlaybackOrFocus() {
        val vendor = attach("ECARX")
        val transport = ecarx.single()
        val queued = ArrayDeque<Runnable>()
        field(engine, "worker").set(engine, Executor { queued.addLast(it) })
        MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
        CarPlayMediaSession.detach(vendor.controller)
        AirPlayPersistence.saveDisableMediaKeyAudioFocus(app, false)
        AirPlayPersistence.saveAudioFocusEnabled(app, false)
        val android = attach(null)
        activate(android)
        assertNull(field(CarPlayMediaSession, "session").get(CarPlayMediaSession))
        assertTrue(androidActivationRetryPending())
        assertTrue(CarPlayMediaSession.diagnosticReport().contains("WAITING_ECARX_CLEANUP"))
        while (queued.isNotEmpty()) queued.removeFirst().run()
        assertFalse(transport.registered)
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        assertTrue((field(CarPlayMediaSession, "session").get(CarPlayMediaSession) as MediaSession).isActive)
        assertTrue(CarPlayMediaSession.diagnosticReport().contains("mediaAudioActive=false focusHeld=false"))
        assertEquals(CarPlayNowPlaying(), field(CarPlayMediaSession, "nowPlaying").get(CarPlayMediaSession))
        assertNull(shadowOf(app.getSystemService(AudioManager::class.java)).lastAudioFocusRequest)
        verify(android.controller, never()).sendMediaButton(anyInt())
    }

    @Test fun disconnectedIdlePhoneCancelsPendingAndroidActivation() {
        val vendor = attach("ECARX")
        val queued = ArrayDeque<Runnable>()
        field(engine, "worker").set(engine, Executor { queued.addLast(it) })
        MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
        CarPlayMediaSession.detach(vendor.controller)
        val android = attach(null)
        val phone = activate(android)
        assertTrue(androidActivationRetryPending())
        CarPlayMediaSession.onSessionEnded(phone)
        assertFalse(androidActivationRetryPending())
        while (queued.isNotEmpty()) queued.removeFirst().run()
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        assertNull(field(CarPlayMediaSession, "session").get(CarPlayMediaSession))
        verify(android.controller, never()).sendMediaButton(anyInt())
    }

    @Test fun registeredMediaCenterWithoutAClaimKeepsSiriAvailable() {
        claim = false
        val attached = attach("Playing")
        attached.now(song("Playing"))
        assertTrue(ecarx.single().registered)
        assertTrue(mediaCenterRegistered(attached.controller))
        verify(attached.controller, never()).sendMediaButton(anyInt())
        `when`(attached.controller.requestSiri()).thenReturn(true)
        `when`(attached.controller.activeAirPlaySession()).thenReturn(mock(run.jianyun.coplay.airplay.AirPlaySession::class.java))
        assertTrue(CarPlayMediaSession.onExternalSiriKey())
        verify(attached.controller).requestSiri()

        CarPlayMediaSession.detach(attached.controller)
        assertFalse(mediaCenterRegistered(attached.controller))
    }

    @Test fun rejectedPlaybackKeepsMediaCenterRegistration() {
        accepted = false
        val attached = attach("Rejected card")
        attached.now(song("Rejected card"))
        assertTrue(ecarx.single().registered)
        assertTrue(mediaCenterRegistered(attached.controller))
        assertTrue(CarPlayMediaSession.mediaCenterDiagnosticReport().contains("playbackAccepted=false"))
        verify(attached.controller, never()).sendMediaButton(anyInt())
        accepted = true
        attached.now(song("Accepted card"))
        assertTrue(mediaCenterRegistered(attached.controller))
        assertTrue(CarPlayMediaSession.mediaCenterDiagnosticReport().contains("playbackAccepted=true"))
        verify(attached.controller, never()).sendMediaButton(anyInt())
    }

    @Test fun legacyBackendPreferencesAreIgnoredAndOldCallbacksCannotReplaceNewMedia() {
        val prefs = app.getSharedPreferences("carplay_media_output", Context.MODE_PRIVATE)
        for (legacy in listOf("DIM", "STANDARD")) {
            prefs.edit().putString("backend", legacy).commit()
            val old = attach("ECARX old", 7)
            old.cover(7, png()); awaitArtwork()
            assertTrue(ecarx.last().registered)
            val artwork = checkNotNull(ecarx.last().frames.last { it.second != null }.second)
            val fetched = java.net.URL(artwork.toString()).openStream().use { it.readBytes() }
            assertEquals(0x89.toByte(), fetched[0])
            assertEquals("PNG", fetched.copyOfRange(1, 4).toString(Charsets.US_ASCII))
            CarPlayMediaSession.detach(old.controller)
            assertFalse(ecarx.last().registered)
            assertTrue(runCatching { java.net.URL(artwork.toString()).openStream().use { it.readBytes() } }.isFailure)
            val next = attach("ECARX new")
            old.now(song("stale song")); old.cover(7, png()); awaitArtwork()
            assertTrue(ecarx.last().registered)
            assertFalse(ecarx.last().frames.any { it.first.title == "stale song" })
            assertTrue(ecarx.last().frames.any { it.first.title == "ECARX new" })
            CarPlayMediaSession.detach(next.controller)
        }
        prefs.edit().remove("backend").commit()
    }

    @Test fun vendorCallbacksDispatchOnceOnMainThroughTheRealTransportAndRouter() {
        val platform = Platform().also { callbackPlatform = it }
        val attached = attach("Callback track")
        val client = checkNotNull(platform.service.client)
        doAnswer {
            assertSame(Looper.getMainLooper(), Looper.myLooper())
            true
        }.`when`(attached.controller).sendMediaButton(anyInt())
        clearInvocations(attached.controller)
        val worker = Executors.newSingleThreadExecutor()
        try {
            worker.submit {
                assertTrue(client.onPlay()); assertTrue(client.onPause())
                assertTrue(client.onNext()); assertTrue(client.onPrevious())
            }.get(3, TimeUnit.SECONDS)
            verify(attached.controller, never()).sendMediaButton(anyInt())
            shadowOf(Looper.getMainLooper()).idle()
            val ordered = inOrder(attached.controller)
            for (command in listOf(CarPlayMediaButton.PLAY, CarPlayMediaButton.PAUSE,
                CarPlayMediaButton.NEXT, CarPlayMediaButton.PREVIOUS)) {
                ordered.verify(attached.controller).sendMediaButton(command)
            }
            verify(attached.controller, times(4)).sendMediaButton(anyInt())
            assertTrue(CarPlayMediaSession.diagnosticReport().contains("source=mediacenter"))
        } finally {
            worker.shutdownNow()
        }
    }

    @Test fun nativeSourceSelectAfterALossResumesInsteadOfOnlyReclaiming() {
        val service = InMusicService()
        Platform(service).also { callbackPlatform = it }
        val sink = mock(AndroidMediaSink::class.java)
        val attached = attach("Native select", sink = sink)
        activate(attached)
        loseFocusWhilePlaying(attached, sink)
        val binder = checkNotNull(service.musicClient)
        val claims = service.claims
        clearInvocations(attached.controller)
        assertEquals(1, musicTransact(binder, 8, 6))
        shadowOf(Looper.getMainLooper()).idle()
        tickEngine(); shadowOf(Looper.getMainLooper()).idle()
        verify(sink).onMediaPlaybackResumed()
        verify(attached.controller, times(1)).sendMediaButton(CarPlayMediaButton.PLAY)
        assertTrue(service.claims > claims)
        assertFalse(CarPlayMediaSession.ownershipView().held)
        `when`(sink.mediaPlaybackSuspended()).thenReturn(false)
        clearInvocations(attached.controller)
        assertEquals(1, musicTransact(binder, 3))
        shadowOf(Looper.getMainLooper()).idle()
        verify(attached.controller).sendMediaButton(CarPlayMediaButton.NEXT)
    }

    @Test fun nativeSourceSelectionIsReportedAsRejectedWhileTheEngineIsBusy() {
        val service = InMusicService()
        Platform(service).also { callbackPlatform = it }
        val attached = attach("Publishing while selecting")
        val binder = checkNotNull(service.musicClient)
        val claims = service.claims
        val operation = field(engine, "operation")
        operation.set(engine, "PUBLISHING")
        val reply = try {
            musicTransact(binder, 8, 6).also { shadowOf(Looper.getMainLooper()).idle() }
        } finally {
            operation.set(engine, "NONE")
        }
        tickEngine(); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, reply)
        verify(attached.controller, never()).sendMediaButton(anyInt())
        assertEquals(claims, service.claims)
        assertEquals(1, musicTransact(binder, 8, 6))
    }

    @Test fun nativeCommandsQueuedBeforeDetachNeverReachTheIphone() {
        val service = InMusicService()
        Platform(service).also { callbackPlatform = it }
        val attached = attach("Queued native")
        val binder = checkNotNull(service.musicClient)
        clearInvocations(attached.controller)
        assertEquals(1, musicTransact(binder, 3))
        CarPlayMediaSession.detach(attached.controller)
        shadowOf(Looper.getMainLooper()).idle()
        verify(attached.controller, never()).sendMediaButton(anyInt())
        assertEquals(0, musicTransact(binder, 3))
    }

    @Test fun nativeMusicClientCallbacksReachTheRouterOnMainAndSelectOnce() {
        val service = InMusicService()
        Platform(service).also { callbackPlatform = it }
        val attached = attach("Native client")
        val binder = checkNotNull(service.musicClient)
        assertNull(service.client); assertEquals(0, service.registrations)
        `when`(attached.controller.sendMediaButton(anyInt())).thenReturn(true)
        clearInvocations(attached.controller)
        val claims = service.claims
        for (code in 1..4) assertEquals(1, musicTransact(binder, code))
        assertEquals(1, musicTransact(binder, 8, 6))
        verify(attached.controller, never()).sendMediaButton(anyInt())
        shadowOf(Looper.getMainLooper()).idle()
        tickEngine()
        shadowOf(Looper.getMainLooper()).idle()
        val ordered = inOrder(attached.controller)
        for (command in listOf(CarPlayMediaButton.PLAY, CarPlayMediaButton.PAUSE,
            CarPlayMediaButton.NEXT, CarPlayMediaButton.PREVIOUS)) {
            ordered.verify(attached.controller).sendMediaButton(command)
        }
        verify(attached.controller, times(4)).sendMediaButton(anyInt())
        assertEquals(claims + 1, service.claims)
        CarPlayMediaSession.detach(attached.controller)
        assertEquals(0, musicTransact(binder, 3))
        shadowOf(Looper.getMainLooper()).idle()
        verify(attached.controller, times(4)).sendMediaButton(anyInt())
    }

    @Test fun rejectedPublicationStillDeliversVendorCallbacks() {
        val platform = Platform().also { callbackPlatform = it }
        platform.service.accepted = false
        val attached = attach("Rejected publication")
        attached.now(song("Rejected publication"))
        assertTrue(CarPlayMediaSession.mediaCenterDiagnosticReport().contains("playbackAccepted=false"))
        val client = checkNotNull(platform.service.client)
        val claims = platform.service.claims
        `when`(attached.controller.sendMediaButton(anyInt())).thenReturn(true)
        clearInvocations(attached.controller)
        assertTrue(client.onNext())
        assertTrue(client.onSourceSelected(6))
        shadowOf(Looper.getMainLooper()).idle()
        tickEngine()
        shadowOf(Looper.getMainLooper()).idle()
        verify(attached.controller).sendMediaButton(CarPlayMediaButton.NEXT)
        assertEquals(claims + 1, platform.service.claims)
    }

    @Test fun disconnectDropsQueuedVendorCommandsAndRejectsLaterCallbacks() {
        val platform = Platform().also { callbackPlatform = it }
        val attached = attach("Disconnect")
        val client = checkNotNull(platform.service.client)
        assertTrue(client.onNext())
        CarPlayMediaSession.detach(attached.controller)
        assertFalse(client.onNext())
        shadowOf(Looper.getMainLooper()).idle()
        verify(attached.controller, never()).sendMediaButton(anyInt())
    }

    @Test fun queuedOldVendorCommandsCannotControlTheReplacementSession() {
        val platform = Platform().also { callbackPlatform = it }
        val old = attach("Old")
        val client = checkNotNull(platform.service.client)
        assertTrue(client.onNext())
        val replacementPlatform = Platform().also { callbackPlatform = it }
        val replacement = attach("New")
        assertFalse(client.onNext())
        verify(old.controller, never()).sendMediaButton(anyInt())
        verify(replacement.controller, never()).sendMediaButton(anyInt())
        assertTrue(checkNotNull(replacementPlatform.service.client).onPrevious())
        shadowOf(Looper.getMainLooper()).idle()
        verify(replacement.controller).sendMediaButton(CarPlayMediaButton.PREVIOUS)
    }

    @Test fun diagnosticReselectionNeedsAnActiveOutputAndDoesNotSendPhoneCommands() {
        val platform = Platform().also { callbackPlatform = it }
        val sink = mock(AndroidMediaSink::class.java)
        val attached = attach("Playing", sink = sink)
        val audio = app.getSystemService(AudioManager::class.java)
        val mode = audio.mode
        val claims = platform.service.claims
        val answers = mutableListOf<Boolean?>()
        `when`(sink.audioStateReport("\n")).thenReturn("output state")
        try {
            audio.mode = AudioManager.MODE_NORMAL
            CarPlayMediaSession.reselectMediaSource(answers::add)
            `when`(sink.canReselectMediaSource()).thenReturn(true)
            audio.mode = AudioManager.MODE_IN_COMMUNICATION
            CarPlayMediaSession.reselectMediaSource(answers::add)
            audio.mode = AudioManager.MODE_NORMAL
            CarPlayMediaSession.reselectMediaSource(answers::add)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(null, null, true), answers)
            assertEquals(claims + 1, platform.service.claims)
            verify(attached.controller, never()).sendMediaButton(anyInt())
        } finally { audio.mode = mode }
    }

    @Test fun sourceSelectionClaimsOnceWithoutStartingPhonePlayback() {
        val platform = Platform().also { callbackPlatform = it }
        val attached = attach("Select source")
        val client = checkNotNull(platform.service.client)
        val claims = platform.service.claims
        assertFalse(client.onSourceSelected(1))
        assertTrue(client.onSourceSelected(6))
        verify(attached.controller, never()).sendMediaButton(anyInt())
        shadowOf(Looper.getMainLooper()).idle()
        tickEngine()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(claims + 1, platform.service.claims)
        verify(attached.controller, never()).sendMediaButton(anyInt())
    }

    @Test fun acceptedVendorCallbackReportsPhoneFailureWithoutRetrying() {
        val platform = Platform().also { callbackPlatform = it }
        val attached = attach("Rejected command")
        `when`(attached.controller.sendMediaButton(anyInt())).thenReturn(false)
        assertTrue(checkNotNull(platform.service.client).onNext())
        shadowOf(Looper.getMainLooper()).idle()
        tickEngine()
        shadowOf(Looper.getMainLooper()).idle()
        verify(attached.controller, times(1)).sendMediaButton(CarPlayMediaButton.NEXT)
        assertTrue(CarPlayMediaSession.diagnosticReport().contains(
            "source=mediacenter index=${CarPlayMediaButton.NEXT} sent=false"))
    }

    @Test fun oldClusterCardSwitchDoesNotDropVendorMediaCommands() {
        val platform = Platform().also { callbackPlatform = it }
        val attached = attach("Disable output")
        val client = checkNotNull(platform.service.client)
        assertTrue(client.onNext())
        EcarxOutputSettings.setMediaEnabled(app, false)
        shadowOf(Looper.getMainLooper()).idle()
        verify(attached.controller).sendMediaButton(CarPlayMediaButton.NEXT)
        assertTrue(client.onNext())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun bothModesPublishStandardSessionsButOnlyDirectModeOwnsEcarx() {
        MediaSessionSettings.setHyArtworkBroadcast(app, true)
        MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
        val android = attach("Android", 7)
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        android.cover(7, png()); awaitArtwork()
        val standard = field(CarPlayMediaSession, "session").get(CarPlayMediaSession) as MediaSession
        assertTrue(standard.isActive)
        assertTrue(ecarx.isEmpty())
        assertFalse(CarPlayMediaSession.usesMediaCenter())
        verify(android.controller, never()).sendMediaButton(anyInt())
        val callback = field(CarPlayMediaSession, "callback").get(CarPlayMediaSession) as MediaSession.Callback
        callback.onSkipToNext()
        verify(android.controller).sendMediaButton(CarPlayMediaButton.NEXT)

        MediaSessionSettings.setMode(app, MediaSessionMode.ECARX)
        android.now(song("Android", 7)); shadowOf(Looper.getMainLooper()).idle()
        assertTrue(ecarx.isEmpty())
        assertTrue(CarPlayMediaSession.mediaCenterDiagnosticReport().contains("active=ANDROID saved=ECARX"))
        CarPlayMediaSession.detach(android.controller)
        assertFalse(standard.isActive)
        AirPlayPersistence.saveDisableMediaKeyAudioFocus(app, false)
        AirPlayPersistence.saveAudioFocusEnabled(app, false)
        val vendor = attach("ECARX", 7)
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        val directSession = spy(field(CarPlayMediaSession, "session").get(CarPlayMediaSession) as MediaSession)
        field(CarPlayMediaSession, "session").set(CarPlayMediaSession, directSession)
        val hyBeforeDirect = hyUpdates().size
        vendor.cover(7, png()); awaitArtwork()
        assertEquals(hyBeforeDirect, hyUpdates().size)
        assertTrue(directSession.isActive)
        val metadata = ArgumentCaptor.forClass(MediaMetadata::class.java)
        verify(directSession).setMetadata(metadata.capture())
        assertEquals("ECARX", metadata.value.getString(MediaMetadata.METADATA_KEY_TITLE))
        assertNotNull(metadata.value.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART))
        assertEquals(ecarx.single().frames.last().second, metadata.value.description.iconUri)
        assertTrue(CarPlayMediaSession.usesMediaCenter())
        assertTrue(mediaCenterRegistered(vendor.controller))
        val directCallback = field(CarPlayMediaSession, "callback").get(CarPlayMediaSession) as MediaSession.Callback
        callback.onPlay()
        verify(vendor.controller, never()).sendMediaButton(anyInt())
        directCallback.onPlay(); directCallback.onPause(); directCallback.onSkipToNext(); directCallback.onSkipToPrevious()
        verify(vendor.controller).sendMediaButton(CarPlayMediaButton.PLAY)
        verify(vendor.controller).sendMediaButton(CarPlayMediaButton.PAUSE)
        verify(vendor.controller).sendMediaButton(CarPlayMediaButton.NEXT)
        verify(vendor.controller).sendMediaButton(CarPlayMediaButton.PREVIOUS)
        clearInvocations(vendor.controller)
        val button = Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(
            Intent.EXTRA_KEY_EVENT,
            KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT),
        )
        assertFalse(directCallback.onMediaButtonEvent(button))
        verify(vendor.controller, never()).sendMediaButton(anyInt())
        assertNull(field(CarPlayMediaSession, "focusRequest").get(CarPlayMediaSession))
        val transport = ecarx.single()
        MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
        vendor.now(song("ECARX", 7)); shadowOf(Looper.getMainLooper()).idle()
        assertTrue(transport.registered)
        assertTrue((field(CarPlayMediaSession, "session").get(CarPlayMediaSession) as MediaSession).isActive)
        CarPlayMediaSession.detach(vendor.controller)
        assertEquals(1, transport.unregisterCalls)
        AirPlayPersistence.saveDisableMediaKeyAudioFocus(app, true)
        val again = attach("Android again", 7)
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        again.cover(7, png()); awaitArtwork()
        assertTrue((field(CarPlayMediaSession, "session").get(CarPlayMediaSession) as MediaSession).isActive)
        assertEquals(1, ecarx.size)
        assertFalse(transport.registered)
        assertEquals(hyBeforeDirect + 2, hyUpdates().size)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun androidMetadataNeverLabelsThePreviousCoverAsTheNextTrack() {
        MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
        val attached = attach("First", 7)
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        val session = spy(field(CarPlayMediaSession, "session").get(CarPlayMediaSession) as MediaSession)
        field(CarPlayMediaSession, "session").set(CarPlayMediaSession, session)
        val published = ArgumentCaptor.forClass(MediaMetadata::class.java)
        attached.cover(7, png(Color.RED)); awaitArtwork()
        verify(session, atLeastOnce()).setMetadata(published.capture())
        val oldArt = published.value.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)!!
        val oldUri = published.value.description.iconUri
        assertNotNull(oldUri)
        val next = song("Second", 8).copy(durationMillis = 123_000)
        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(next)
        attached.now(next); shadowOf(Looper.getMainLooper()).idle()
        verify(session, atLeastOnce()).setMetadata(published.capture())
        assertEquals("Second", published.value.getString(MediaMetadata.METADATA_KEY_TITLE))
        assertNull(published.value.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART))
        assertNull(published.value.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON))
        assertNull(published.value.description.iconUri)
        attached.cover(8, png(Color.BLUE)); awaitArtwork()
        verify(session, atLeastOnce()).setMetadata(published.capture())
        val newArt = published.value.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)!!
        val newUri = published.value.description.iconUri
        assertEquals(oldArt.rowBytes, newArt.rowBytes)
        assertEquals(Color.BLUE, newArt.getPixel(0, 0))
        assertNotEquals(oldUri, newUri)
        val image = java.net.URL(newUri.toString()).openStream().use {
            android.graphics.BitmapFactory.decodeStream(it)
        }!!
        assertEquals(Color.BLUE, image.getPixel(0, 0))
        clearInvocations(session)
        val progress = next.copy(elapsedMillis = 10_000, playing = false)
        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(progress)
        attached.now(progress); shadowOf(Looper.getMainLooper()).idle()
        verify(session, never()).setMetadata(any())
        attached.cover(99, png(Color.GREEN)); awaitArtwork()
        verify(session, never()).setMetadata(any())
        assertTrue(ecarx.isEmpty())
        assertTrue(hyUpdates().isEmpty())
    }

    @Test fun androidWaitsForQueuedCleanupAndRetainsTheNewestFrame() {
        val vendor = attach("ECARX")
        val transport = ecarx.single()
        val queued = ArrayDeque<Runnable>()
        field(engine, "worker").set(engine, Executor { queued.addLast(it) })
        MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
        CarPlayMediaSession.detach(vendor.controller)
        val android = attach("First Android frame")
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(transport.registered)
        assertNull(field(CarPlayMediaSession, "session").get(CarPlayMediaSession))
        assertTrue(CarPlayMediaSession.diagnosticReport().contains("WAITING_ECARX_CLEANUP"))
        val latest = song("Latest Android frame")
        `when`(android.controller.nowPlayingSnapshot()).thenReturn(latest)
        android.now(latest)
        shadowOf(Looper.getMainLooper()).idle()
        while (queued.isNotEmpty()) queued.removeFirst().run()
        assertFalse(transport.registered)
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        val standard = field(CarPlayMediaSession, "session").get(CarPlayMediaSession) as MediaSession
        assertTrue(standard.isActive)
        assertEquals(latest, field(CarPlayMediaSession, "nowPlaying").get(CarPlayMediaSession))
    }

    @Test fun rejectedCleanupBlocksAndroidAcrossFurtherConnections() {
        val vendor = attach("ECARX")
        unregisterResult = false
        MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
        CarPlayMediaSession.detach(vendor.controller)
        val android = attach("Android")
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        assertNull(field(CarPlayMediaSession, "session").get(CarPlayMediaSession))
        assertTrue(CarPlayMediaSession.diagnosticReport().contains("BLOCKED_ECARX_RESTART_REQUIRED"))
        assertFalse(androidActivationRetryPending())
        assertTrue(ecarx.single().registered)
        CarPlayMediaSession.detach(android.controller)
        attach("Android retry")
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        assertNull(field(CarPlayMediaSession, "session").get(CarPlayMediaSession))
        assertTrue(CarPlayMediaSession.mediaCenterDiagnosticReport().contains("RESTART_REQUIRED"))
        assertFalse(androidActivationRetryPending())
        assertEquals(1, ecarx.size)
    }

    @Test fun blockedCleanupAndTimeoutCannotActivateAndroidUntilUnregisterConfirms() {
        val vendor = attach("ECARX")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var worker: Thread? = null
        var now = 1L
        field(engine, "clock").set(engine, { now })
        unregisterAction = { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
        field(engine, "worker").set(engine, Executor { task ->
            worker = Thread(task, "test-blocked-media-cleanup").also { it.start() }
        })
        try {
            CarPlayMediaSession.detach(vendor.controller)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
            attach("Android after blocked cleanup")
            CarPlayMediaSession.onMediaAudioChanged(true)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(field(CarPlayMediaSession, "session").get(CarPlayMediaSession))
            now = 10_000L
            tickEngine()
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
            assertTrue(CarPlayMediaSession.diagnosticReport().contains("BLOCKED_ECARX_CLEANUP_UNCERTAIN"))
            assertNull(field(CarPlayMediaSession, "session").get(CarPlayMediaSession))
        } finally {
            release.countDown()
            worker?.join(5_000)
            assertFalse("cleanup worker must finish", worker?.isAlive == true)
            unregisterAction = {}
            field(engine, "worker").set(engine, Executor { it.run() })
        }
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        assertFalse(ecarx.single().registered)
        assertTrue((field(CarPlayMediaSession, "session").get(CarPlayMediaSession) as MediaSession).isActive)
    }

    @Test fun oldAndroidRetryCannotActivateAfterSwitchBackToEcarx() {
        val vendor = attach("ECARX")
        val queued = ArrayDeque<Runnable>()
        field(engine, "worker").set(engine, Executor { queued.addLast(it) })
        MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
        CarPlayMediaSession.detach(vendor.controller)
        val android = attach("Android pending")
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(field(CarPlayMediaSession, "session").get(CarPlayMediaSession))
        MediaSessionSettings.setMode(app, MediaSessionMode.ECARX)
        CarPlayMediaSession.detach(android.controller)
        val next = attach("New ECARX")
        while (queued.isNotEmpty()) queued.removeFirst().run()
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        assertNull(field(CarPlayMediaSession, "session").get(CarPlayMediaSession))
        assertTrue(mediaCenterRegistered(next.controller))
    }

    @Test fun emptyEcarxConnectionDoesNotPermanentlyBlockAndroid() {
        val empty = mock(CarPlayController::class.java).also(controllers::add)
        `when`(empty.nowPlayingSnapshot()).thenReturn(CarPlayNowPlaying())
        CarPlayMediaSession.attach(app, empty)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(ecarx.isEmpty())
        CarPlayMediaSession.detach(empty)
        MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
        attach("First real media")
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue((field(CarPlayMediaSession, "session").get(CarPlayMediaSession) as MediaSession).isActive)
    }

    @Test fun lateRegistrationTokenMustBeCleanedBeforeAndroidCanActivate() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var worker: Thread? = null
        registerAction = { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
        field(engine, "worker").set(engine, Executor { task ->
            worker = Thread(task, "test-late-media-token").also { it.start() }
        })
        try {
            val vendor = attach("Registering ECARX")
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            CarPlayMediaSession.detach(vendor.controller)
            MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
            attach("Android waiting for late token")
            CarPlayMediaSession.onMediaAudioChanged(true)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(field(CarPlayMediaSession, "session").get(CarPlayMediaSession))
            assertTrue(CarPlayMediaSession.diagnosticReport().contains("WAITING_ECARX_CLEANUP"))
        } finally {
            release.countDown()
            worker?.join(5_000)
            assertFalse("registration worker must finish", worker?.isAlive == true)
            registerAction = {}
            field(engine, "worker").set(engine, Executor { it.run() })
        }
        val transport = ecarx.single()
        assertEquals(1, transport.unregisterCalls)
        assertFalse(transport.registered)
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        assertTrue((field(CarPlayMediaSession, "session").get(CarPlayMediaSession) as MediaSession).isActive)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun hyGetsTheNewSameSizeCoverWithoutChangingStandardMetadataOrControls() {
        MediaSessionSettings.setHyArtworkBroadcast(app, true)
        MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
        val attached = attach("First", 7)
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        val session = spy(field(CarPlayMediaSession, "session").get(CarPlayMediaSession) as MediaSession)
        field(CarPlayMediaSession, "session").set(CarPlayMediaSession, session)
        val published = ArgumentCaptor.forClass(MediaMetadata::class.java)
        val first = song("First", 7).copy(elapsedMillis = 30_000)
        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(first)
        attached.now(first); shadowOf(Looper.getMainLooper()).idle()
        attached.cover(7, png(Color.RED)); awaitArtwork()
        verify(session, atLeastOnce()).setMetadata(published.capture())
        val oldArt = published.value.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)!!
        val updates = { shadowOf(app).broadcastIntents.filter { it.action == "com.hyphp.hywebview.HyMediaReceiver" } }
        assertEquals(2, updates().size)

        val next = song("Second", 8).copy(playing = false, elapsedMillis = 0)
        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(next)
        attached.now(next); shadowOf(Looper.getMainLooper()).idle()
        verify(session, atLeastOnce()).setMetadata(published.capture())
        assertEquals("Second", published.value.getString(MediaMetadata.METADATA_KEY_TITLE))
        assertNull(published.value.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON))
        assertEquals(3, updates().size)
        assertEquals("Second", updates().last().getStringExtra("getTrackName"))
        assertEquals("0", updates().last().getStringExtra("playState"))
        assertEquals("", updates().last().getStringExtra("getArtwork"))

        attached.cover(8, png(Color.BLUE)); awaitArtwork()
        verify(session, atLeastOnce()).setMetadata(published.capture())
        val standard = published.value
        val newArt = standard.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)!!
        assertEquals(oldArt.rowBytes, newArt.rowBytes)
        assertEquals(Color.BLUE, newArt.getPixel(0, 0))
        assertSame(newArt, standard.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART))
        assertEquals(90_000L, standard.getLong(MediaMetadata.METADATA_KEY_DURATION))
        assertEquals("Second", standard.getString(MediaMetadata.METADATA_KEY_TITLE))
        assertEquals(4, updates().size)
        val update = updates().last()
        assertEquals("com.hyphp.hywebview", update.`package`)
        assertEquals("dashboard", update.getStringExtra("method"))
        assertEquals("Second", update.getStringExtra("getTrackName"))
        assertEquals("90000", update.getStringExtra("getDuration"))
        assertEquals("0", update.getStringExtra("playState"))
        assertEquals(app.packageName, update.getStringExtra("pkgName"))
        val image = java.net.URL(update.getStringExtra("getArtwork")).openStream().use {
            android.graphics.BitmapFactory.decodeStream(it)
        }!!
        assertEquals(Color.BLUE, image.getPixel(0, 0))

        val third = next.copy(title = "Third")
        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(third)
        attached.now(third); shadowOf(Looper.getMainLooper()).idle()
        attached.cover(8, png(Color.GREEN)); awaitArtwork()
        val latest = updates().last()
        assertEquals("Third", latest.getStringExtra("getTrackName"))
        assertNotEquals(update.getStringExtra("getArtwork"), latest.getStringExtra("getArtwork"))
        val latestImage = java.net.URL(latest.getStringExtra("getArtwork")).openStream().use {
            android.graphics.BitmapFactory.decodeStream(it)
        }!!
        assertEquals(Color.GREEN, latestImage.getPixel(0, 0))
        assertTrue(ecarx.isEmpty())
        verify(attached.controller, never()).sendMediaButton(anyInt())
        verify(attached.controller, never()).requestSiri()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun hyCachedCoverWaitsForAnActiveSessionAndIgnoresProgressAndStaleArtwork() {
        MediaSessionSettings.setHyArtworkBroadcast(app, true)
        MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
        val attached = attach("Cached", 7)
        val updates = { shadowOf(app).broadcastIntents.filter { it.action == "com.hyphp.hywebview.HyMediaReceiver" } }
        attached.cover(7, png()); awaitArtwork()
        assertTrue(updates().isEmpty())
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, updates().size)
        val next = song("Cached", 7).copy(elapsedMillis = 2_000)
        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(next)
        attached.now(next); shadowOf(Looper.getMainLooper()).idle()
        attached.cover(99, png()); awaitArtwork()
        attached.cover(7, byteArrayOf(1, 2, 3)); awaitArtwork()
        assertEquals(1, updates().size)
        CarPlayMediaSession.detach(attached.controller)
        attached.cover(7, png()); awaitArtwork()
        attached.now(song("Stale", 7)); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, updates().size)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun hyCoverBeforeMetadataAndRapidSwitchesUseOnlyTheCurrentSnapshot() {
        MediaSessionSettings.setHyArtworkBroadcast(app, true)
        MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
        val attached = attach("First", 7)
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        attached.cover(8, png(Color.BLUE)); awaitArtwork()
        assertEquals(1, hyUpdates().size)
        assertEquals("First", hyUpdates().single().getStringExtra("getTrackName"))
        assertEquals("", hyUpdates().single().getStringExtra("getArtwork"))
        val second = song("Second", 8)
        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(second)
        attached.now(second); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, hyUpdates().size)
        assertEquals("Second", hyUpdates().last().getStringExtra("getTrackName"))
        val uri = hyUpdates().last().getStringExtra("getArtwork")

        val paused = second.copy(playing = false, elapsedMillis = 2_000)
        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(paused)
        attached.now(paused); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(3, hyUpdates().size)
        assertEquals("0", hyUpdates().last().getStringExtra("playState"))
        assertEquals(uri, hyUpdates().last().getStringExtra("getArtwork"))
        val resumed = paused.copy(playing = true)
        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(resumed)
        attached.now(resumed); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(4, hyUpdates().size)
        val progress = resumed.copy(elapsedMillis = 60_000)
        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(progress)
        attached.now(progress); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(4, hyUpdates().size)

        val third = song("Third", 9)
        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(third)
        attached.cover(8, png(Color.RED)); awaitArtwork()
        assertEquals(4, hyUpdates().size)
        attached.now(third)
        val fourth = song("Fourth", 10).copy(elapsedMillis = 0)
        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(fourth)
        attached.now(fourth)
        attached.cover(9, png(Color.RED)); awaitArtwork()
        assertEquals(5, hyUpdates().size)
        assertEquals("Fourth", hyUpdates().last().getStringExtra("getTrackName"))
        assertEquals("", hyUpdates().last().getStringExtra("getArtwork"))
        attached.cover(10, png(Color.GREEN)); awaitArtwork()
        assertEquals(6, hyUpdates().size)
        assertEquals("Fourth", hyUpdates().last().getStringExtra("getTrackName"))
        val bitmap = java.net.URL(hyUpdates().last().getStringExtra("getArtwork")).openStream().use {
            android.graphics.BitmapFactory.decodeStream(it)
        }!!
        assertEquals(Color.GREEN, bitmap.getPixel(0, 0))
        CarPlayMediaSession.detach(attached.controller)
        val replacement = attach("Replacement", 10)
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        attached.cover(10, png(Color.RED)); awaitArtwork()
        attached.now(fourth); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(7, hyUpdates().size)
        assertEquals("Replacement", hyUpdates().last().getStringExtra("getTrackName"))
        assertEquals("", hyUpdates().last().getStringExtra("getArtwork"))
        replacement.cover(10, png(Color.BLUE)); awaitArtwork()
        assertEquals("Replacement", hyUpdates().last().getStringExtra("getTrackName"))
    }

    @Test fun releasedStandardCallbackCannotControlReattachedSameController() {
        val attached = attach("Same controller")
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        val oldCallback = field(CarPlayMediaSession, "callback").get(CarPlayMediaSession) as MediaSession.Callback
        CarPlayMediaSession.detach(attached.controller)
        CarPlayMediaSession.attach(app, attached.controller)
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        oldCallback.onPlay(); oldCallback.onPause(); oldCallback.onSkipToNext()
        verify(attached.controller, never()).sendMediaButton(anyInt())
        val current = field(CarPlayMediaSession, "callback").get(CarPlayMediaSession) as MediaSession.Callback
        current.onSkipToNext()
        verify(attached.controller).sendMediaButton(CarPlayMediaButton.NEXT)
    }

    @Test fun ecarxRawMusicKeysPassThroughTheWindowAccessibilityAndStandardSession() {
        val attached = attach("Wheel")
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        val host = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        val service = Robolectric.buildService(WheelKeyService::class.java).create().get()
        try {
            field(host, "controller").set(host, attached.controller)
            field(host, "activeAirPlaySession").set(host, mock(run.jianyun.coplay.airplay.AirPlaySession::class.java))
            service.session = { attached.controller }
            service.sendMedia = { index, handles -> CarPlayMediaSession.onVehicleKey(attached.controller, index, handles, "wheel-service") }
            WheelZoomSettings.setMediaPlayPause(app, true)
            val ecarxNext = CarPlayMediaButton.ECARX_OFFSET + KeyEvent.KEYCODE_MEDIA_NEXT
            WheelZoomSettings.assign(app, WheelZoomSettings.Role.MEDIA_PLAY_PAUSE,
                WheelKey.of(KeyEvent(KeyEvent.ACTION_DOWN, ecarxNext)))
            val onKey = service.javaClass.getDeclaredMethod("onKeyEvent", KeyEvent::class.java).apply { isAccessible = true }
            val callback = field(CarPlayMediaSession, "callback").get(CarPlayMediaSession) as MediaSession.Callback
            val events = listOf(KeyEvent.KEYCODE_MEDIA_NEXT, ecarxNext, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE).flatMap { code ->
                listOf(KeyEvent(KeyEvent.ACTION_DOWN, code), KeyEvent(KeyEvent.ACTION_UP, code))
            }
            for (event in events) {
                assertFalse(host.dispatchKeyEvent(event))
                assertEquals(false, onKey.invoke(service, event))
                assertFalse(callback.onMediaButtonEvent(Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, event)))
            }
            verify(attached.controller, never()).sendMediaButton(anyInt())
            val dispatch = CarPlayMediaSession.javaClass.declaredMethods.single { it.name == "dispatchMediaCenter" }
                .apply { isAccessible = true }
            assertEquals(true, dispatch.invoke(CarPlayMediaSession,
                field(CarPlayMediaSession, "mediaCenterOwner").get(CarPlayMediaSession), CarPlayMediaButton.NEXT))
            shadowOf(Looper.getMainLooper()).idle()
            verify(attached.controller, times(1)).sendMediaButton(CarPlayMediaButton.NEXT)
            callback.onPause()
            verify(attached.controller).sendMediaButton(CarPlayMediaButton.PAUSE)

            ecarx.single().alive = false
            clearInvocations(attached.controller)
            for (event in events) {
                assertFalse(host.dispatchKeyEvent(event))
                assertEquals(false, onKey.invoke(service, event))
                assertFalse(callback.onMediaButtonEvent(Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, event)))
            }
            verify(attached.controller, never()).sendMediaButton(anyInt())
        } finally {
            service.onDestroy()
            (field(host, "mainHandler").get(host) as android.os.Handler).removeCallbacksAndMessages(null)
            for (name in listOf("teardownExecutor")) {
                (field(host, name).get(host) as java.util.concurrent.ExecutorService).shutdownNow()
            }
        }
    }

    private fun hyUpdates() = shadowOf(app).broadcastIntents.filter {
        it.action == "com.hyphp.hywebview.HyMediaReceiver"
    }

    private fun report(attached: Attached, now: CarPlayNowPlaying) {
        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(now)
        attached.now(now); shadowOf(Looper.getMainLooper()).idle()
    }

    private fun loseFocusWhilePlaying(attached: Attached, sink: AndroidMediaSink) {
        report(attached, song("Lost"))
        clearInvocations(attached.controller)
        `when`(sink.mediaPlaybackSuspended()).thenReturn(true)
        assertTrue(CarPlayMediaSession.onMediaFocusLost(attached.controller))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun permanentFocusLossPausesOnceRetriesOnceYieldsTheSourceAndKeepsRegistration() {
        val sink = mock(AndroidMediaSink::class.java)
        val attached = attach("Lost", sink = sink)
        activate(attached)
        val transport = ecarx.single()
        loseFocusWhilePlaying(attached, sink)
        verify(attached.controller, times(1)).sendMediaButton(CarPlayMediaButton.PAUSE)
        assertTrue(transport.registered)
        assertEquals(0, transport.unregisterCalls)
        assertFalse(transport.frames.last().first.playing)
        assertFalse(CarPlayMediaSession.ownershipView().let { !it.held })
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        verify(attached.controller, times(2)).sendMediaButton(CarPlayMediaButton.PAUSE)
        shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.SECONDS)
        verify(attached.controller, times(2)).sendMediaButton(CarPlayMediaButton.PAUSE)
        assertTrue(CarPlayMediaSession.diagnosticReport().contains("held=true displaced=true"))
    }

    @Test fun afterALossNoVehicleOrHeadUnitPathReachesTheIphoneEvenWithoutRegistration() {
        val sink = mock(AndroidMediaSink::class.java)
        val attached = attach("Lost", sink = sink)
        activate(attached)
        loseFocusWhilePlaying(attached, sink)
        report(attached, song("Lost").copy(playing = false))
        CarPlayMediaSession.detach(attached.controller)
        val again = attach("Lost", sink = sink)
        activate(again)
        ecarx.last().alive = false
        clearInvocations(again.controller)
        assertEquals(MediaKeyRoute.DROP,
            CarPlayMediaSession.onVehicleKey(again.controller, CarPlayMediaButton.NEXT, headUnitHandles = false, "test"))
        assertFalse(CarPlayMediaSession.onSystemPause())
        assertTrue(CarPlayMediaSession.dispatchUiMediaCommand(CarPlayMediaButton.NEXT))
        shadowOf(Looper.getMainLooper()).idle()
        verify(again.controller, never()).sendMediaButton(CarPlayMediaButton.NEXT)
        verify(again.controller, never()).sendMediaButton(CarPlayMediaButton.PLAY)
    }

    @Test fun userResumeRestoresOutputReclaimsTheSourceAndPlaysInThatOrder() {
        val sink = mock(AndroidMediaSink::class.java)
        val attached = attach("Lost", sink = sink)
        activate(attached)
        loseFocusWhilePlaying(attached, sink)
        report(attached, song("Lost").copy(playing = false))
        val claims = ecarx.single().claims
        clearInvocations(attached.controller, sink)
        assertTrue(CarPlayMediaSession.dispatchUiMediaCommand(CarPlayMediaButton.PLAY_PAUSE))
        shadowOf(Looper.getMainLooper()).idle()
        val order = inOrder(sink, attached.controller)
        order.verify(sink).onMediaPlaybackResumed()
        order.verify(attached.controller).sendMediaButton(CarPlayMediaButton.PLAY)
        verify(attached.controller, never()).sendMediaButton(CarPlayMediaButton.PLAY_PAUSE)
        verify(attached.controller, times(1)).sendMediaButton(anyInt())
        assertEquals(claims + 1, ecarx.single().claims)
        assertFalse(CarPlayMediaSession.ownershipView().held)
        `when`(sink.mediaPlaybackSuspended()).thenReturn(false)
        assertTrue(CarPlayMediaSession.dispatchUiMediaCommand(CarPlayMediaButton.NEXT))
        verify(attached.controller).sendMediaButton(CarPlayMediaButton.NEXT)
    }

    @Test fun headUnitSourceSelectAfterALossResumesThroughTheVendorCallback() {
        val platform = Platform().also { callbackPlatform = it }
        val sink = mock(AndroidMediaSink::class.java)
        val attached = attach("Select", sink = sink)
        activate(attached)
        loseFocusWhilePlaying(attached, sink)
        clearInvocations(attached.controller)
        assertTrue(checkNotNull(platform.service.client).onSourceSelected(6))
        shadowOf(Looper.getMainLooper()).idle()
        verify(attached.controller).sendMediaButton(CarPlayMediaButton.PLAY)
        verify(sink).onMediaPlaybackResumed()
        assertFalse(CarPlayMediaSession.ownershipView().held)
    }

    @Test fun displacedReconnectStaysSuspendedHoldsThePublicationAndPausesIosAutoResume() {
        val sink = mock(AndroidMediaSink::class.java)
        val attached = attach("Lost", sink = sink)
        val first = activate(attached)
        loseFocusWhilePlaying(attached, sink)
        report(attached, song("Lost").copy(playing = false))
        clearInvocations(sink, attached.controller)
        CarPlayMediaSession.onSessionEnded(first)
        shadowOf(Looper.getMainLooper()).idle()
        verify(sink, never()).onMediaSessionReset()
        val second = mock(AirPlaySession::class.java)
        `when`(attached.controller.activeAirPlaySession()).thenReturn(second)
        CarPlayMediaSession.onSessionActive(attached.controller, second)
        shadowOf(Looper.getMainLooper()).idle()
        verify(sink).suspendMediaOutput()
        assertEquals(0, ecarx.last().claims)
        assertTrue(CarPlayMediaSession.ownershipView().held)
        assertEquals(AutoPlayRecovery.Action.GIVE_UP, AutoPlayRecovery().apply { reset() }.check(false, CarPlayMediaSession.ownershipView()))
        report(attached, song("Lost"))
        verify(attached.controller, times(1)).sendMediaButton(CarPlayMediaButton.PAUSE)
        assertFalse(ecarx.last().frames.last().first.playing)
        assertEquals(0, ecarx.last().claims)
    }

    @Test fun presentSessionEndResetsAndANewOutputStartsNormally() {
        val sink = mock(AndroidMediaSink::class.java)
        val attached = attach("Present", sink = sink)
        val phone = activate(attached)
        CarPlayMediaSession.onSessionEnded(phone)
        shadowOf(Looper.getMainLooper()).idle()
        verify(sink).onMediaSessionReset()
        val fresh = mock(AndroidMediaSink::class.java)
        CarPlayMediaSession.onOutputAttached(fresh)
        verify(fresh, never()).suspendMediaOutput()
    }

    @Test fun aNewOutputAttachedWhileDisplacedStartsSuspendedUntilExit() {
        val sink = mock(AndroidMediaSink::class.java)
        val attached = attach("Lost", sink = sink)
        activate(attached)
        loseFocusWhilePlaying(attached, sink)
        CarPlayMediaSession.detach(attached.controller)
        val replacement = mock(AndroidMediaSink::class.java)
        CarPlayMediaSession.onOutputAttached(replacement)
        verify(replacement).suspendMediaOutput()
        verify(sink, never()).onMediaSessionReset()
        CarPlayMediaSession.onUserExit()
        val afterExit = mock(AndroidMediaSink::class.java)
        CarPlayMediaSession.onOutputAttached(afterExit)
        verify(afterExit, never()).suspendMediaOutput()
    }

    @Test fun endingTheSessionCancelsPendingPauseRetries() {
        val sink = mock(AndroidMediaSink::class.java)
        val attached = attach("Lost", sink = sink)
        val phone = activate(attached)
        loseFocusWhilePlaying(attached, sink)
        verify(attached.controller, times(1)).sendMediaButton(CarPlayMediaButton.PAUSE)
        CarPlayMediaSession.onSessionEnded(phone)
        shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.SECONDS)
        verify(attached.controller, times(1)).sendMediaButton(CarPlayMediaButton.PAUSE)
    }

    @Test fun androidModeWheelPlayResumesAfterALossAndOtherKeysAreDropped() {
        MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
        val sink = mock(AndroidMediaSink::class.java)
        val attached = attach("Android", sink = sink)
        activate(attached)
        loseFocusWhilePlaying(attached, sink)
        val session = field(CarPlayMediaSession, "session").get(CarPlayMediaSession) as MediaSession
        assertFalse(session.isActive)
        val callback = field(CarPlayMediaSession, "callback").get(CarPlayMediaSession) as MediaSession.Callback
        clearInvocations(attached.controller)
        fun key(code: Int) = Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, code))
        assertTrue(callback.onMediaButtonEvent(key(KeyEvent.KEYCODE_MEDIA_NEXT)))
        verify(attached.controller, never()).sendMediaButton(anyInt())
        assertTrue(callback.onMediaButtonEvent(key(KeyEvent.KEYCODE_MEDIA_PLAY)))
        shadowOf(Looper.getMainLooper()).idle()
        verify(attached.controller).sendMediaButton(CarPlayMediaButton.PLAY)
        assertTrue(session.isActive)
        assertFalse(CarPlayMediaSession.ownershipView().held)
    }

    @Test fun phoneResumeEdgeAfterAConfirmedPauseReclaimsWithoutSendingPlay() {
        val sink = mock(AndroidMediaSink::class.java)
        val attached = attach("Edge", sink = sink)
        activate(attached)
        loseFocusWhilePlaying(attached, sink)
        report(attached, song("Edge").copy(playing = false, elapsedMillis = 1_000))
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        clearInvocations(attached.controller, sink)
        report(attached, song("Edge").copy(elapsedMillis = 1_000))
        report(attached, song("Edge").copy(elapsedMillis = 2_000))
        verify(sink, never()).onMediaPlaybackResumed()
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        verify(sink).onMediaPlaybackResumed()
        verify(attached.controller, never()).sendMediaButton(anyInt())
        assertFalse(CarPlayMediaSession.ownershipView().held)
    }

    private data class Attached(val controller: CarPlayController,
        val now: (CarPlayNowPlaying) -> Unit, val cover: (Int, ByteArray) -> Unit)
    @Test fun identicalArtworkBytesWithANewTransferIdReuseTheBitmapAndClusterUri() {
        val attached = attach("Same track", 7)
        val bytes = png(Color.BLUE)
        attached.cover(7, bytes); awaitArtwork()
        val firstBitmap = field(CarPlayMediaSession, "artwork").get(CarPlayMediaSession) as Bitmap
        val firstUri = field(CarPlayMediaSession, "artworkUri").get(CarPlayMediaSession) as Uri
        assertNotNull(firstUri)

        val next = song("Same track", 8)
        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(next)
        attached.now(next); shadowOf(Looper.getMainLooper()).idle()
        attached.cover(8, bytes); awaitArtwork()

        val bitmaps = field(CarPlayMediaSession, "artworkCache").get(CarPlayMediaSession) as MutableMap<Int, Bitmap?>
        val uris = field(CarPlayMediaSession, "clusterArtworkUris").get(CarPlayMediaSession) as MutableMap<Int, Uri>
        assertSame(firstBitmap, bitmaps[8])
        assertEquals(firstUri, uris[8])
        assertTrue(CarPlayMediaSession.artworkDiagnosticReport().contains("published=1"))
    }

    @Test fun artworkTransferIdChangesDoNotRepublishTheSameMediaCenterTrack() {
        val attached = attach("Stable track", 7)
        val initial = song("Stable track", 7).copy(elapsedMillis = 30_000)
        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(initial)
        attached.now(initial); shadowOf(Looper.getMainLooper()).idle()
        val transport = ecarx.single()
        val before = transport.frames.size

        val next = initial.copy(artworkTransferId = 8)
        `when`(attached.controller.nowPlayingSnapshot()).thenReturn(next)
        attached.now(next); shadowOf(Looper.getMainLooper()).idle()

        assertEquals(before, transport.frames.size)
        assertEquals(7, transport.frames.last().first.artworkTransferId)
    }

    private fun attach(title: String?, artwork: Int? = null, sink: AndroidMediaSink = mock(AndroidMediaSink::class.java)): Attached {
        val controller = mock(CarPlayController::class.java).also(controllers::add)
        `when`(controller.nowPlayingSnapshot()).thenReturn(if (title == null) CarPlayNowPlaying() else song(title, artwork))
        var now: ((CarPlayNowPlaying) -> Unit)? = null
        var cover: ((Int, ByteArray) -> Unit)? = null
        doAnswer { now = it.getArgument(0); null }.`when`(controller).nowPlayingListener = any()
        doAnswer { cover = it.getArgument(0); null }.`when`(controller).artworkListener = any()
        CarPlayBackgroundSession.store(controller, sink, 800, 480, this,
            CarPlaySessionDisplay(800, 480, Surface.ROTATION_0, false, false, 800, 480)) {}
        CarPlayBackgroundSession.active = true
        CarPlayMediaSession.attach(app, controller)
        shadowOf(Looper.getMainLooper()).idle()
        return Attached(controller, checkNotNull(now), checkNotNull(cover))
    }
    private fun activate(attached: Attached): AirPlaySession {
        val phone = mock(AirPlaySession::class.java)
        `when`(attached.controller.activeAirPlaySession()).thenReturn(phone)
        CarPlayMediaSession.onSessionActive(attached.controller, phone)
        shadowOf(Looper.getMainLooper()).idle()
        return phone
    }
    private fun awaitArtwork() {
        val queue = field(CarPlayMediaSession, "artworkQueue").get(CarPlayMediaSession) as NowPlayingArtworkQueue<*>
        val done = CountDownLatch(1)
        queue.execute(Runnable { done.countDown() }); assertTrue(done.await(5, TimeUnit.SECONDS))
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun png(color: Int = Color.TRANSPARENT): ByteArray {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return try { java.io.ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }
        finally { bitmap.recycle() }
    }
    private fun androidActivationRetryPending(): Boolean {
        val handler = field(CarPlayMediaSession, "mainHandler").get(CarPlayMediaSession) as android.os.Handler
        val retry = field(CarPlayMediaSession, "retryAndroidActivation").get(CarPlayMediaSession) as Runnable
        return handler.hasCallbacks(retry)
    }
    private fun mediaCenterRegistered(controller: CarPlayController? = null): Boolean {
        val entry = field(CarPlayMediaSession, "mediaCenterOwner").get(CarPlayMediaSession) ?: return false
        val owner = field(entry, "controller").get(entry)
        return (controller == null || owner === controller) &&
            (engine as run.jianyun.coplay.mediacenter.MediaCenterSessionEngine).ownsCallbacks(entry)
    }
    private fun musicTransact(binder: IBinder, code: Int, vararg values: Int): Int {
        val data = Parcel.obtain().apply { writeInterfaceToken("ecarx.xsf.mediacenter.IMusicClient"); values.forEach(::writeInt) }
        val reply = Parcel.obtain()
        assertTrue(binder.transact(code, data, reply, 0))
        reply.readException()
        return reply.readInt()
    }
    private fun tickEngine() { (engine as run.jianyun.coplay.mediacenter.MediaCenterSessionEngine).tick() }
    private fun song(title: String, artwork: Int? = null) = CarPlayNowPlaying(title = title, artworkTransferId = artwork, durationMillis = 90_000, playing = true)
    private fun singleton(name: String): Any = checkNotNull(Class.forName(name).getField("INSTANCE").get(null))
    private fun field(target: Any, name: String) = target.javaClass.getDeclaredField(name).apply { isAccessible = true }

    private inner class Transport : MediaCenterTransport {
        override var registered = false
        var alive = true
        override val connected get() = alive
        val frames = mutableListOf<Pair<CarPlayNowPlaying, Uri?>>()
        var unregisterCalls = 0
        var claims = 0
        override fun connect() = Unit
        override fun register(now: CarPlayNowPlaying, artwork: Uri?) { registerAction(); registered = true }
        override fun requestPlay(): Boolean { claims++; return claim }
        override fun publish(now: CarPlayNowPlaying, artwork: Uri?): Boolean { frames += now to artwork; return accepted }
        override fun clear() = Unit
        override fun unregister(): Boolean {
            unregisterCalls++; unregisterAction()
            if (unregisterResult) registered = false
            return unregisterResult
        }
        override fun close() = Unit
    }
}
