package run.jianyun.coplay

import run.jianyun.coplay.storage.PreferenceFiles

import android.content.Context
import android.os.SystemClock
import run.jianyun.coplay.bluetooth.CarBluetoothProfileGuard
import run.jianyun.coplay.diagnostics.diagnosticTimestamp
import run.jianyun.coplay.diagnostics.formatLegacyDiagnosticTimestamps

internal object ConnectionDiagnostics {
    private const val PREFS = PreferenceFiles.DIAGNOSTICS
    private const val KEY = "connection_events"
    private const val LIMIT = 32

    enum class Source { ACL_BROADCAST, PHONE_ACL, APP_LAUNCH, BOOT, UI_OR_CONTINUATION, RETRY }
    enum class Event {
        OPT_OUT, OWNER_PRESENT, NO_SELECTION, PERMISSION_DENIED, NO_DEVICE, ADDRESS_UNAVAILABLE,
        OTHER_DEVICE, THROTTLED, LAUNCH_REQUESTED, LAUNCH_RETURNED, LAUNCH_FAILED,
        INTENT_ACCEPTED, SETUP_BLOCKED, CONNECT_ENTERED, HOTSPOT_SETUP_REQUIRED, HOTSPOT_OFF,
        PHONE_SELECTION_REQUIRED, NOTIFICATION_PERMISSION, PROJECTION_REQUESTED,
        NOT_OWNER, SHUTTING_DOWN, MENU_OPEN, HANDSHAKE_RESET, RETRY_STOPPED, ALREADY_SCHEDULED,
        RETRY_BUDGET_STOPPED, RETRY_NOT_RETRYABLE, RETRY_SCHEDULED, STALE_GENERATION, ALREADY_RECOVERED, RETRY_DISPATCHED,
    }

    @Synchronized
    fun record(context: Context, source: Source, event: Event, generation: Int? = null, delayMillis: Long? = null) {
        runCatching {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val line = "at=${diagnosticTimestamp()} elapsed=${SystemClock.elapsedRealtime()} " +
                "source=$source event=$event ownerPresent=${CarPlayBackgroundSession.hasSession()} " +
                "active=${CarPlayBackgroundSession.active}" +
                (generation?.let { " generation=$it" } ?: "") +
                (delayMillis?.let { " delayMs=$it" } ?: "") +
                " ${DiagnosticBuild.description}"
            val previous = prefs.getString(KEY, "").orEmpty().lineSequence().filter { it.isNotBlank() }.toList()
            prefs.edit().putString(KEY, (previous.takeLast(LIMIT - 1) + line).joinToString("\n")).apply()
        }
    }

    fun report(context: Context): String = runCatching {
        val events = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "").orEmpty()
        "--- Connection decisions (last $LIMIT; requests are not successful connections) ---\n" +
            "Saved settings: phoneAclWake=${CoPlayPreferences.connectOnPhoneBluetooth(context)} " +
            "connectWhenOpened=${CoPlayPreferences.autoConnect(context)} " +
            "selectedPhonePresent=${CoPlayPreferences.phoneAddress(context) != null} " +
            "carBluetoothAudio=${AirPlayPersistence.loadCarBluetoothAudio(context)} " +
            "headUnitAdapterYield=${CarBluetoothProfileGuard.adapterEnabled(context)}\n" +
            formatLegacyDiagnosticTimestamps(events).ifBlank { "No decisions recorded; this does not prove an ACL event was absent." }
    }.getOrDefault("Connection decisions unavailable")
}
