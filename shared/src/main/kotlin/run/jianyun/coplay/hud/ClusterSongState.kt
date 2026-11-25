package run.jianyun.coplay.hud

import run.jianyun.coplay.airplay.NativeMedia
import run.jianyun.coplay.iap2.wire.Iap2Frame
import run.jianyun.coplay.media.CarPlayGlanceSong
import run.jianyun.coplay.media.NativePlaybackCore

internal data class ClusterSong(val text: String, val playing: Boolean)

internal class ClusterSongState {
    private val owner = run { NativeMedia.requireAvailable(); arrayOf(NativePlaybackCore.glanceCreate()) }
    private var last: ClusterSong? = null

    fun accept(frame: Iap2Frame): ClusterSong? {
        val update = NativePlaybackCore.glanceAccept(owner, frame.messageId, frame.payload) ?: return null
        val next = card(update)
        if (next == last) return null
        last = next
        return next
    }

    fun current(): ClusterSong? = last

    fun clear() {
        NativePlaybackCore.glanceClear(owner)
        last = null
    }

    private fun card(update: CarPlayGlanceSong): ClusterSong? =
        text(update.title, update.artist)?.let { ClusterSong(it, update.playing) }

    companion object {
        const val NOW_PLAYING_UPDATE = 0x5001

        fun text(title: String?, artist: String?): String? {
            val name = title?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val full = artist?.trim()?.takeIf { it.isNotEmpty() }?.let { "$name — $it" } ?: name
            var end = full.length
            while (full.substring(0, end).toByteArray(Charsets.UTF_16LE).size > MAX_TEXT_BYTES) {
                end--
                if (end > 0 && Character.isLowSurrogate(full[end])) end--
            }
            return full.substring(0, end)
        }

        const val MAX_TEXT_BYTES = 255
    }
}
