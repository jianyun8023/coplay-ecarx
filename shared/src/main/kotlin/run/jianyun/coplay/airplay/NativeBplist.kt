// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.airplay

internal object NativeBplist {
    @JvmStatic external fun encode(root: Any?): ByteArray

    @JvmStatic external fun decode(bytes: ByteArray): Any?
}
