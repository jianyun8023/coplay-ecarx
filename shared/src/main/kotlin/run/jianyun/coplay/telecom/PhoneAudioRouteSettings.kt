package run.jianyun.coplay.telecom

import run.jianyun.coplay.storage.PreferenceFiles

import android.content.Context

object PhoneAudioRouteSettings {
    private const val PREFS = PreferenceFiles.SETTINGS
    private const val KEY_CALL = "carplay_call"
    private const val KEY_APPS = "voip_apps"

    fun carPlayCalls(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CALL, false)

    fun setCarPlayCalls(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CALL, enabled).apply()
    }

    fun voipApps(context: Context): Boolean =
        prefs(context).getBoolean(KEY_APPS, false)

    fun setVoipApps(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_APPS, enabled).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
