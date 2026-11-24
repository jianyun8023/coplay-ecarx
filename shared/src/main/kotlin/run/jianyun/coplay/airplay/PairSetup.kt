// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

package run.jianyun.coplay.airplay

import java.io.Closeable

private const val UNOPENED = -1L
private const val CLOSED = 0L

class PairSetup(private val identity: AirPlayIdentity, private val pairings: PairingStore) : Closeable {
    private var handle = UNOPENED

    val complete: Boolean
        @Synchronized get() = handle != UNOPENED && handle != CLOSED && NativePairSetup.complete(handle)

    @Synchronized
    fun handle(body: ByteArray): ByteArray {
        check(handle != CLOSED) { "PairSetup is closed" }
        if (handle == UNOPENED) {
            NativeMedia.requireAvailable()
            handle = NativePairSetup.create(identity.privateKey, identity.publicKey, identity.pairingId.toByteArray())
                .also { check(it != 0L) }
        }
        return NativePairSetup.handle(handle, body, pairings)
    }

    @Synchronized
    override fun close() {
        val owner = handle
        handle = CLOSED
        if (owner != UNOPENED && owner != CLOSED) NativePairSetup.destroy(owner)
    }
}
