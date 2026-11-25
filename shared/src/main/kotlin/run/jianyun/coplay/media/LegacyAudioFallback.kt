package run.jianyun.coplay.media

import android.media.AudioAttributes
import android.media.AudioManager
import android.util.Log

internal object LegacyAudioFallback {
    fun <T> build(
        createLegacy: () -> T,
        isInitialized: (T) -> Boolean,
        release: (T) -> Unit,
        createFallback: () -> T,
    ): T {
        val candidate = try { createLegacy() } catch (_: RuntimeException) { null }
        if (candidate != null) {
            if (isInitialized(candidate)) return candidate
            release(candidate)
        }
        return createFallback()
    }

    fun attributes(streamType: Int): AudioAttributes? {
        if (streamType !in AudioManager.STREAM_SYSTEM..AudioManager.STREAM_ACCESSIBILITY) return null
        return try {
            AudioAttributes.Builder().setLegacyStreamType(streamType).build()
        } catch (error: Exception) {
            Log.w(TAG, "legacy audio stream $streamType rejected; keeping usage routing", error)
            null
        }
    }

    private const val TAG = "coplay-usb"
}
