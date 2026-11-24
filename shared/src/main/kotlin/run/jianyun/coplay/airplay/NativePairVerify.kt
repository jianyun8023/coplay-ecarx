// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

package run.jianyun.coplay.airplay

internal object NativePairVerify {
    @JvmStatic external fun create(privateSeed: ByteArray, accessoryId: ByteArray): Long
    @JvmStatic external fun handle(handle: Long, body: ByteArray, pairings: PairingStore): ByteArray
    @JvmStatic external fun verified(handle: Long): Boolean
    @JvmStatic external fun controllerId(handle: Long): ByteArray?
    @JvmStatic external fun keys(handle: Long): PairVerify.ControlKeys?
    @JvmStatic external fun shared(handle: Long): ByteArray?
    @JvmStatic external fun destroy(handle: Long)

    @JvmStatic
    fun lookup(pairings: PairingStore, identifier: ByteArray): ByteArray? =
        pairings.get(identifier.toString(Charsets.UTF_8))
}
