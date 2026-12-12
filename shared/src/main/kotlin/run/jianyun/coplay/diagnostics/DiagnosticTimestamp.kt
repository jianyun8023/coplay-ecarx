// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.diagnostics

import java.time.Instant
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale

private val timestampFormatter = DateTimeFormatterBuilder().appendInstant(3).toFormatter(Locale.ROOT)
private val legacyEpochField = Regex("""(?m)(^at|(?<!\S)(?:at|startedAt|observedAt)EpochMs)=(-?\d+)(?=\s|$)""")

fun diagnosticTimestamp(epochMillis: Long = System.currentTimeMillis()): String =
    timestampFormatter.format(Instant.ofEpochMilli(epochMillis))

fun formatLegacyDiagnosticTimestamps(text: String): String =
    legacyEpochField.replace(text) { match ->
        val (field, value) = match.destructured
        val millis = value.toLongOrNull() ?: return@replace match.value
        "${field.removeSuffix("EpochMs")}=${diagnosticTimestamp(millis)}"
    }
