// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

package run.jianyun.coplay.airplay

import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.AEADBadTagException

object AirPlayCrypto {
    data class X25519KeyPair(val privateKey: ByteArray, val publicKey: ByteArray)
    data class Ed25519KeyPair(val privateKey: ByteArray, val publicKey: ByteArray)

    fun prepare() = NativeMedia.requireAvailable()

    val chachaImplementation: String get() = "ring"

    fun x25519Generate(): X25519KeyPair {
        val (privateKey, publicKey) = NativeCrypto.x25519Generate()
        return X25519KeyPair(privateKey, publicKey)
    }

    fun x25519Shared(privateKeyRaw: ByteArray, peerPublicKeyRaw: ByteArray): ByteArray =
        NativeCrypto.x25519Shared(privateKeyRaw, peerPublicKeyRaw)

    fun ed25519Generate(): Ed25519KeyPair {
        val (privateKey, publicKey) = NativeCrypto.ed25519Generate()
        return Ed25519KeyPair(privateKey, publicKey)
    }

    fun ed25519Sign(privateKeyRaw: ByteArray, data: ByteArray): ByteArray = NativeCrypto.ed25519Sign(privateKeyRaw, data)

    fun ed25519Verify(publicKeyRaw: ByteArray, data: ByteArray, signature: ByteArray): Boolean =
        NativeCrypto.ed25519Verify(publicKeyRaw, data, signature)

    fun hkdfSha512(inputKeyMaterial: ByteArray, salt: ByteArray, info: ByteArray, length: Int = 32): ByteArray =
        NativeCrypto.hkdfSha512(inputKeyMaterial, salt, info, length)

    fun sha512(vararg parts: ByteArray): ByteArray = NativeCrypto.sha512(parts)

    fun chachaSeal(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray =
        NativeCrypto.chachaSeal(key, nonce, plaintext, aad)

    fun chachaOpen(
        key: ByteArray,
        nonce: ByteArray,
        ciphertextAndTag: ByteArray,
        aad: ByteArray = ByteArray(0),
        offset: Int = 0,
        length: Int = ciphertextAndTag.size - offset,
        aadOffset: Int = 0,
        aadLength: Int = aad.size - aadOffset,
    ): ByteArray {
        require(offset >= 0 && length >= 0 && offset <= ciphertextAndTag.size - length)
        require(aadOffset >= 0 && aadLength >= 0 && aadOffset <= aad.size - aadLength)
        require(key.size == 32) { "ChaCha20 requires a 256 bit key" }
        require(nonce.size == 12) { "ChaCha20Poly1305 nonce must be 96 bits" }
        prepare()
        if (length >= 16) {
            val output = ByteArray(length - 16)
            val size = NativeMedia.chachaOpen(key, nonce, aad, aadOffset, aadLength, ciphertextAndTag, offset, length, output, 0)
            if (size >= 0) return output
        }
        throw AEADBadTagException("ChaCha20-Poly1305 tag mismatch")
    }

    fun nonce64(counter: Long): ByteArray =
        ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putLong(4, counter).array()

    fun nonceLabel(label: String): ByteArray {
        val encoded = label.toByteArray(Charsets.US_ASCII)
        return ByteArray(12).also { encoded.copyInto(it, destinationOffset = 4, endIndex = minOf(8, encoded.size)) }
    }
}
