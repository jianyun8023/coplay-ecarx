package run.jianyun.coplay.orchestration

import run.jianyun.coplay.diagnostics.diagnosticTimestamp
import run.jianyun.coplay.network.WirelessHotspotMode
import run.jianyun.coplay.storage.PreferenceFiles

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Log

object CarPlayStartupTimeline {
    enum class Stage {
        BOOT_BROADCAST,
        BOOT_DIRECT_HOST,
        UNLOCK_DIRECT_HOST,
        LAUNCHER_FIRST_BATCH,
        LAUNCHER_FIRST_BATCH_MISSED,
        LAUNCHER_CREATE,
        LAUNCHER_RESUME,
        AUTO_CONNECT_DISPATCH,
        HOTSPOT_PREPARE_BEGIN,
        HOTSPOT_PREPARE_END,
        PROJECTION_REQUEST,
        HOST_CREATE,
        HOST_START,
        HOST_STOP,
        CONTROLLER_START,
        LOCAL_MFI_READY,
        WIRELESS_RUN_START,
        BLUETOOTH_READY,
        NETWORK_BACKEND_READY,
        ENDPOINT_READY,
        AIRPLAY_LISTENING,
        BONJOUR_STARTED,
        RFCOMM_CONNECTED,
        IAP2_CSM_READY,
        IPHONE_MFI_ACCEPTED,
        START_SESSION_SENT,
        AIRPLAY_TCP_ACCEPTED,
        AIRPLAY_SESSION_ACTIVE,
        VIDEO_FIRST_FRAME,
        VIDEO_DECODER_FIRST_FRAME,
        TUNNEL_VIDEO_FRAME,
        UI_FIRST_FRAME_CALLBACK,
        TUNNEL_START_SESSION_SENT,
        STABLE_VIDEO_FRAME,
        WIRELESS_FAILED,
    }

    private const val TAG = "CoPlay-Startup"
    private const val PREFS = PreferenceFiles.DIAGNOSTICS
    private const val KEY = "events"
    private const val LIMIT = 80

    fun isMeasuredMode(mode: WirelessHotspotMode): Boolean =
        mode == WirelessHotspotMode.MANUAL || mode == WirelessHotspotMode.EXISTING_WIFI

    @Volatile private var cachedBootCount = -1

