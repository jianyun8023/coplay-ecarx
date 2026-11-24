// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

package run.jianyun.coplay.airplay

import java.util.concurrent.ConcurrentHashMap

class PairingStore(private val onSave: ((String, ByteArray) -> Unit)? = null) {
    private val keys = ConcurrentHashMap<String, ByteArray>()

    fun save(identifier: String, longTermPublicKey: ByteArray) {
        val storedKey = longTermPublicKey.copyOf()
        keys[identifier] = storedKey
        onSave?.invoke(identifier, storedKey)
    }

    fun get(identifier: String): ByteArray? = keys[identifier]?.copyOf()

    fun clear() = keys.clear()
}
