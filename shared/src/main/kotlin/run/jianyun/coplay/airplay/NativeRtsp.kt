// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

package run.jianyun.coplay.airplay

internal object NativeRtsp {
    @JvmStatic external fun parse(buffer: ByteArray): RtspMessage.Parsed

    @JvmStatic external fun response(
        protocol: String,
        status: Int,
        reason: String?,
        cseq: String?,
        headers: Array<String>,
        body: ByteArray,
    ): ByteArray

    @JvmStatic external fun inputCreate(): Long
    @JvmStatic external fun inputFeed(handle: Long, buffer: ByteArray, count: Int, cipher: Long): RtspMessage.Parsed
    @JvmStatic external fun inputEncryptedBytes(handle: Long): Int
    @JvmStatic external fun inputDestroy(handle: Long)
}
