// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

package run.jianyun.coplay.airplay

import java.io.Closeable

class PairVerify(identity: AirPlayIdentity, private val pairings: PairingStore) : Closeable {
    data class ControlKeys(val readKey: ByteArray, val writeKey: ByteArray)

    init {
        NativeMedia.requireAvailable()
    }

    private var handle = NativePairVerify.create(identity.privateKey, identity.pairingId.toByteArray()).also {
        check(it != 0L)
    }

    val isVerified: Boolean
        @Synchronized get() = handle != 0L && NativePairVerify.verified(handle)

    val verifiedControllerId: String?
        @Synchronized get() = if (handle == 0L) null else NativePairVerify.controllerId(handle)?.toString(Charsets.UTF_8)

    val controlKeys: ControlKeys?
        @Synchronized get() = if (handle == 0L) null else NativePairVerify.keys(handle)

    val shared: ByteArray?
        @Synchronized get() = if (handle == 0L) null else NativePairVerify.shared(handle)

    @Synchronized
    fun handle(body: ByteArray): ByteArray {
        check(handle != 0L) { "PairVerify is closed" }
        return NativePairVerify.handle(handle, body, pairings)
    }

    @Synchronized
    override fun close() {
        if (handle == 0L) return
        NativePairVerify.destroy(handle)
        handle = 0L
    }
}
