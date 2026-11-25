package run.jianyun.coplay.media

import android.content.Context
import android.provider.Settings
import kotlin.math.roundToInt

object CarNavigationVolume {
    private const val KEY_PREFIX = "android.car.VOLUME_GROUP/"
    private const val MEDIA_GROUP = 0
    private const val NAVIGATION_GROUP = 1
    private const val STEP_DB = 1.5

    fun relativeDb(context: Context): Int? {
        val media = step(context, MEDIA_GROUP) ?: return null
        val navigation = step(context, NAVIGATION_GROUP) ?: return null
        return relativeDb(media, navigation)
    }

    internal fun relativeDb(mediaStep: Int, navigationStep: Int): Int =
        NavigationAudioGain.clamp(((navigationStep - mediaStep) * STEP_DB).roundToInt())

    private fun step(context: Context, group: Int): Int? =
        runCatching { Settings.Global.getInt(context.contentResolver, KEY_PREFIX + group) }.getOrNull()
}
