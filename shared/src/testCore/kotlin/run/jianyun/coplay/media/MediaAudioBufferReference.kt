package run.jianyun.coplay.media

import run.jianyun.coplay.media.reference.KotlinMediaAudioBuffer

internal fun MediaAudioBuffer.kotlinStartBytesFor(plannedStartBytes: Int, actualCapacityBytes: Int, writeChunkBytes: Int): Int =
    KotlinMediaAudioBuffer.kotlinStartBytesFor(plannedStartBytes, actualCapacityBytes, writeChunkBytes)
