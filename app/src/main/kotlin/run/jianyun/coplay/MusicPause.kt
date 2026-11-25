package run.jianyun.coplay

import android.content.Context
import run.jianyun.coplay.airplay.CarPlayMediaButton

internal enum class MusicPauseTrigger(val key: String) {
    DOOR("music_pause_door"),
    ENGINE_OFF("music_pause_engine_off"),
}

internal class MusicPause(
    private val enabled: (MusicPauseTrigger) -> Boolean,
    private val iphonePlaying: () -> Boolean?,
    private val pause: () -> Boolean,
    private val log: (String) -> Unit,
) {
    private var usageMode: Int? = null
    private var driverDoorOpen: Boolean? = null

    fun onUsageMode(value: Int?) {
        val previous = usageMode
        usageMode = value
        if (previous != null && previous >= USAGE_ACTIVE && value != null && value < USAGE_ACTIVE) fire(MusicPauseTrigger.ENGINE_OFF)
    }

    fun onDriverDoor(open: Boolean?) {
        val wasOpen = driverDoorOpen
        driverDoorOpen = open
        if (open == true && wasOpen == false) fire(MusicPauseTrigger.DOOR)
    }

    private fun fire(trigger: MusicPauseTrigger) {
        val name = trigger.name.lowercase()
        if (!enabled(trigger)) return log("Music pause trigger=$name off")
        val playing = iphonePlaying()
        if (playing != true) return log("Music pause trigger=$name skipped iphonePlaying=$playing")
        log("Music pause trigger=$name sent=${pause()}")
    }

    private companion object {
        const val USAGE_ACTIVE = 11
    }
}

internal object MusicPauseSettings {
    fun enabled(context: Context, trigger: MusicPauseTrigger): Boolean =
        AirPlayPersistence.preferences(context).getBoolean(trigger.key, false)

    fun setEnabled(context: Context, trigger: MusicPauseTrigger, value: Boolean) {
        AirPlayPersistence.preferences(context).edit().putBoolean(trigger.key, value).apply()
    }

    fun policy(context: Context, log: (String) -> Unit): MusicPause {
        val app = context.applicationContext
        return MusicPause(
            enabled = { enabled(app, it) },
            iphonePlaying = {
                if (!CarPlayBackgroundSession.active) null
                else CarPlayBackgroundSession.snapshot()?.controller?.nowPlayingSnapshot()?.playing
            },
            pause = {
                CarPlayBackgroundSession.snapshot()?.controller?.sendMediaButton(CarPlayMediaButton.PAUSE) == true
            },
            log = log,
        )
    }
}
