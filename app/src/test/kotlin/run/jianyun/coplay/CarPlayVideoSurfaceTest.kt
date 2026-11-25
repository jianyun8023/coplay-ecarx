package run.jianyun.coplay

import run.jianyun.coplay.media.CarPlayVideoLayout
import org.junit.Assert.*
import org.junit.Test

class CarPlayVideoSurfaceTest {
    @Test fun windowCapabilityKeepsTexturesAndSelectsFallbackWithoutHardwareAcceleration() {
        assertEquals(CarPlayVideoSurfaceMode.TEXTURE, carPlayVideoSurfaceMode(true))
        assertEquals(CarPlayVideoSurfaceMode.SURFACE, carPlayVideoSurfaceMode(false))
    }

    @Test fun directVideoOutputSelectsTheSurfaceView() {
        assertEquals(CarPlayVideoSurfaceMode.SURFACE, carPlayVideoSurfaceMode(true, directVideoOutput = true))
        assertEquals(CarPlayVideoSurfaceMode.SURFACE, carPlayVideoSurfaceMode(false, directVideoOutput = true))
    }

    @Test fun aTextureUnsafeDecoderSelectsTheSurfaceView() {
        assertEquals(CarPlayVideoSurfaceMode.SURFACE, carPlayVideoSurfaceMode(true, textureUnsafeDecoder = true))
        assertEquals(CarPlayVideoSurfaceMode.TEXTURE, carPlayVideoSurfaceMode(true, textureUnsafeDecoder = false))
    }

    @Test fun theFfmpegCodec2DecoderTheRaspberryPiPicksIsTextureUnsafe() {
        // Emteria's Raspberry Pi 5 build lists its FFmpeg decoders before the Android software ones.
        val pi = listOf(
            VideoDecoderInfo("c2.ffmpeg.h264.decoder", listOf("video/avc")),
            VideoDecoderInfo("c2.ffmpeg.hevc.decoder", listOf("video/hevc")),
            VideoDecoderInfo("c2.android.avc.decoder", listOf("video/avc")),
        )

        assertEquals("c2.ffmpeg.h264.decoder", textureUnsafeDecoder(pi, listOf("video/avc")))
        assertEquals("c2.ffmpeg.h264.decoder", textureUnsafeDecoder(pi, listOf("video/avc", "video/hevc")))
        assertEquals("c2.ffmpeg.hevc.decoder", textureUnsafeDecoder(pi, listOf("video/hevc")))
    }

    @Test fun onlyTheDecoderCreateDecoderByTypePicksDecides() {
        val hardwareFirst = listOf(
            VideoDecoderInfo("c2.qti.avc.decoder", listOf("video/avc")),
            VideoDecoderInfo("c2.ffmpeg.h264.decoder", listOf("video/avc")),
        )
        val softwareOnly = listOf(VideoDecoderInfo("c2.android.avc.decoder", listOf("video/avc")))
        val ffmpegHevc = listOf(
            VideoDecoderInfo("c2.qti.avc.decoder", listOf("video/avc")),
            VideoDecoderInfo("c2.ffmpeg.hevc.decoder", listOf("video/hevc")),
        )

        assertNull(textureUnsafeDecoder(hardwareFirst, listOf("video/avc")))
        // Ordinary software decoders keep the TextureView and its picture adjustments.
        assertNull(textureUnsafeDecoder(softwareOnly, listOf("video/avc")))
        assertNull(textureUnsafeDecoder(emptyList(), listOf("video/avc")))
        // Only the codecs CarPlay may use count: an FFmpeg HEVC decoder matters only with HEVC on.
        assertNull(textureUnsafeDecoder(ffmpegHevc, listOf("video/avc")))
        assertEquals("c2.ffmpeg.hevc.decoder", textureUnsafeDecoder(ffmpegHevc, listOf("video/avc", "video/hevc")))
    }

    @Test fun theLastPictureStaysUntilAFrameIsRenderedOrItsTimeRunsOut() {
        // Still the count from before CoPlay left: nothing new on the screen yet.
        assertFalse(lastPictureDone(rendered = 5_000, baseline = 5_000, elapsedMillis = 400, maxMillis = 30_000))
        // The frame count advanced on the new surface.
        assertTrue(lastPictureDone(rendered = 5_001, baseline = 5_000, elapsedMillis = 400, maxMillis = 30_000))
        // A decoder built anew counts from 0 and has rendered nothing yet, then its first frame.
        assertFalse(lastPictureDone(rendered = 0, baseline = 5_000, elapsedMillis = 400, maxMillis = 30_000))
        assertTrue(lastPictureDone(rendered = 1, baseline = 5_000, elapsedMillis = 400, maxMillis = 30_000))
        // No decoder at all (-1): only the time limit ends it.
        assertFalse(lastPictureDone(rendered = -1, baseline = -1, elapsedMillis = 400, maxMillis = 30_000))
        assertTrue(lastPictureDone(rendered = -1, baseline = -1, elapsedMillis = 30_001, maxMillis = 30_000))
    }

    @Test fun replacingTextureDetachesBeforeReleaseAndDoesNotReleaseHolderSurface() {
        val texture = Any()
        val holder = Any()
        val events = mutableListOf<Pair<String, Any>>()
        val owner = CarPlayVideoSurfaceOwner<Any>(
            detach = { events.add("detach" to it) }, release = { events.add("release" to it) })
        owner.replace(texture, releaseOnDetach = true)
        owner.replace(holder, releaseOnDetach = false)
        assertEquals(listOf("detach" to texture, "release" to texture), events)
        owner.clear(texture) // The old TextureView may deliver destruction after replacement.
        assertSame(holder, owner.current)
        owner.clear(holder)
        owner.clear() // Activity destruction after surfaceDestroyed must be idempotent.
        assertNull(owner.current)
        assertEquals(listOf("detach" to texture, "release" to texture, "detach" to holder), events)
    }

    @Test fun recreatingHolderIgnoresStaleDestructionAndReusesTheSameSurface() {
        val old = Any()
        val recreated = Any()
        val detached = mutableListOf<Any>()
        val released = mutableListOf<Any>()
        val owner = CarPlayVideoSurfaceOwner<Any>(
            detach = { detached.add(it) }, release = { released.add(it) })
        owner.replace(old, releaseOnDetach = false)
        owner.replace(recreated, releaseOnDetach = false)
        owner.replace(recreated, releaseOnDetach = false)
        owner.clear(old)
        assertSame(recreated, owner.current)
        assertEquals(listOf(old), detached)
        assertTrue(released.isEmpty())
    }

    @Test fun fittedSurfaceAndTouchContentShareLetterboxBounds() {
        val content = CarPlayVideoLayout.fit(1920, 1080, 1280, 720 + 80)
        val bounds = CarPlaySurfaceBounds.from(content)
        assertEquals(CarPlaySurfaceBounds(0, 40, 1280, 720), bounds)
        assertFalse(content.contains(640f, 20f))
        assertTrue(content.contains(640f, 400f))
    }


}
