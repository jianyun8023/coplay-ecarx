// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

package run.jianyun.coplay.airplay

import java.io.Closeable

class ControlCipher(readKey: ByteArray, writeKey: ByteArray) : Closeable {
    data class Decrypted(val data: ByteArray, val rest: ByteArray)

    init {
        NativeMedia.requireAvailable()
    }

    private var handle = NativeControlCipher.create(readKey, writeKey).also { check(it != 0L) }

    @Synchronized
    fun encrypt(plaintext: ByteArray): ByteArray = NativeControlCipher.encrypt(openHandle(), plaintext)

    @Synchronized
    fun decrypt(buffer: ByteArray): Decrypted = NativeControlCipher.decrypt(openHandle(), buffer)

    @Synchronized
    internal fun readRtsp(input: Long, buffer: ByteArray, count: Int): RtspMessage.Parsed =
        NativeRtsp.inputFeed(input, buffer, count, openHandle())

    @Synchronized
    override fun close() {
        if (handle == 0L) return
        NativeControlCipher.destroy(handle)
        handle = 0L
    }

    // Callers hold this instance's monitor until their native operation returns.
    private fun openHandle(): Long {
        check(handle != 0L) { "ControlCipher is closed" }
        return handle
    }
}
