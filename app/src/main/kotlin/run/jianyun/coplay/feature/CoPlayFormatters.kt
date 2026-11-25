// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.feature

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object CoPlayFormatters {
    fun gearLetter(value: Int): String = when (value) {
        1 -> "P"
        2 -> "R"
        3 -> "N"
        else -> "D"
    }

    fun channelLabel(value: Int): String = value.toString()

    fun reportFileName(now: Date = Date(), locale: Locale = Locale.US): String =
        SimpleDateFormat("'CoPlay-'yyyyMMdd-HHmmss-SSS'.txt'", locale).format(now)
}
