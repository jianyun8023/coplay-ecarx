package run.jianyun.coplay.telecom

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi

@RequiresApi(Build.VERSION_CODES.O)
internal class VoipCallWatcher(context: Context, private val onChange: (Boolean) -> Unit) {
    private val audio = context.applicationContext.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var recordingSources = emptyList<Int>()
    private var playbackUsages = emptyList<Int>()
    private val recordingCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) =
            update(recordings = configs)
    }
    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) =
            update(playbacks = configs)
    }

    fun start() {
        val manager = audio ?: return
        manager.registerAudioRecordingCallback(recordingCallback, handler)
        manager.registerAudioPlaybackCallback(playbackCallback, handler)
        update(manager.activeRecordingConfigurations, manager.activePlaybackConfigurations)
    }

    fun stop() {
        audio?.unregisterAudioRecordingCallback(recordingCallback)
        audio?.unregisterAudioPlaybackCallback(playbackCallback)
    }

    private fun update(
        recordings: List<AudioRecordingConfiguration>? = null,
        playbacks: List<AudioPlaybackConfiguration>? = null,
    ) {
        recordings?.let { list -> recordingSources = list.map { it.clientAudioSource } }
        playbacks?.let { list -> playbackUsages = list.mapNotNull { it.audioAttributes?.usage } }
        val voip = voipActive(recordingSources, playbackUsages) && !PhoneAudioRoute.ownCarPlayCallActive()
        onChange(voip)
    }

    companion object {
        fun voipActive(recordingSources: List<Int>, playbackUsages: List<Int>): Boolean =
            recordingSources.any { it == MediaRecorder.AudioSource.VOICE_COMMUNICATION } &&
                playbackUsages.any { it == AudioAttributes.USAGE_VOICE_COMMUNICATION }
    }
}
