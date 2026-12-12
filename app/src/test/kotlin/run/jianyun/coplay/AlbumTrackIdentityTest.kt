package run.jianyun.coplay

import run.jianyun.coplay.media.CarPlayNowPlaying
import org.junit.Assert.*
import org.junit.Test

class AlbumTrackIdentityTest {
    private val track = CarPlayNowPlaying(title = "song", artist = "artist", album = "album",
        sourceApp = "Music", durationMillis = 180_000, artworkTransferId = 1,
        elapsedMillis = 60_000, playing = true)

    @Test fun lyricsProgressAndArtworkUpdatesKeepTheCurrentTrack() {
        val updates = listOf(
            "title" to track.copy(title = "another title"),
            "artist" to track.copy(artist = "another artist"),
            "lyrics" to track.copy(title = "lyric", artist = "lyric"),
            "lyrics with progress" to track.copy(title = "next line", artist = "translation", elapsedMillis = 60_500),
            "replacement artwork" to track.copy(artworkTransferId = 2),
            "cleared artwork" to track.copy(artworkTransferId = null),
        )
        for ((reason, next) in updates) assertFalse(reason, albumTrackChanged(track, next))
    }

    @Test fun playbackRestartAndStableMetadataChangesIdentifyANewTrack() {
        val changes = listOf(
            "restart" to track.copy(elapsedMillis = 0),
            "restart with title" to track.copy(title = "next", elapsedMillis = 0),
            "album" to track.copy(album = "other"),
            "source" to track.copy(sourceApp = "other"),
            "duration" to track.copy(durationMillis = 240_000),
        )
        for ((reason, next) in changes) assertTrue(reason, albumTrackChanged(track, next))
    }

    @Test fun delayedFirstReferenceAndSourceAreAccepted() {
        assertFalse(albumTrackChanged(CarPlayNowPlaying(), track.copy(artworkTransferId = null)))
        assertFalse(albumTrackChanged(track.copy(artworkTransferId = null), track))
        assertFalse(albumTrackChanged(track.copy(sourceApp = null), track.copy(sourceApp = "Music")))
    }
}
