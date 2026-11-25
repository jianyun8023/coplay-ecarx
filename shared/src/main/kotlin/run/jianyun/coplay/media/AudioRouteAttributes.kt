package run.jianyun.coplay.media

import android.media.AudioAttributes

object AudioRouteAttributes {
    fun resolve(streamType: Int, usageAttributes: () -> AudioAttributes): AudioAttributes =
        LegacyAudioFallback.attributes(streamType) ?: usageAttributes()

    fun navigation(streamType: Int): AudioAttributes =
        resolve(streamType, NavigationAudioAttributes::create)
}
