// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay.feature

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Context-free value formatters extracted from CoPlayActivity (C2 refactor). Unit-testable. */
internal object CoPlayFormatters {
    /** Gear code as shown in the settings/diagnostics UI: 1=P, 2=R, 3=N, else D. */
    fun gearLetter(value: Int): String = when (value) {
        1 -> "P"
        2 -> "R"
        3 -> "N"
        else -> "D"
    }

    fun channelLabel(value: Int): String = value.toString()

    /** Default diagnostic report file name, e.g. CoPlay-20261122-153045-123.txt. */
    fun reportFileName(now: Date = Date(), locale: Locale = Locale.US): String =
        "CoPlay-${SimpleDateFormat("yyyyMMdd-HHmmss-SSS", locale).format(now)}.txt"
}
