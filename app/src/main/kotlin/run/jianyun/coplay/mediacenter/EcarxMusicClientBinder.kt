package run.jianyun.coplay.mediacenter

import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Parcel
import android.os.Parcelable
import run.jianyun.coplay.MediaPowerDiagnostics
import run.jianyun.coplay.airplay.CarPlayMediaButton

internal class EcarxMusicClientBinder(host: Host, private val main: Handler) : Binder() {
    internal interface Host {
        fun current(client: EcarxMusicClientBinder): Boolean
        fun command(command: Int)
        fun playback(): IBinder?
        fun progress(): Long
        fun playlist(): List<Parcelable>
    }

    @Volatile private var host: Host? = host

    init { attachInterface(null, DESCRIPTOR) }

    fun retire() { host = null }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code !in FIRST_TRANSACTION..LAST_TRANSACTION) return super.onTransact(code, data, reply, flags)
        data.enforceInterface(DESCRIPTOR)
        val owner = host?.takeIf { it.current(this) }
        reply?.writeNoException()
        when (code) {
            in COMMANDS -> reply?.writeInt(flag(owner != null && post(COMMANDS.getValue(code))))
            SOURCE_SELECTED -> {
                val selected = data.readInt() == EcarxMediaCenterTransport.SOURCE
                reply?.writeInt(flag(owner != null && selected && post(EcarxMediaCenterTransport.SELECT_SOURCE)))
            }
            PLAYBACK_INFO -> reply?.writeStrongBinder(owner?.playback())
            SOURCE_TYPES -> reply?.writeIntArray(if (owner != null) intArrayOf(EcarxMediaCenterTransport.SOURCE) else intArrayOf())
            CURRENT_SOURCE -> reply?.writeInt(if (owner != null) EcarxMediaCenterTransport.SOURCE else -1)
            PROGRESS -> reply?.writeLong(owner?.progress() ?: 0L)
            PLAYLIST -> reply?.writeTypedList(
                if (owner != null && data.readInt() == EcarxMediaCenterTransport.SOURCE) owner.playlist() else emptyList())
            SOURCE_CHANGED -> {
                if (owner != null) note("onSourceChanged type=${data.readInt()} preApp=${data.readString()}")
                reply?.writeInt(0)
            }
            FOCUS_CHANGED -> if (owner != null) note("onMediaCenterFocusChanged previous=${data.readString()}")
            EXIT -> {
                if (owner != null) note("onExit")
                reply?.writeInt(0)
            }
            else -> {
                if (owner != null) note("code=$code not handled")
                reply?.writeInt(0)
            }
        }
        return true
    }

    private fun post(command: Int): Boolean = main.post { host?.takeIf { it.current(this) }?.command(command) }

    private fun note(message: String) {
        main.post { MediaPowerDiagnostics.note("Media center IMusicClient $message") }
    }

    companion object {
        const val DESCRIPTOR = "ecarx.xsf.mediacenter.IMusicClient"
        private const val FIRST_TRANSACTION = 1
        private const val SOURCE_SELECTED = 8
        private const val PLAYBACK_INFO = 10
        private const val SOURCE_TYPES = 11
        private const val CURRENT_SOURCE = 12
        private const val PROGRESS = 13
        private const val PLAYLIST = 14
        private const val SOURCE_CHANGED = 17
        private const val FOCUS_CHANGED = 25
        private const val EXIT = 26
        private const val LAST_TRANSACTION = EXIT
        private val COMMANDS = mapOf(1 to CarPlayMediaButton.PLAY, 2 to CarPlayMediaButton.PAUSE,
            3 to CarPlayMediaButton.NEXT, 4 to CarPlayMediaButton.PREVIOUS)
        private fun flag(value: Boolean) = if (value) 1 else 0
    }
}
