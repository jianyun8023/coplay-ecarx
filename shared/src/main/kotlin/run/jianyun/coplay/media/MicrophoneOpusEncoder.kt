package run.jianyun.coplay.media

import java.io.Closeable

internal interface MicrophoneOpusEncoder : Closeable {
    val implementation: String

    val available: Boolean

    fun encode(pcm: ByteArray): List<ByteArray>
}
