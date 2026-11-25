package run.jianyun.coplay

import run.jianyun.coplay.media.CarPlayNowPlaying
import run.jianyun.coplay.media.PlaybackMetadataCore

/** Transfer IDs and frequently changing lyric fields do not identify a track. */
internal fun albumTrackChanged(previous: CarPlayNowPlaying, next: CarPlayNowPlaying): Boolean =
    PlaybackMetadataCore.trackChanged(previous, next)
