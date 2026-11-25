package run.jianyun.coplay.network

import run.jianyun.coplay.storage.PreferenceFiles

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import java.io.IOException

object CarWifiClientGuard {
    private const val PREFS = PreferenceFiles.SETTINGS
    private const val KEY_KEEP_OFF = "keep_car_wifi_off"
    private const val KEY_TURNED_OFF = "car_wifi_turned_off"
    private const val GLOBAL_WIFI_ON = "wifi_on"
    private const val POLL_MILLIS = 100L

    const val CLIENT_RESTORE_WAIT_MILLIS = 15_000L

    enum class Restore { NOT_NEEDED, NOW, NEXT_START, FAILED }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun keepOff(context: Context): Boolean = prefs(context).getBoolean(KEY_KEEP_OFF, true)

    fun setKeepOff(context: Context, keepOff: Boolean) =
        prefs(context).edit().putBoolean(KEY_KEEP_OFF, keepOff).apply()

    fun turnedOffByCoPlay(context: Context): Boolean = context.getSharedPreferences(PreferenceFiles.RUNTIME, Context.MODE_PRIVATE).getBoolean(KEY_TURNED_OFF, false)

    fun persistedState(context: Context): Int? =
        runCatching { Settings.Global.getInt(context.contentResolver, GLOBAL_WIFI_ON) }.getOrNull()

    internal fun shouldTurnOff(sdk: Int, keepOff: Boolean, persisted: Int?, clientState: Int?): Boolean =
        sdk == 28 && keepOff && (persistedOn(persisted) ||
            clientState == WifiManager.WIFI_STATE_ENABLED || clientState == WifiManager.WIFI_STATE_ENABLING)

    internal fun shouldAwaitClient(sdk: Int, keepOff: Boolean, persisted: Int?, clientState: Int?): Boolean =
        sdk == 28 && !keepOff && persistedOn(persisted) && clientState != WifiManager.WIFI_STATE_ENABLED

    private fun persistedOn(persisted: Int?) = persisted == 1 || persisted == 2

    @Suppress("DEPRECATION")
    fun beforeHotspotStart(context: Context, log: (String) -> Unit): Boolean {
        val wifi = context.getSystemService(WifiManager::class.java) ?: return false
        val persisted = persistedState(context)
        val clientState = runCatching { wifi.wifiState }.getOrNull()
        if (!shouldTurnOff(Build.VERSION.SDK_INT, keepOff(context), persisted, clientState)) return false
        val accepted = runCatching { wifi.setWifiEnabled(false) }.getOrDefault(false)
        if (accepted) context.getSharedPreferences(PreferenceFiles.RUNTIME, Context.MODE_PRIVATE).edit().putBoolean(KEY_TURNED_OFF, true).apply()
        log("car Wi-Fi client kept off: persisted=${persisted ?: "unknown"} clientState=${stateLabel(clientState)} accepted=$accepted")
        return accepted
    }

    @Suppress("DEPRECATION")
    fun beforeExistingWifiStart(context: Context, log: (String) -> Unit) {
        if (Build.VERSION.SDK_INT != 28) return
        val wifi = context.getSystemService(WifiManager::class.java)
            ?: throw IOException("WifiManager is unavailable")
        val state = wifi.wifiState
        val needsEnable = state != WifiManager.WIFI_STATE_ENABLED && state != WifiManager.WIFI_STATE_ENABLING
        if (needsEnable && !wifi.setWifiEnabled(true)) {
            throw IOException("Could not enable the car Wi-Fi client. Turn it on in system settings and connect again")
        }
        context.getSharedPreferences(PreferenceFiles.RUNTIME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_TURNED_OFF, false).apply()
        log("car Wi-Fi client required by existing Wi-Fi: clientState=${stateLabel(state)} enableRequested=$needsEnable")
    }

    @Suppress("DEPRECATION")
    fun awaitClientRestore(context: Context, timeoutMillis: Long, isCancelled: () -> Boolean): Long? {
        val wifi = context.getSystemService(WifiManager::class.java) ?: return null
        fun clientState() = runCatching { wifi.wifiState }.getOrNull()
        if (!shouldAwaitClient(Build.VERSION.SDK_INT, keepOff(context), persistedState(context), clientState())) return null
        val started = SystemClock.elapsedRealtime()
        while (clientState() != WifiManager.WIFI_STATE_ENABLED &&
            SystemClock.elapsedRealtime() - started < timeoutMillis && !isCancelled()) {
            try {
                Thread.sleep(POLL_MILLIS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
        return SystemClock.elapsedRealtime() - started
    }

    @Suppress("DEPRECATION")
    fun restore(context: Context, hotspotInUse: Boolean): Restore {
        if (!turnedOffByCoPlay(context)) return Restore.NOT_NEEDED
        val restored = if (hotspotInUse) {
            runCatching { Settings.Global.putInt(context.contentResolver, GLOBAL_WIFI_ON, 1) }.getOrDefault(false)
        } else {
            runCatching { context.getSystemService(WifiManager::class.java)?.setWifiEnabled(true) == true }.getOrDefault(false)
        }
        if (!restored) return Restore.FAILED
        context.getSharedPreferences(PreferenceFiles.RUNTIME, Context.MODE_PRIVATE).edit().putBoolean(KEY_TURNED_OFF, false).apply()
        return if (hotspotInUse) Restore.NEXT_START else Restore.NOW
    }

    @Suppress("DEPRECATION")
    fun diagnostic(context: Context): String {
        val clientState = runCatching { context.getSystemService(WifiManager::class.java)?.wifiState }.getOrNull()
        return "Car Wi-Fi client: keepOff=${keepOff(context)} turnedOffByCoPlay=${turnedOffByCoPlay(context)} " +
            "persisted=${persistedState(context) ?: "unknown"} clientState=${stateLabel(clientState)} " +
            "vendorPowerModeState=${systemProperty("persist.vendor.lge.wifimodestate")} " +
            "vendorWcpConnect=${systemProperty("persist.service.wcp.connect")}"
    }

    @SuppressLint("PrivateApi")
    private fun systemProperty(name: String): String = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java, String::class.java)
            .invoke(null, name, "") as String
    }.getOrNull()?.ifEmpty { "unset" } ?: "unreadable"

    private fun stateLabel(state: Int?): String = when (state) {
        WifiManager.WIFI_STATE_DISABLING -> "disabling"
        WifiManager.WIFI_STATE_DISABLED -> "disabled"
        WifiManager.WIFI_STATE_ENABLING -> "enabling"
        WifiManager.WIFI_STATE_ENABLED -> "enabled"
        else -> "unknown"
    }
}