    private fun bootCount(context: Context): Int {
        val known = cachedBootCount
        if (known >= 0) return known
        return runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1).also { if (it >= 0) cachedBootCount = it }
    }

    @Synchronized
    fun record(
        context: Context,
        stage: Stage,
        mode: WirelessHotspotMode,
        generation: Int? = null,
        owner: Int? = null,
        attempt: Int? = null,
        elapsedMs: Long = SystemClock.elapsedRealtime(),
        decoderId: Int? = null,
        decoderEpoch: Long? = null,
    ) {
        if (!isMeasuredMode(mode)) return
        val line = buildString {
            append(format(elapsedMs, stage, mode, bootCount(context), Process.myPid(), generation, owner, attempt))
            if (decoderId != null && decoderEpoch != null) append(" decoderId=$decoderId decoderEpoch=$decoderEpoch")
            append(" recordedAt=").append(diagnosticTimestamp())
        }
        Log.i(TAG, line)
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val recent = prefs.getString(KEY, "").orEmpty().lineSequence().filter { it.isNotBlank() }.toList()
            prefs.edit().putString(KEY, (recent.takeLast(LIMIT - 1) + line).joinToString("\n")).apply()
        }
    }

    internal fun format(
        elapsedMs: Long,
        stage: Stage,
        mode: WirelessHotspotMode,
        bootCount: Int,
        process: Int,
        generation: Int? = null,
        owner: Int? = null,
        attempt: Int? = null,
    ): String = buildString {
        append("elapsedSinceBootMs=").append(elapsedMs)
        append(" stage=").append(stage)
        append(" mode=").append(mode)
        generation?.let { append(" generation=").append(it) }
        owner?.let { append(" owner=").append(it) }
        attempt?.let { append(" attempt=").append(it) }
        append(" bootCount=").append(bootCount)
        append(" process=").append(process)
    }

    internal fun metrics(lines: List<String>): String {
        data class Run(val boot: Int, val process: Int, val mode: String, val owner: Int, val generation: Int)
        data class Checkpoint(val stage: Stage, val elapsedMs: Long)
        val runs = linkedMapOf<Run, MutableList<Checkpoint>>()
        val measuredModes = WirelessHotspotMode.values().filter(::isMeasuredMode).joinToString("|")
        val pattern = Regex("elapsedSinceBootMs=(\\d+) stage=(WIRELESS_RUN_START|VIDEO_FIRST_FRAME|VIDEO_DECODER_FIRST_FRAME|TUNNEL_START_SESSION_SENT|TUNNEL_VIDEO_FRAME|HOST_START|HOST_STOP|WIRELESS_FAILED) " +
            "mode=($measuredModes) generation=(\\d+) owner=(-?\\d+)(?: attempt=\\d+)? bootCount=(\\d+) process=(\\d+)" +
            "(?: decoderId=-?\\d+ decoderEpoch=\\d+)?(?: recordedAt=\\S+)?")
        for (line in lines) {
            val values = pattern.matchEntire(line)?.groupValues ?: continue
            val elapsed = values[1].toLongOrNull() ?: continue
            val generation = values[4].toIntOrNull() ?: continue
            val owner = values[5].toIntOrNull() ?: continue
            val boot = values[6].toIntOrNull() ?: continue
            val process = values[7].toIntOrNull() ?: continue
            val run = Run(boot, process, values[3], owner, generation)
            runs.getOrPut(run) { mutableListOf() }.add(Checkpoint(Stage.valueOf(values[2]), elapsed))
        }
        return buildString {
            appendLine("--- Wireless startup metrics (retained runs; decoded frames, not physical display) ---")
            if (runs.isEmpty()) appendLine("No attributable run samples; legacy events and unknown boot IDs are excluded.")
            for ((run, checkpoints) in runs) {
                val start = checkpoints.firstOrNull { it.stage == Stage.WIRELESS_RUN_START }?.elapsedMs
                val first = checkpoints.firstOrNull { it.stage == Stage.VIDEO_FIRST_FRAME }?.elapsedMs
                val tunnel = checkpoints.firstOrNull { it.stage == Stage.TUNNEL_START_SESSION_SENT }?.elapsedMs
                val afterTunnel = checkpoints.firstOrNull { it.stage == Stage.TUNNEL_VIDEO_FRAME }?.elapsedMs
                val interrupted = checkpoints.any { it.stage == Stage.HOST_STOP &&
                    start != null && it.elapsedMs >= start && (afterTunnel == null || it.elapsedMs <= afterTunnel) }
                val resume = checkpoints.lastOrNull { it.stage == Stage.HOST_START &&
                    checkpoints.any { before -> before.stage == Stage.HOST_STOP && before.elapsedMs <= it.elapsedMs } }?.elapsedMs
                val restored = checkpoints.firstOrNull { it.stage in listOf(Stage.VIDEO_DECODER_FIRST_FRAME, Stage.TUNNEL_VIDEO_FRAME) &&
                    resume != null && it.elapsedMs >= resume }?.elapsedMs
                val outcome = when {
                    checkpoints.any { it.stage == Stage.WIRELESS_FAILED } -> "FAILED"
                    afterTunnel != null && !interrupted -> "FRAME_AFTER_TUNNEL"
                    first != null -> "FIRST_FRAME"
                    else -> "INCOMPLETE"
                }
                append("bootCount=${run.boot} process=${run.process} mode=${run.mode} owner=${run.owner} generation=${run.generation}")
                append(" outcome=$outcome runStartMs=${start ?: "unknown"}")
                append(" firstFrameSinceBootMs=${if (start != null && first != null && first >= start) first else "unknown"}")
                append(" runToFirstFrameMs=${if (start != null && first != null && first >= start) first - start else "unknown"}")
                append(" tunnelToFrameMs=${if (!interrupted && tunnel != null && afterTunnel != null && afterTunnel >= tunnel) afterTunnel - tunnel else "unknown"}")
                append(" foregroundInterrupted=$interrupted")
                appendLine(" resumeToFrameMs=${if (resume != null && restored != null) restored - resume else "unknown"}")
            }
        }.trimEnd()
    }

    fun report(context: Context): String = runCatching {
        val events = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "").orEmpty()
        "--- Wireless startup timeline (last $LIMIT; elapsedSinceBootMs, not ignition time) ---\n" +
            events.ifBlank { "No hotspot/same-LAN startup samples recorded." } + "\n" + metrics(events.lines())
    }.getOrDefault("Wireless startup timeline unavailable.")
}
