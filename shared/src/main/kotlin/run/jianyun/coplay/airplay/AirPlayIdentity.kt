// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

package run.jianyun.coplay.airplay

import java.util.UUID
import kotlin.text.toHexString as standardHex

data class AirPlayIdentity(
    val privateKey: ByteArray,
    val publicKey: ByteArray,
    val pairingId: String,
) {
    val publicKeyHex: String
        get() = publicKey.standardHex()

    companion object {
        fun generate(): AirPlayIdentity {
            val keys = AirPlayCrypto.ed25519Generate()
            val pairingId = UUID.randomUUID().toString()
            return AirPlayIdentity(keys.privateKey, keys.publicKey, pairingId)
        }
    }
}
