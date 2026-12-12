package run.jianyun.coplay

import run.jianyun.coplay.storage.PreferenceFiles

import android.content.Context
import android.os.SystemClock
import run.jianyun.coplay.diagnostics.diagnosticTimestamp
import run.jianyun.coplay.diagnostics.formatLegacyDiagnosticTimestamps

internal object SettingsActionDiagnostics {
    private const val PREFS = PreferenceFiles.DIAGNOSTICS
    private const val LIMIT = 64
    enum class Action { MANUAL_HOTSPOT, HOTSPOT_RECOVERY, HOTSPOT_PROBE, FACTORY_HICAR, USB_PERMISSIONS }

    @Synchronized
    fun record(context: Context, action: Action, detail: String) {
        val safe = DiagnosticRedactor.redact(detail) ?: return
        runCatching {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val line = "at=${diagnosticTimestamp()} elapsed=${SystemClock.elapsedRealtime()} " +
                "action=$action $safe ${DiagnosticBuild.description}"
            val previous = prefs.getString("settings_events", "").orEmpty().lineSequence().filter { it.isNotBlank() }.toList()
            prefs.edit().putString("settings_events", (previous.takeLast(LIMIT - 1) + line).joinToString("\n")).apply()
        }
    }

    fun report(context: Context): String = runCatching {
        val events = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("settings_events", "").orEmpty()
        "--- Settings actions (last $LIMIT; requests are not confirmed system changes) ---\n" +
            formatLegacyDiagnosticTimestamps(events).ifBlank { "No settings actions recorded by this version." }
    }.getOrDefault("Settings actions unavailable")
}
