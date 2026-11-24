// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

package run.jianyun.coplay.airplay

internal object NativeControlCipher {
    @JvmStatic external fun create(readKey: ByteArray, writeKey: ByteArray): Long
    @JvmStatic external fun encrypt(handle: Long, plaintext: ByteArray): ByteArray
    @JvmStatic external fun decrypt(handle: Long, buffer: ByteArray): ControlCipher.Decrypted
    @JvmStatic external fun destroy(handle: Long)
}
