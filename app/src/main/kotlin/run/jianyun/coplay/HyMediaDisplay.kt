package run.jianyun.coplay

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import run.jianyun.coplay.media.CarPlayNowPlaying

internal object HyMediaDisplay {
    fun publish(context: Context, nowPlaying: CarPlayNowPlaying, artworkUri: Uri?) {
        runCatching {
            context.sendBroadcast(Intent("com.hyphp.hywebview.HyMediaReceiver")
                .setPackage("com.hyphp.hywebview")
                .putExtra("method", "dashboard")
                .putExtra("getTrackName", nowPlaying.title.orEmpty())
                .putExtra("getArtistName", nowPlaying.artist.orEmpty())
                .putExtra("getAlbumName", nowPlaying.album.orEmpty())
                .putExtra("getDuration", (nowPlaying.durationMillis ?: 0L).toString())
                .putExtra("getArtwork", artworkUri?.toString().orEmpty())
                .putExtra("appName", context.applicationInfo.loadLabel(context.packageManager).toString())
                .putExtra("pkgName", context.packageName)
                .putExtra("playState", if (nowPlaying.playing) "1" else "0"))
        }.onFailure { Log.w("CoPlay-MediaKeys", "HY display update failed", it) }
    }
}
