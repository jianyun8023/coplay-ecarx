package run.jianyun.coplay.media

import android.media.AudioAttributes
import android.media.AudioFormat as AndroidAudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import run.jianyun.coplay.airplay.AudioCodecKind
import run.jianyun.coplay.airplay.AudioFormat
import run.jianyun.coplay.airplay.AudioStreamId
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, shadows = [NavigationAudioGainTest.TrackGain::class])
class NavigationAudioGainTest {
    @Test fun navigationGuidanceIsScaledAsWrittenAndNeverThroughTheTrack() {
        val sink = AndroidMediaSink(navigationAttenuationDb = -12)
        val format = AudioFormat(AudioCodecKind.LPCM, 48_000, 1, 96, "default")
        val create = AndroidMediaSink::class.java.getDeclaredMethod("audioRenderer",
            AudioStreamId::class.java, AudioFormat::class.java).apply { isAccessible = true }
        val renderer = create.invoke(sink, AudioStreamId(96, "default"), format)
        val type = renderer.javaClass
        val track = track()
        val native = RendererNativeFixture(renderer)
        try {
            type.getDeclaredField("mappedChannel").apply { isAccessible = true }.set(renderer, AudioChannel.NAVIGATION)
            type.getDeclaredField("track").apply { isAccessible = true }.set(renderer, track)
            type.getDeclaredField("fadeApplied").apply { isAccessible = true }.set(renderer, true)
            type.getDeclaredMethod("setNavigationAttenuationDb", Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(renderer, -12)
            val pcm = pcm16(10000, -10000)
            native.write(pcm)
            assertArrayEquals(pcm16(2512, -2512), pcm)
            native.write(pcm16(1000, -1000))
            val sample = type.getDeclaredMethod("logStatsIfDue", Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }
            sample.invoke(renderer, true, false)
            assertTrue(sink.diagnosticReport().contains("navigationDb=-12 inputPeak16=10000"))
            sample.invoke(renderer, true, false)
            assertTrue(sink.diagnosticReport().contains("inputPeak16=none"))
            native.write(pcm16(0, 0))
            sample.invoke(renderer, true, false)
            assertTrue(sink.diagnosticReport().contains("inputPeak16=0"))
            assertTrue(sink.diagnosticReport().contains("route=car audible=true targetDb=-12"))
            sink.setNavigationAttenuationDb(0)
            val next = pcm16(10000, -10000)
            native.write(next)
            assertArrayEquals(pcm16(10000, -10000), next)
            assertTrue(sink.diagnosticReport().contains("route=car audible=true targetDb=0"))
            type.getDeclaredMethod("applyNavigationAttenuation").apply { isAccessible = true }.invoke(renderer)
            assertTrue(TrackGain.volumes[track].isNullOrEmpty())
        } finally {
            sink.close()
            native.close()
            TrackGain.volumes.clear()
        }
    }

    @Test fun unmodifiedNavigationAndOtherAudioTracksKeepTheirVolume() {
        val manager = RuntimeEnvironment.getApplication()
            .getSystemService(android.content.Context.AUDIO_SERVICE) as AudioManager
        val streamBefore = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val sink = AndroidMediaSink()
        val type = Class.forName("run.jianyun.coplay.media.AudioRenderer")
        val fixtures = mutableListOf<RendererNativeFixture>()
        try {
            for (channel in AudioChannel.entries) {
                val renderer = AudioRenderer(
                    AudioFormat(AudioCodecKind.LPCM, 48_000, 1, 96, "media"),
                    false, false, 0, 0, AudioFocusCoordinator(null, false, false), 0, 300,
                    { _: String -> })
                val track = track()
                type.getDeclaredField("mappedChannel").apply { isAccessible = true }.set(renderer, channel)
                type.getDeclaredField("track").apply { isAccessible = true }.set(renderer, track)
                type.getDeclaredField("fadeApplied").apply { isAccessible = true }.set(renderer, true)
                val native = RendererNativeFixture(renderer).also(fixtures::add)
                type.getDeclaredMethod("setNavigationAttenuationDb", Int::class.javaPrimitiveType)
                    .apply { isAccessible = true }.invoke(renderer, 0)
                type.getDeclaredMethod("applyNavigationAttenuation")
                    .apply { isAccessible = true }.invoke(renderer)
                assertTrue(TrackGain.volumes[track].isNullOrEmpty())
                type.getDeclaredMethod("setNavigationAttenuationDb", Int::class.javaPrimitiveType)
                    .apply { isAccessible = true }.invoke(renderer, -20)
                assertTrue(TrackGain.volumes[track].isNullOrEmpty())
                type.getDeclaredMethod("applyNavigationAttenuation")
                    .apply { isAccessible = true }.invoke(renderer)
                assertTrue("Unexpected track volume for $channel", TrackGain.volumes[track].isNullOrEmpty())
                val pcm = pcm16(10000)
                native.write(pcm)
                assertArrayEquals("Unexpected change to $channel",
                    pcm16(if (channel == AudioChannel.NAVIGATION) 1000 else 10000), pcm)
            }
            assertEquals(streamBefore, manager.getStreamVolume(AudioManager.STREAM_MUSIC))
        } finally {
            sink.close()
            fixtures.forEach(RendererNativeFixture::close)
            TrackGain.volumes.clear()
        }
    }

    @Test fun sliderCallbackNeverBlocksOnDecoderReleaseMonitor() {
        val sink = AndroidMediaSink()
        val format = AudioFormat(AudioCodecKind.LPCM, 48_000, 1, 96, "default")
        val id = AudioStreamId(96, "default")
        val create = AndroidMediaSink::class.java.getDeclaredMethod("audioRenderer",
            AudioStreamId::class.java, AudioFormat::class.java).apply { isAccessible = true }
        val renderer = create.invoke(sink, id, format)
        val monitorTaken = CountDownLatch(1)
        val releaseMonitor = CountDownLatch(1)
        val codecThread = Thread({
            synchronized(renderer) {
                monitorTaken.countDown()
                releaseMonitor.await(5, TimeUnit.SECONDS)
            }
        }, "simulated-slow-codec-release")
        val ui = Executors.newSingleThreadExecutor()
        try {
            codecThread.start()
            assertTrue("Decoder release did not take the monitor", monitorTaken.await(2, TimeUnit.SECONDS))
            val updated = ui.submit {
                sink.setNavigationAttenuationDb(-8)
                sink.setNavigationAttenuationDb(-15)
            }
            updated.get(1, TimeUnit.SECONDS)
            val gain = renderer.javaClass.getDeclaredField("navigationAttenuationDb")
                .apply { isAccessible = true }.getInt(renderer)
            assertEquals(-15, gain)
        } finally {
            releaseMonitor.countDown()
            codecThread.join(2_000)
            ui.shutdownNow()
            sink.close()
        }
    }

    @Test fun eachChangeIsReportedOnceWhenItReachesTheGuidance() {
        val reports = mutableListOf<String>()
        val sink = AndroidMediaSink(onAudioDiagnostic = reports::add)
        val format = AudioFormat(AudioCodecKind.LPCM, 48_000, 1, 96, "default")
        val create = AndroidMediaSink::class.java.getDeclaredMethod("audioRenderer",
            AudioStreamId::class.java, AudioFormat::class.java).apply { isAccessible = true }
        val renderer = create.invoke(sink, AudioStreamId(96, "default"), format)
        val type = renderer.javaClass
        val flush = type.getDeclaredMethod("applyNavigationAttenuation").apply { isAccessible = true }
        try {
            type.getDeclaredField("mappedChannel").apply { isAccessible = true }
                .set(renderer, AudioChannel.NAVIGATION)
            repeat(10) { flush.invoke(renderer) }
            assertTrue(reports.none { it.contains("navigation attenuation") })
            sink.setNavigationAttenuationDb(-6)
            repeat(100) { flush.invoke(renderer) }
            assertEquals(1, reports.count { it.contains("attenuation=-6dB applied=true") })
            sink.setNavigationAttenuationDb(0)
            repeat(10) { flush.invoke(renderer) }
            assertEquals(1, reports.count { it.contains("attenuation=0dB applied=true") })
        } finally {
            sink.close()
        }
    }

    private fun pcm16(vararg samples: Int): ByteArray = ByteArray(samples.size * 2).also { out ->
        samples.forEachIndexed { index, sample ->
            out[index * 2] = sample.toByte()
            out[index * 2 + 1] = (sample shr 8).toByte()
        }
    }

    private fun track(): AudioTrack =
        AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAudioFormat(AndroidAudioFormat.Builder().setSampleRate(48_000)
                .setEncoding(AndroidAudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AndroidAudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(4096).build()

    @Implements(AudioTrack::class)
    class TrackGain {
        @RealObject private lateinit var track: AudioTrack
        @Implementation fun setVolume(value: Float): Int {
            volumes.getOrPut(track) { mutableListOf() }.add(value)
            return result
        }
        companion object {
            val volumes = linkedMapOf<AudioTrack, MutableList<Float>>()
            var result = AudioTrack.SUCCESS
        }
    }
}
