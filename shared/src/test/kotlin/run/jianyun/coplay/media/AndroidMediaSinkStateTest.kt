package run.jianyun.coplay.media

import android.media.AudioManager
import android.media.AudioTrack
import run.jianyun.coplay.airplay.AudioCodecKind
import run.jianyun.coplay.airplay.AudioFormat
import run.jianyun.coplay.airplay.AudioStreamId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAudioTrack

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class AndroidMediaSinkStateTest {
    @Test
    @Config(shadows = [PlaybackTrack::class])
    fun manualReselectionRequiresMusicAndStopsWhileThePhoneRequestsDucking() {
        val sink = AndroidMediaSink()
        val music = AudioStreamId(102, "media")
        try {
            assertFalse(sink.canReselectMediaSource())
            sink.onAudioStarted(music, AudioFormat(AudioCodecKind.LPCM, 48000, 2, 102, "media"), 0)
            assertTrue(sink.canReselectMediaSource())
            sink.onAudioDuck(true)
            assertFalse(sink.canReselectMediaSource())
            sink.onAudioDuck(false)
            assertTrue(sink.canReselectMediaSource())
            sink.onAudioStopped(music)
            assertFalse(sink.canReselectMediaSource())
        } finally {
            sink.close()
        }
    }

    @Test
    @Config(shadows = [PlaybackTrack::class])
    fun phoneStopReturnsAfterTheWorkerPausesFlushesAndReleasesTheTrack() {
        val outputReady = CountDownLatch(1)
        PlaybackTrack.events.clear()
        val sink = AndroidMediaSink(onAudioDiagnostic = {
            if (it.startsWith("Audio: ready audioType=telephony")) outputReady.countDown()
        })
        val id = AudioStreamId(100, "telephony")
        try {
            sink.onAudioStarted(id, AudioFormat(AudioCodecKind.LPCM, 48000, 1, 100, "telephony"), 0)
            assertTrue("phone output never created", outputReady.await(2, TimeUnit.SECONDS))
            sink.onAudioStopped(id)
            assertEquals(listOf("pause", "flush", "release"), PlaybackTrack.events)
        } finally {
            sink.close()
        }
    }

    @Test
    @Config(shadows = [PlaybackTrack::class])
    fun permanentLossClosesTheOutputAndTheSameStreamTakesFocusOnResume() {
        PlaybackTrack.events.clear()
        val reports = LinkedBlockingQueue<String>()
        val sink = AndroidMediaSink(context = RuntimeEnvironment.getApplication(), audioFocusEnabled = true,
            mediaChannel = AudioManager.STREAM_MUSIC, onAudioDiagnostic = {
                if (it.startsWith("Audio: focus requested") || it.startsWith("Audio: stopped media output")) reports.add(it)
            })
        var pauses = 0
        sink.onPermanentMediaFocusLoss = {
            pauses++
            true
        }
        try {
            sink.onAudioStarted(AudioStreamId(102, "media"), AudioFormat(AudioCodecKind.LPCM, 48000, 2, 102, "media"), 0)
            assertTrue(reports.poll(2, TimeUnit.SECONDS)?.contains("channel=MEDIA gain=1 granted=1") == true)

            sink.onMediaAudioFocusChanged(AudioManager.AUDIOFOCUS_LOSS)
            assertEquals("Audio: stopped media output on permanent focus loss type=102", reports.poll(2, TimeUnit.SECONDS))
            assertEquals(listOf("pause", "flush", "release"), PlaybackTrack.events)
            assertEquals(1, pauses)
            sink.onMediaAudioFocusChanged(AudioManager.AUDIOFOCUS_GAIN)
            assertTrue(sink.diagnosticReport().contains("mediaSuspended=true"))

            sink.onMediaPlaybackResumed()
            assertTrue(reports.poll(2, TimeUnit.SECONDS)?.contains("channel=MEDIA gain=1 granted=1") == true)
            assertTrue(sink.diagnosticReport().contains("mediaGrantFact=true"))
            assertEquals(1, pauses)
        } finally {
            sink.close()
        }
    }

    @Test
    @Config(shadows = [PlaybackTrack::class])
    fun sessionResetLetsTheSameStreamTakeFocusAgainWithoutClosingTheSink() {
        PlaybackTrack.events.clear()
        val reports = LinkedBlockingQueue<String>()
        val sink = AndroidMediaSink(context = RuntimeEnvironment.getApplication(), audioFocusEnabled = true,
            mediaChannel = AudioManager.STREAM_MUSIC, onAudioDiagnostic = {
                if (it.startsWith("Audio: focus requested") || it.startsWith("Audio: stopped media output")) reports.add(it)
            })
        try {
            sink.onAudioStarted(AudioStreamId(103, "media"), AudioFormat(AudioCodecKind.LPCM, 48000, 2, 103, "media"), 0)
            assertTrue(reports.poll(2, TimeUnit.SECONDS)?.contains("channel=MEDIA gain=1 granted=1") == true)
            sink.onMediaAudioFocusChanged(AudioManager.AUDIOFOCUS_LOSS)
            assertEquals("Audio: stopped media output on permanent focus loss type=103", reports.poll(2, TimeUnit.SECONDS))

            sink.onMediaSessionReset()
            assertTrue(reports.poll(2, TimeUnit.SECONDS)?.contains("channel=MEDIA gain=1 granted=1") == true)
            val report = sink.diagnosticReport()
            assertTrue(report.contains("mediaSuspended=false"))
            assertTrue(report.contains("closed=false"))
        } finally {
            sink.close()
        }
    }

    @Implements(AudioTrack::class)
    class PlaybackTrack : ShadowAudioTrack() {
        @Implementation fun pause() { events += "pause" }
        @Implementation override fun flush() { events += "flush" }
        @Implementation fun release() { events += "release" }

        companion object {
            val events = CopyOnWriteArrayList<String>()
        }
    }

    @Test fun recreatingTheScreenRestoresItsActiveVideoState() {
        val sink = AndroidMediaSink()
        sink.onScreenStreamActive(110, true)
        sink.onScreenStreamActive(111, true)
        sink.onScreenStreamActive(111, false)
        val events = mutableListOf<Pair<Int, Boolean>>()
        sink.setScreenStreamActiveChangedListener { type, active -> events.add(type to active) }
        assertEquals(listOf(110 to true), events)
        sink.close()
        assertEquals(listOf(110 to true, 110 to false), events)
        val afterClose = mutableListOf<Pair<Int, Boolean>>()
        sink.setScreenStreamActiveChangedListener { type, active -> afterClose.add(type to active) }
        assertTrue(afterClose.isEmpty())
    }
}
