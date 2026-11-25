package run.jianyun.coplay

import run.jianyun.coplay.storage.PreferenceFiles

import android.content.Context
import android.bluetooth.BluetoothAdapter
import android.os.Process
import android.os.UserManager
import android.os.SystemClock

/** Only the latest boot's checkpoints and launch result; no Intent extras or device identifiers. */
internal object StartupDiagnosticSnapshot {
    private const val PREFS = PreferenceFiles.DIAGNOSTICS
    private data class LockedBoot(
        val receivedAt: Long,
        val elapsed: Long,
        val pid: Int,
        val launchEnabled: Boolean,
        val unlocked: String,
        val bluetoothState: Int,
    ) {
        fun summary() = " lockedBootReceivedAtEpochMs=$receivedAt lockedBootElapsedMs=$elapsed" +
            " lockedBootPid=$pid lockedLaunchEnabled=$launchEnabled lockedUserUnlocked=$unlocked" +
            " lockedBluetoothState=$bluetoothState"
    }

    private var pendingLockedBoot: LockedBoot? = null

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Whether credential-encrypted storage was already usable at this broadcast. A head unit without
     * a lock-screen credential may unlock long before BOOT_COMPLETED; then CarPlay could start here.
     */
    private fun userUnlocked(context: Context): String = runCatching {
        context.getSystemService(UserManager::class.java)?.isUserUnlocked?.toString()
    }.getOrNull() ?: "unknown"

    /** STATE_OFF=10 … STATE_ON=12; read-only, never enables the radio. */
    private fun bluetoothState(): Int = runCatching {
        @Suppress("DEPRECATION")
        BluetoothAdapter.getDefaultAdapter()?.state
    }.getOrNull() ?: -1

    /** The locked-boot checkpoint stays in the warmed process until CE storage is available. */
    fun lockedBootReceived(context: Context, launchEnabled: Boolean) {
        pendingLockedBoot = LockedBoot(
            System.currentTimeMillis(), SystemClock.elapsedRealtime(), Process.myPid(),
            launchEnabled, userUnlocked(context), bluetoothState(),
        )
    }

    fun received(context: Context, launchEnabled: Boolean) {
        runCatching {
            val prefs = prefs(context)
            val nowAt = System.currentTimeMillis()
            val nowElapsed = SystemClock.elapsedRealtime()
            val editor = prefs.edit()
            val lockedBoot = pendingLockedBoot
            pendingLockedBoot = null
            editor.putLong("lockedBootReceivedAt", lockedBoot?.receivedAt ?: 0L)
                .putLong("lockedBootElapsedMs", lockedBoot?.elapsed ?: -1L)
                .putInt("lockedBootPid", lockedBoot?.pid ?: -1)
                .putBoolean("lockedLaunchEnabled", lockedBoot?.launchEnabled ?: false)
                .putString("lockedUserUnlocked", lockedBoot?.unlocked)
                .putInt("lockedBluetoothState", lockedBoot?.bluetoothState ?: -1)
            editor.putLong("receivedAt", nowAt)
                .putLong("receivedElapsedMs", nowElapsed)
                .putInt("receivedPid", Process.myPid())
                .putBoolean("launchEnabled", launchEnabled)
                .putInt("receivedBluetoothState", bluetoothState())
                .putString("launchResult", if (launchEnabled) "pending" else "disabled")
                .remove("failureClass").remove("launchTarget").apply()
        }
    }

    fun launchResult(context: Context, failure: RuntimeException? = null, target: String = "home") {
        runCatching {
            prefs(context).edit()
                .putString("launchResult", if (failure == null) "startActivity-returned" else "failed")
                .putString("launchTarget", target)
                .putString("failureClass", failure?.javaClass?.simpleName?.take(80)
                    ?.replace(Regex("[^A-Za-z0-9_$]"), "?")).apply()
        }
    }

    fun report(context: Context): String {
        pendingLockedBoot?.let {
            return "Boot diagnostics received=false${it.summary()}; no normal BOOT_COMPLETED has been recorded."
        }
        return runCatching {
        val prefs = prefs(context)
        val receivedAt = prefs.getLong("receivedAt", 0)
        val lockedAt = prefs.getLong("lockedBootReceivedAt", 0)
        val lockedDetails = if (lockedAt > 0) {
            " lockedBootReceivedAtEpochMs=$lockedAt" +
                " lockedBootElapsedMs=${prefs.getLong("lockedBootElapsedMs", -1L)}" +
                " lockedBootPid=${prefs.getInt("lockedBootPid", -1)}" +
                " lockedLaunchEnabled=${prefs.getBoolean("lockedLaunchEnabled", false)}" +
                " lockedUserUnlocked=${prefs.getString("lockedUserUnlocked", "unknown")}" +
                " lockedBluetoothState=${prefs.getInt("lockedBluetoothState", -1)}"
        } else ""
        if (receivedAt == 0L) {
            if (lockedAt == 0L) {
                "Boot diagnostics received=false; no boot delivery has been recorded by this version."
            } else {
                "Boot diagnostics received=false$lockedDetails; no normal BOOT_COMPLETED has been recorded."
            }
        } else {
            val receivedPid = prefs.getInt("receivedPid", -1)
            val receivedElapsed = prefs.getLong("receivedElapsedMs", -1L)
            val reuse = if (lockedAt > 0) {
                " sameProcessAtBoot=${receivedPid == prefs.getInt("lockedBootPid", -1)}" +
                    " lockedToNormalBootMs=${(receivedElapsed - prefs.getLong("lockedBootElapsedMs", receivedElapsed)).coerceAtLeast(0L)}"
            } else ""
            "Boot diagnostics received=true receivedAtEpochMs=$receivedAt " +
                "launchEnabledAtBoot=${prefs.getBoolean("launchEnabled", false)} " +
                "launchResult=${prefs.getString("launchResult", "unknown")} " +
                "failureClass=${prefs.getString("failureClass", "none") ?: "none"}" +
                " launchTarget=${prefs.getString("launchTarget", "none")}" +
                " receivedElapsedMs=$receivedElapsed receivedPid=$receivedPid" +
                " receivedBluetoothState=${prefs.getInt("receivedBluetoothState", -1)}" +
                lockedDetails + reuse + "; " +
                "startActivity-returned does not prove the OEM displayed the app."
        }
        }.getOrDefault("Boot diagnostics unavailable.")
    }
}
