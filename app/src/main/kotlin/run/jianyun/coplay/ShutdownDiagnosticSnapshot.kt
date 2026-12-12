package run.jianyun.coplay

import run.jianyun.coplay.storage.PreferenceFiles

import android.content.Context
import android.os.Process
import android.os.SystemClock
import run.jianyun.coplay.bluetooth.CarBluetoothProfileGuard
import run.jianyun.coplay.diagnostics.diagnosticTimestamp
import run.jianyun.coplay.diagnostics.formatLegacyDiagnosticTimestamps
import run.jianyun.coplay.hud.EcarxFactoryNavigationRestore

internal object ShutdownDiagnosticSnapshot {
    private const val PREFS = PreferenceFiles.DIAGNOSTICS

    fun record(
        context: Context,
        reason: String,
        terminateProcess: Boolean,
        startedAtEpochMs: Long,
        startedElapsedMs: Long,
        controllerClosed: Boolean,
        mediaDiagnostic: String,
    ): String {
        val summary = "Session exit id=${Process.myPid()}/$startedElapsedMs " +
            "startedAt=${diagnosticTimestamp(startedAtEpochMs)} elapsedMs=${SystemClock.elapsedRealtime() - startedElapsedMs} " +
            "reason=$reason terminateProcess=$terminateProcess controllerClosed=$controllerClosed " +
            "externalRestoration=independent"
        val safeSummary = DiagnosticRedactor.redact(summary) ?: "Session exit details=redacted"
        val media = mediaDiagnostic.lineSequence().mapNotNull(DiagnosticRedactor::redact).joinToString("\n")
        val bluetooth = DiagnosticRedactor.redact(CarBluetoothProfileGuard.restorationDiagnostic(context)) ?: "redacted"
        val navigation = DiagnosticRedactor.redact(EcarxFactoryNavigationRestore.restorationDiagnostic(context)) ?: "redacted"
        val store = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("summary", safeSummary)
            .putString("media", media)
            .putString("bluetooth", bluetooth)
            .putString("navigation", navigation)
        return "$safeSummary media=[${media.lineSequence().first()}] bluetooth=[$bluetooth] " +
            "factoryNavigation=[$navigation] snapshotPersisted=${store.commit()}"
    }

    fun recordMediaFinal(context: Context, message: String): Boolean {
        val safe = DiagnosticRedactor.redact(message) ?: return false
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("media_completion", "observedAt=${diagnosticTimestamp()} $safe")
            .commit()
    }

    fun report(context: Context): String = buildString {
        val store = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        appendLine(formatLegacyDiagnosticTimestamps(store.getString("summary", null) ?: "Session exit: not recorded"))
        store.getString("media", null)?.let { appendLine("Media at exit: $it") }
        store.getString("media_completion", null)?.let {
            appendLine("Media latest completion: ${formatLegacyDiagnosticTimestamps(it)}")
        }
        store.getString("bluetooth", null)?.let { appendLine("Bluetooth at exit: ${formatLegacyDiagnosticTimestamps(it)}") }
        store.getString("navigation", null)?.let { appendLine("Factory navigation at exit: ${formatLegacyDiagnosticTimestamps(it)}") }
        DiagnosticRedactor.redact(CarBluetoothProfileGuard.restorationDiagnostic(context))
            ?.let { appendLine("Bluetooth latest: $it") }
        DiagnosticRedactor.redact(EcarxFactoryNavigationRestore.restorationDiagnostic(context))
            ?.let { append("Factory navigation latest: $it") }
    }
}
