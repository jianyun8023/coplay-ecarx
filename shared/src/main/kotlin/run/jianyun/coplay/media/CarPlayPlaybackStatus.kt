package run.jianyun.coplay.media

import run.jianyun.coplay.airplay.NativeMedia
import run.jianyun.coplay.iap2.wire.Iap2Frame

data class CarPlayNowPlaying(
    val title: String? = null,
    val album: String? = null,
    val artist: String? = null,
    val artworkTransferId: Int? = null,
    val sourceApp: String? = null,
    val durationMillis: Long? = null,
    val elapsedMillis: Long? = null,
    val playing: Boolean = false,
)

data class CarPlayGlanceSong(
    val title: String? = null,
    val artist: String? = null,
    val playing: Boolean = false,
)

class CarPlayPlaybackStatus {
    private val owner = run { NativeMedia.requireAvailable(); arrayOf(NativePlaybackCore.nowCreate()) }
    @get:Synchronized val nowPlaying: CarPlayNowPlaying get() = NativePlaybackCore.nowSnapshot(owner)
    val playing: Boolean get() = nowPlaying.playing

    @Synchronized fun acceptUpdate(frame: Iap2Frame): CarPlayNowPlaying? =
        NativePlaybackCore.nowAccept(owner, frame.messageId, frame.payload)

    @Synchronized fun accept(frame: Iap2Frame): Boolean? {
        val previous = playing
        return acceptUpdate(frame)?.playing?.takeIf { it != previous }
    }

    @Synchronized fun clear(): Boolean? = NativePlaybackCore.nowClear(owner, false)?.playing
    @Synchronized fun clearAll(): CarPlayNowPlaying? = NativePlaybackCore.nowClear(owner, true)

    companion object { const val NOW_PLAYING_UPDATE = 0x5001 }
}

internal object NativePlaybackCore {
    @JvmStatic external fun autoPlayDuplicate(sameSession: Boolean): Boolean
    @JvmStatic external fun autoPlayTransition(token: Long, event: Int, ownership: LongArray?, presence: LongArray?): Long
    @JvmStatic external fun autoPlayQuery(token: Long, field: Int): Long
    @JvmStatic external fun nowCreate(): LongArray
    @JvmStatic external fun nowSnapshot(owner: Array<LongArray>): CarPlayNowPlaying
    @JvmStatic external fun nowAccept(owner: Array<LongArray>, id: Int, payload: ByteArray): CarPlayNowPlaying?
    @JvmStatic external fun nowClear(owner: Array<LongArray>, all: Boolean): CarPlayNowPlaying?
    @JvmStatic fun decodeText(bytes: ByteArray): String? = bytes.decodeToString().trim().ifEmpty { null }

    @JvmStatic external fun glanceCreate(): LongArray
    @JvmStatic external fun glanceSnapshot(owner: Array<LongArray>): CarPlayGlanceSong?
    @JvmStatic external fun glanceAccept(owner: Array<LongArray>, id: Int, payload: ByteArray): CarPlayGlanceSong?
    @JvmStatic external fun glanceClear(owner: Array<LongArray>): CarPlayGlanceSong?
    @JvmStatic fun decodeRawText(bytes: ByteArray): String = bytes.decodeToString()

    @JvmStatic external fun navigationCreate(): LongArray
    @JvmStatic external fun navigationEvent(owner: Array<LongArray>, event: Int, id: Long,
        stream: Int, hasStream: Boolean, now: Long, buffered: Long, tail: Long, priority: Boolean): Long
    @JvmStatic external fun navigationSnapshot(owner: Array<LongArray>, now: Long): LongArray
}

class AutoPlayRecovery {
    enum class Action { WAIT, SEND, GIVE_UP }
    private var token = 0L
    init { NativeMedia.requireAvailable() }
    fun duplicate(sameSession: Boolean): Boolean = NativePlaybackCore.autoPlayDuplicate(sameSession)
    fun reset() { token = NativePlaybackCore.autoPlayTransition(token, 0, null, null) }
    val checks: Int get() = NativePlaybackCore.autoPlayQuery(token, 0).toInt()
    val maxChecks: Int get() = NativePlaybackCore.autoPlayQuery(token, 2).toInt()
    val initialDelayMillis: Long get() = NativePlaybackCore.autoPlayQuery(token, 3)
    val retryDelayMillis: Long get() = NativePlaybackCore.autoPlayQuery(token, 4)
    fun check(bluetoothOn: Boolean, view: OwnershipView): Action {
        token = NativePlaybackCore.autoPlayTransition(token, if (bluetoothOn) 1 else 2, view.ownership, view.presence)
        return Action.entries[NativePlaybackCore.autoPlayQuery(token, 1).toInt()]
    }
}
