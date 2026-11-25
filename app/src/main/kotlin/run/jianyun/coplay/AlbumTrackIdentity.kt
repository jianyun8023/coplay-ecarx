package run.jianyun.coplay

import run.jianyun.coplay.media.CarPlayNowPlaying
import run.jianyun.coplay.media.PlaybackMetadataCore

internal fun albumTrackChanged(previous: CarPlayNowPlaying, next: CarPlayNowPlaying): Boolean =
    PlaybackMetadataCore.trackChanged(previous, next)
