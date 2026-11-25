package run.jianyun.coplay.setup

import run.jianyun.coplay.storage.PreferenceFiles

import android.content.Context

object SetupGuide {
    const val STEP_CONNECTION = 0
    const val STEP_IPHONE = 1
    const val STEP_FEATURES = 2
    const val STEP_DONE = 3
    const val STEP_COUNT = 3

    enum class Feature { AUTO_CONNECT, LOCATION }

    /** TESTED: confirmed on at least one car. HIDDEN: not offered in the guide. */
    enum class Status { TESTED, EXPERIMENTAL, HIDDEN }

    data class Entry(val feature: Feature, val status: Status)

    fun features(): List<Entry> = listOf(
        Entry(Feature.AUTO_CONNECT, Status.TESTED),
        Entry(Feature.LOCATION, Status.TESTED),
    )

    private fun prefs(context: Context) = context.getSharedPreferences(PreferenceFiles.SETTINGS, Context.MODE_PRIVATE)

    fun seen(context: Context): Boolean = prefs(context).getBoolean("setup_guide_seen", false)

    fun markSeen(context: Context) {
        prefs(context).edit().putBoolean("setup_guide_seen", true).apply()
    }

    fun shouldOpenOnLaunch(seen: Boolean, phoneChosen: Boolean): Boolean = !seen && !phoneChosen
}
