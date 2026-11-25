package run.jianyun.coplay.network

import run.jianyun.coplay.storage.PreferenceFiles

import android.content.Context
import run.jianyun.coplay.orchestration.WirelessHotspotMode

object CarHotspotSettings {
    private fun prefs(context: Context) = context.getSharedPreferences(PreferenceFiles.SETTINGS, Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = prefs(context).getBoolean("auto_enable", true)

    fun setEnabled(context: Context, enabled: Boolean) =
        prefs(context).edit().putBoolean("auto_enable", enabled).apply()

    fun configWrite(context: Context): Boolean = prefs(context).getBoolean("config_write", false)

    fun setConfigWrite(context: Context, enabled: Boolean) =
        prefs(context).edit().putBoolean("config_write", enabled).apply()

    fun shouldEnable(context: Context, wireless: Boolean, mode: WirelessHotspotMode): Boolean =
        enabled(context) && wireless && mode == WirelessHotspotMode.MANUAL

    fun offReportIgnored(context: Context): Boolean = prefs(context).getBoolean("ignore_off_report", false)

    fun setOffReportIgnored(context: Context, ignored: Boolean) =
        prefs(context).edit().putBoolean("ignore_off_report", ignored).apply()

    fun reportedOff(context: Context, state: Boolean?): Boolean {
        if (state == true) {
            if (offReportIgnored(context)) setOffReportIgnored(context, false)
            return false
        }
        return state == false && !offReportIgnored(context)
    }

    fun hotspotNeverCameUp(context: Context, state: Boolean?): Boolean {
        if (state != false || !offReportIgnored(context)) return false
        setOffReportIgnored(context, false)
        return true
    }
}
