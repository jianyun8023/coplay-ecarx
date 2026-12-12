// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay.diagnostics

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private val timestampFormatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
    timeZone = TimeZone.getTimeZone("UTC")
}
private val legacyEpochField = Regex("""(?m)(^at|(?<!\S)(?:at|startedAt|observedAt)EpochMs)=(-?\d+)(?=\s|$)""")

fun diagnosticTimestamp(epochMillis: Long = System.currentTimeMillis()): String =
    synchronized(timestampFormatter) { timestampFormatter.format(Date(epochMillis)) }

fun formatLegacyDiagnosticTimestamps(text: String): String =
    legacyEpochField.replace(text) { match ->
        val (field, value) = match.destructured
        val millis = value.toLongOrNull() ?: return@replace match.value
        "${field.removeSuffix("EpochMs")}=${diagnosticTimestamp(millis)}"
    }
