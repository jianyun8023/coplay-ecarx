package run.jianyun.coplay.media

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

internal class CallSpeaker private constructor(private val undo: () -> Unit) {
    fun restore() {
        runCatching(undo)
    }

    companion object {
        fun on(manager: AudioManager, sdk: Int = Build.VERSION.SDK_INT): CallSpeaker? = runCatching {
            if (sdk >= Build.VERSION_CODES.S) {
                val speaker = manager.availableCommunicationDevices
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } ?: return null
                if (!manager.setCommunicationDevice(speaker)) return null
                CallSpeaker { manager.clearCommunicationDevice() }
            } else {
                @Suppress("DEPRECATION")
                val before = manager.isSpeakerphoneOn
                @Suppress("DEPRECATION")
                manager.isSpeakerphoneOn = true
                @Suppress("DEPRECATION")
                CallSpeaker { manager.isSpeakerphoneOn = before }
            }
        }.getOrNull()
    }
}
