package run.jianyun.coplay

import android.content.Context
import android.media.AudioManager
import run.jianyun.coplay.diagnostics.diagnosticTimestamp
import run.jianyun.coplay.media.CarNavigationVolume

internal object AudioDiagnosticSnapshot {
    private class Event(val app: Context, val log: SessionLogFile, val reason: String, val at: Long)
    private val events by lazy {
        BoundedDiagnosticWriter<Event> { event ->
            event.log.append("${diagnosticTimestamp()}  Audio: levels reason=${event.reason} " +
                "eventAt=${diagnosticTimestamp(event.at)} ${levels(event.app)}")
        }
    }

    fun observe(app: Context, log: SessionLogFile?, line: String) {
        if (log == null) return
        val reason = when {
            line.startsWith("Audio: focus change=") -> "primary-change"
            line.startsWith("Audio: navigation prompt focus change=") -> "prompt-change"
            line.startsWith("Audio: focus requested ") -> "primary-request"
            line.startsWith("Audio: focus released ") -> "primary-release"
            line.startsWith("Audio: navigation prompt focus requested ") -> "prompt-request"
            line.startsWith("Audio: navigation prompt focus released ") -> "prompt-release"
            line.startsWith("Audio: phone duck=") -> "phone-duck"
            line.startsWith("Audio: output ") -> "output"
            else -> return
        }
        events.enqueue(Event(app, log, reason, System.currentTimeMillis()))
    }

    fun levels(context: Context): String {
        val groups = CarNavigationVolume.snapshot(context)
        val music = AudioManager.STREAM_MUSIC
        val android = runCatching {
            val manager = context.getSystemService(AudioManager::class.java)
            "mode=${manager.mode} musicStep=${manager.getStreamVolume(music)} " +
                "muted=${manager.isStreamMute(music)} globalMusicActive=${manager.isMusicActive}"
        }.getOrElse { "androidUnavailable=${it.javaClass.simpleName}" }
        return "mediaStep=${groups.media ?: "unknown"} navigationStep=${groups.navigation ?: "unknown"} $android"
    }

    fun report(
        context: Context,
        readParameter: (AudioManager, String) -> String? = { manager, key ->
            AudioManager::class.java.getMethod("getParameters", String::class.java)
                .invoke(manager, key) as? String
        },
    ): String = buildString {
        appendLine("--- Audio output snapshot (read-only; device IDs do not identify seats) ---")
        val groups = CarNavigationVolume.snapshot(context)
        appendLine("Saved audio settings (may differ from active session): " +
            "advancedMapping=${AirPlayPersistence.loadAdvancedAudioChannelMapping(context)} " +
            "mediaChannel=${AirPlayPersistence.loadMediaAudioChannel(context)} " +
            "navigationChannel=${AirPlayPersistence.loadNavigationAudioChannel(context)} " +
            "focus=${AirPlayPersistence.loadAudioFocusEnabled(context)} " +
            "navigationPromptFocus=${AirPlayPersistence.loadNavigationPromptAudioFocus(context)} " +
            "navigationFollowsIphone=${AirPlayPersistence.loadNavigationFollowsIphone(context)}")
        appendLine("Car volume groups: mediaStep=${groups.media ?: "unreadable"} " +
            "navigationStep=${groups.navigation ?: "unreadable"} carNavigationDb=${groups.relativeDb ?: "unreadable"}")
        val manager = context.getSystemService(AudioManager::class.java)
        if (manager == null) {
            appendLine("Audio manager: unavailable")
            return@buildString
        }
        appendLine(runCatching {
            val mode = manager.mode
            val name = when (mode) {
                AudioManager.MODE_NORMAL -> "NORMAL"
                AudioManager.MODE_RINGTONE -> "RINGTONE"
                AudioManager.MODE_IN_CALL -> "IN_CALL"
                AudioManager.MODE_IN_COMMUNICATION -> "IN_COMMUNICATION"
                else -> "UNKNOWN"
            }
            "Audio mode: value=$mode name=$name scope=global"
        }.getOrElse { "Audio mode: unavailable=${it.javaClass.simpleName}" })
        appendLine(runCatching {
            val music = AudioManager.STREAM_MUSIC
            "Android music: step=${manager.getStreamVolume(music)} max=${manager.getStreamMaxVolume(music)} " +
                "muted=${manager.isStreamMute(music)}"
        }.getOrElse { "Android music: unavailable=${it.javaClass.simpleName}" })
        appendLine("OEM audio effects (global configured state; DSP processing not verified):")
        for ((effect, key) in listOf("Logic7" to "audask_logic7", "Clari-Fi" to "audask_clarifi")) {
            appendLine(runCatching {
                val raw = readParameter(manager, key)
                val state = when (raw) {
                    "$key=01" -> "on"
                    "$key=00" -> "off"
                    else -> "unknown"
                }
                val safe = raw?.takeIf { it.isNotEmpty() }?.let(DiagnosticRedactor::redact)?.take(160) ?: "unavailable"
                "OEM audio effect: effect=$effect query=$key raw=$safe state=$state scope=global"
            }.getOrElse { "OEM audio effect: effect=$effect query=$key state=unknown unavailable=${it.javaClass.simpleName}" })
        }
        appendLine(runCatching {
            val devices = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            "Available audio outputs: count=${devices.size} " + devices.joinToString { device ->
                DiagnosticRedactor.redact("id=${device.id} type=${device.type} address=${device.address}")
                    ?: "redacted"
            }
        }.getOrElse { "Available audio outputs: unavailable=${it.javaClass.simpleName}" })
        appendLine(runCatching {
            val raw = readParameter(manager, "audask_seatopt")
            val value = raw?.substringAfter('=', "")?.takeIf { it.length == 2 }?.toIntOrNull(16)
            val mode = when (value) {
                0 -> "off"
                1 -> "front"
                2 -> "rear"
                3 -> "all"
                else -> "unknown"
            }
            val safe = raw?.let(DiagnosticRedactor::redact)?.take(160) ?: "unavailable"
            "OEM sound stage: query=audask_seatopt raw=$safe mode=$mode scope=global"
        }.getOrElse { "OEM sound stage: query=audask_seatopt unavailable=${it.javaClass.simpleName}" })
        for (key in listOf("audask_balance", "audask_fader")) {
            appendLine(runCatching {
                val raw = readParameter(manager, key)
                "OEM sound stage: query=$key raw=${raw?.let(DiagnosticRedactor::redact)?.take(160) ?: "unavailable"} scope=global"
            }.getOrElse { "OEM sound stage: query=$key unavailable=${it.javaClass.simpleName}" })
        }
        append(runCatching {
            val type = Class.forName("com.ecarx.xui.adaptapi.audio.audiofx.Audio", false, context.classLoader)
            val audio = type.getMethod("create", Context::class.java).invoke(null, context)
                ?: error("Audio API unavailable")
            val state = type.getMethod("getAudioState").invoke(audio)
            val seat = Class.forName("com.ecarx.xui.adaptapi.audio.audiofx.IAudioState", false, context.classLoader)
                .getMethod("getSoundStageOptimizedSeat").invoke(state)
            "OEM sound-stage API: available=true reportedSeat=$seat (SDK may default to 119; compare raw response)"
        }.getOrElse { "OEM sound-stage API: unavailable=${it.javaClass.simpleName}" })
    }
}
