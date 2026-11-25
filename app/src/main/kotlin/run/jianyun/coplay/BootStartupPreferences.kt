package run.jianyun.coplay

import run.jianyun.coplay.storage.PreferenceFiles

import android.content.Context

internal object BootStartupPreferences {
    private const val PREFS = PreferenceFiles.BOOT
    private const val KEY_AUTO_START_ON_BOOT = "auto_start_on_boot"

    private fun prefs(context: Context) = context.createDeviceProtectedStorageContext()
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun loadAutoStartOnBoot(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_START_ON_BOOT, true)

    fun saveAutoStartOnBoot(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_START_ON_BOOT, enabled).apply()
    }
}
