package run.jianyun.coplay

import android.media.AudioManager
import android.os.Looper
import android.view.Surface
import run.jianyun.coplay.airplay.AirPlaySession
import run.jianyun.coplay.airplay.AudioCodecKind
import run.jianyun.coplay.airplay.AudioFormat
import run.jianyun.coplay.airplay.AudioStreamId
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import run.jianyun.coplay.compat.AudioFocusRequestCompat
import run.jianyun.coplay.media.AndroidMediaSink
import run.jianyun.coplay.media.CarPlayNowPlaying
import run.jianyun.coplay.orchestration.CarPlayController
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 33], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class CarPlayMediaFocusForwardingTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val controllers = mutableListOf<CarPlayController>()
    private val sinks = mutableListOf<AndroidMediaSink>()

    @Before fun enableFocusAndGrantRequests() {
        MediaSessionSettings.setMode(app, MediaSessionMode.ANDROID)
        AirPlayPersistence.saveAudioFocusEnabled(app, false)
        AirPlayPersistence.saveDisableMediaKeyAudioFocus(app, false)
        shadowOf(app.getSystemService(AudioManager::class.java))
            .setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
    }

    @After fun cleanup() {
        controllers.forEach(CarPlayMediaSession::detach)
        sinks.forEach(AndroidMediaSink::close)
        CarPlayBackgroundSession.clear()
        AirPlayPersistence.saveDisableMediaKeyAudioFocus(app, false)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun currentMediaKeyFocusReachesMatchingSinkOutsideOwnerLocks() {
        val controller = mock(CarPlayController::class.java).also(controllers::add)
        val sink = spy(AndroidMediaSink()).also(sinks::add)
        doAnswer {
            assertFalse(Thread.holdsLock(CarPlayMediaSession))
            assertFalse(Thread.holdsLock(CarPlayBackgroundSession))
            it.callRealMethod()
        }.`when`(sink).onMediaAudioFocusChanged(anyInt())
        val listener = start(controller, sink)
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        verify(sink).onMediaAudioFocusChanged(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        verify(sink).onMediaAudioFocusChanged(AudioManager.AUDIOFOCUS_GAIN)
    }

    @Test fun oldControllerAndOldRequestCallbacksCannotAffectReplacementSink() {
        val firstController = mock(CarPlayController::class.java).also(controllers::add)
        val firstSink = spy(AndroidMediaSink()).also(sinks::add)
        val oldListener = start(firstController, firstSink)
        val secondController = mock(CarPlayController::class.java).also(controllers::add)
        val secondSink = spy(AndroidMediaSink()).also(sinks::add)
        val currentListener = start(secondController, secondSink)
        oldListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        verify(firstSink, never()).onMediaAudioFocusChanged(anyInt())
        verify(secondSink, never()).onMediaAudioFocusChanged(anyInt())
        currentListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        verify(secondSink).onMediaAudioFocusChanged(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        CarPlayMediaSession.detach(secondController)
        val replacement = start(secondController, secondSink)
        clearInvocations(secondSink)
        currentListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        verify(secondSink, never()).onMediaAudioFocusChanged(anyInt())
        replacement.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        verify(secondSink).onMediaAudioFocusChanged(AudioManager.AUDIOFOCUS_GAIN)
    }

    @Test fun backgroundSessionMismatchIsNotForwarded() {
        val controller = mock(CarPlayController::class.java).also(controllers::add)
        val sink = spy(AndroidMediaSink()).also(sinks::add)
        val listener = start(controller, sink)
        CarPlayBackgroundSession.clear()
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        verify(sink, never()).onMediaAudioFocusChanged(anyInt())
    }

    @Test fun immediateStartGrantIsForwardedWithoutWaitingForPlatformGainCallback() {
        val controller = mock(CarPlayController::class.java).also(controllers::add)
        val sink = spy(AndroidMediaSink()).also(sinks::add)
        start(controller, sink, clearInitialGrant = false)
        verify(sink).onMediaAudioFocusChanged(AudioManager.AUDIOFOCUS_GAIN)
    }

    @Test fun immediateRegrantRestoresFocusButRejectedRequestDoesNot() {
        val controller = mock(CarPlayController::class.java).also(controllers::add)
        val sink = spy(AndroidMediaSink()).also(sinks::add)
        val listener = start(controller, sink)
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        clearInvocations(sink)
        val audio = shadowOf(app.getSystemService(AudioManager::class.java))
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        verify(sink, never()).onMediaAudioFocusChanged(AudioManager.AUDIOFOCUS_GAIN)
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        verify(sink).onMediaAudioFocusChanged(AudioManager.AUDIOFOCUS_GAIN)
    }

    @Test fun explicitIphonePlaybackResumeRetriesFocusAfterUnreturnedTransientCallLoss() {
        val controller = mock(CarPlayController::class.java).also(controllers::add)
        val sink = spy(AndroidMediaSink()).also(sinks::add)
        val listener = start(controller, sink)
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        clearInvocations(sink)
        CarPlayMediaSession::class.java.getDeclaredMethod("onIphonePlaying",
            CarPlayController::class.java, Boolean::class.javaPrimitiveType).apply { isAccessible = true }
            .invoke(CarPlayMediaSession, controller, true)
        shadowOf(Looper.getMainLooper()).idle()
        verify(sink, never()).onMediaPlaybackResumed()
        verify(sink).onMediaAudioFocusChanged(AudioManager.AUDIOFOCUS_GAIN)
    }

    @Test fun refusedResumedPlaybackFocusDoesNotUnmuteUntilAndroidGrantsIt() {
        val controller = mock(CarPlayController::class.java).also(controllers::add)
        val sink = spy(AndroidMediaSink()).also(sinks::add)
        val listener = start(controller, sink)
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        val audio = shadowOf(app.getSystemService(AudioManager::class.java))
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        clearInvocations(sink)
        CarPlayMediaSession::class.java.getDeclaredMethod("onIphonePlaying",
            CarPlayController::class.java, Boolean::class.javaPrimitiveType).apply { isAccessible = true }
            .invoke(CarPlayMediaSession, controller, true)
        shadowOf(Looper.getMainLooper()).idle()
        verify(sink, never()).onMediaAudioFocusChanged(AudioManager.AUDIOFOCUS_GAIN)
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        verify(sink).onMediaAudioFocusChanged(AudioManager.AUDIOFOCUS_GAIN)
    }

    @Test fun transientFocusLossDoesNotRetryUntilIphoneActuallyResumesPlaying() {
        val controller = mock(CarPlayController::class.java).also(controllers::add)
        val sink = spy(AndroidMediaSink()).also(sinks::add)
        val listener = start(controller, sink)
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        clearInvocations(sink)
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        verify(sink, never()).onMediaAudioFocusChanged(AudioManager.AUDIOFOCUS_GAIN)
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        verify(sink).onMediaAudioFocusChanged(AudioManager.AUDIOFOCUS_GAIN)
        clearInvocations(sink)
        CarPlayMediaSession::class.java.getDeclaredMethod("onIphonePlaying",
            CarPlayController::class.java, Boolean::class.javaPrimitiveType).apply { isAccessible = true }
            .invoke(CarPlayMediaSession, controller, true)
        shadowOf(Looper.getMainLooper()).idle()
        verify(sink, never()).onMediaAudioFocusChanged(AudioManager.AUDIOFOCUS_GAIN)
    }

    @Test fun queuedRealLossInvalidatesEarlierImmediateGrantBeforeItCanRestoreAudio() {
        val controller = mock(CarPlayController::class.java).also(controllers::add)
        val sink = spy(AndroidMediaSink()).also(sinks::add)
        val listener = start(controller, sink)
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        clearInvocations(sink)
        CarPlayMediaSession::class.java.getDeclaredMethod("regainFocusLocked").apply { isAccessible = true }
            .let { method -> synchronized(CarPlayMediaSession) { method.invoke(CarPlayMediaSession) } }
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        shadowOf(Looper.getMainLooper()).idle()
        verify(sink).onMediaAudioFocusChanged(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        verify(sink, never()).onMediaAudioFocusChanged(AudioManager.AUDIOFOCUS_GAIN)
    }

    @Test fun queuedImmediateGrantCannotRestoreAReleasedRequest() {
        val controller = mock(CarPlayController::class.java).also(controllers::add)
        val sink = spy(AndroidMediaSink()).also(sinks::add)
        val listener = start(controller, sink)
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        clearInvocations(sink)
        CarPlayMediaSession::class.java.getDeclaredMethod("regainFocusLocked").apply { isAccessible = true }
            .let { method -> synchronized(CarPlayMediaSession) { method.invoke(CarPlayMediaSession) } }
        CarPlayMediaSession.detach(controller)
        shadowOf(Looper.getMainLooper()).idle()
        verify(sink, never()).onMediaAudioFocusChanged(AudioManager.AUDIOFOCUS_GAIN)
    }

    @Test fun everyMediaSessionReleaseResetsTheMatchingSinkOutsideOwnerLocks() {
        val controller = mock(CarPlayController::class.java).also(controllers::add)
        val sink = spy(AndroidMediaSink()).also(sinks::add)
        doAnswer {
            assertFalse(Thread.holdsLock(CarPlayMediaSession))
            assertFalse(Thread.holdsLock(CarPlayBackgroundSession))
            it.callRealMethod()
        }.`when`(sink).onMediaSessionReset()
        start(controller, sink)
        val first = mock(AirPlaySession::class.java)
        val second = mock(AirPlaySession::class.java)
        `when`(controller.activeAirPlaySession()).thenReturn(first)
        CarPlayMediaSession.onSessionActive(controller, first)
        verify(sink, never()).onMediaSessionReset()

        `when`(controller.activeAirPlaySession()).thenReturn(second)
        CarPlayMediaSession.onSessionActive(controller, second)
        verify(sink, times(1)).onMediaSessionReset()
        CarPlayMediaSession.onSessionEnded(second)
        verify(sink, times(2)).onMediaSessionReset()
        CarPlayMediaSession.onSessionEnded(second)
        verify(sink, times(2)).onMediaSessionReset()

        val replacement = mock(CarPlayController::class.java).also(controllers::add)
        `when`(replacement.nowPlayingSnapshot()).thenReturn(CarPlayNowPlaying())
        CarPlayMediaSession.attach(app, replacement)
        verify(sink, times(3)).onMediaSessionReset()
        CarPlayMediaSession.detach(replacement)
        verify(sink, times(3)).onMediaSessionReset()

        start(controller, sink)
        verify(sink, never()).onMediaSessionReset()
        CarPlayMediaSession.detach(controller)
        verify(sink, times(1)).onMediaSessionReset()
    }

    @Test fun endingOrReplacingASuspendedSessionLetsTheSameSinkTakeMediaFocusAgain() {
        val controller = mock(CarPlayController::class.java).also(controllers::add)
        `when`(controller.nowPlayingSnapshot()).thenReturn(CarPlayNowPlaying())
        val reports = LinkedBlockingQueue<String>()
        val sink = AndroidMediaSink(context = app, audioFocusEnabled = true, mediaChannel = AudioManager.STREAM_MUSIC,
            onAudioDiagnostic = {
                if (it.startsWith("Audio: focus requested") || it.startsWith("Audio: stopped media output")) reports.add(it)
            }).also(sinks::add)
        CarPlayBackgroundSession.store(controller, sink, 800, 480, Any(),
            CarPlaySessionDisplay(800, 480, Surface.ROTATION_0, false, false, 800, 480)) {}
        CarPlayMediaSession.attach(app, controller)
        sink.onAudioStarted(AudioStreamId(102, "media"), AudioFormat(AudioCodecKind.LPCM, 48000, 2, 102, "media"), 0)
        assertTrue(reports.poll(2, TimeUnit.SECONDS)?.contains("channel=MEDIA gain=1 granted=1") == true)
        fun suspendMedia() {
            sink.onMediaAudioFocusChanged(AudioManager.AUDIOFOCUS_LOSS)
            assertEquals("Audio: stopped media output on permanent focus loss type=102", reports.poll(2, TimeUnit.SECONDS))
            assertTrue(sink.diagnosticReport().contains("mediaSuspended=true"))
        }
        fun regainedFocus() {
            assertTrue(reports.poll(2, TimeUnit.SECONDS)?.contains("channel=MEDIA gain=1 granted=1") == true)
            assertTrue(sink.diagnosticReport().contains("mediaSuspended=false"))
            assertTrue(sink.diagnosticReport().contains("closed=false"))
        }
        val first = mock(AirPlaySession::class.java)
        val second = mock(AirPlaySession::class.java)
        `when`(controller.activeAirPlaySession()).thenReturn(first)
        CarPlayMediaSession.onSessionActive(controller, first)
        suspendMedia()
        `when`(controller.activeAirPlaySession()).thenReturn(second)
        CarPlayMediaSession.onSessionActive(controller, second)
        regainedFocus()
        suspendMedia()
        CarPlayMediaSession.onSessionEnded(second)
        regainedFocus()
        suspendMedia()
        CarPlayMediaSession.detach(controller)
        regainedFocus()
    }

    private fun start(controller: CarPlayController, sink: AndroidMediaSink,
        clearInitialGrant: Boolean = true): AudioManager.OnAudioFocusChangeListener {
        `when`(controller.nowPlayingSnapshot()).thenReturn(CarPlayNowPlaying())
        CarPlayBackgroundSession.store(controller, sink, 800, 480, Any(),
            CarPlaySessionDisplay(800, 480, Surface.ROTATION_0, false, false, 800, 480)) {}
        CarPlayMediaSession.attach(app, controller)
        CarPlayMediaSession.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        if (clearInitialGrant) clearInvocations(sink)
        val request = ReflectionHelpers.getField<AudioFocusRequestCompat>(CarPlayMediaSession, "focusRequest")
        return ReflectionHelpers.getField(request, "listener")
    }
}
