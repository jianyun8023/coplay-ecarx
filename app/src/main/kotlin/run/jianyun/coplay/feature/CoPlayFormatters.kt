// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.feature

import run.jianyun.coplay.BuildConfig
import run.jianyun.coplay.diagnostics.diagnosticTimestamp

internal object CoPlayFormatters {
    fun gearLetter(value: Int): String = when (value) {
        1 -> "P"
        2 -> "R"
        3 -> "N"
        else -> "D"
    }

    fun channelLabel(value: Int): String = value.toString()

    fun reportFileName(nowMillis: Long = System.currentTimeMillis()): String {
        val timestamp = diagnosticTimestamp(nowMillis).replace("-", "").replace(":", "")
        return "CoPlay-v${BuildConfig.VERSION_CODE}-$timestamp.txt"
    }
}
