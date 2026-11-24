// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

package run.jianyun.coplay.airplay

import java.io.Closeable

internal class RtspInput : Closeable {
    init {
        NativeMedia.requireAvailable()
    }

    private var handle = NativeRtsp.inputCreate().also { check(it != 0L) }

    val encryptedBytes: Int
        @Synchronized get() = if (handle == 0L) 0 else NativeRtsp.inputEncryptedBytes(handle)

    @Synchronized
    fun read(buffer: ByteArray, count: Int, cipher: ControlCipher?): List<RtspMessage.Request> {
        check(handle != 0L) { "RTSP input is closed" }
        val batch = if (cipher == null) {
            NativeRtsp.inputFeed(handle, buffer, count, 0L)
        } else {
            cipher.readRtsp(handle, buffer, count)
        }
        return batch.messages
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) {
            NativeRtsp.inputDestroy(handle)
            handle = 0L
        }
    }
}
