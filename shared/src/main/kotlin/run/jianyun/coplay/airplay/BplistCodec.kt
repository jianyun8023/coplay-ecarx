// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.airplay

object BplistCodec {
    init {
        NativeMedia.requireAvailable()
    }

    fun encode(root: Any?): ByteArray = NativeBplist.encode(root)

    fun decode(bytes: ByteArray): Any? = NativeBplist.decode(bytes)
}
