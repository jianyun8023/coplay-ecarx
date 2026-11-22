// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay.feature

import run.jianyun.coplay.SessionLogFile

/**
 * Pure formatting of the diagnostic report for on-screen display. The saved/exported file keeps the
 * full text; the preview keeps the head (version, head unit, settings, snapshots, log identity) and
 * the current run's newest part, with an ellipsis between them.
 *
 * Extracted from CoPlayActivity (C2 refactor): no Android/Context dependency, unit-testable.
 */
internal object DiagnosticsReportFormatter {
    const val VIEW_MAX_CHARS = 200_000
    const val HEAD_MAX_CHARS = 20_000

    fun tail(report: String): String {
        val history = SessionLogFile.REPORT_NAMES.drop(1)
            .mapNotNull { report.indexOf("\n--- $it ---").takeIf { index -> index >= 0 } }.minOrNull() ?: -1
        val current = report.indexOf("--- coplay.log ---")
        if (report.length > VIEW_MAX_CHARS && current >= 0 && history > current) {
            return tail(report.substring(0, history)) + "\n…\nHistory retained in the full exported report."
        }
        if (report.length <= VIEW_MAX_CHARS) return report
        val cut = report.length - VIEW_MAX_CHARS
        val lineStart = report.indexOf('\n', cut - 1) + 1
        val start = if (lineStart > 0 && report.length - lineStart >= VIEW_MAX_CHARS / 2) lineStart
        else if (Character.isLowSurrogate(report[cut])) cut + 1 else cut
        val head = head(report)
        if (head.length >= start) return report
        return head + "…\n" + report.substring(start)
    }

    fun head(report: String): String {
        val firstLog = SessionLogFile.REPORT_NAMES
            .map { name -> "--- $name ---" }
            .mapNotNull { marker ->
                if (report.startsWith(marker)) 0 else report.indexOf("\n$marker").takeIf { it >= 0 }?.plus(1)
            }
            .minOrNull() ?: return ""
        var headEnd = firstLog
        var lineStart = report.indexOf('\n', firstLog) + 1
        while (lineStart > 0 && lineStart < report.length && lineStart < HEAD_MAX_CHARS) {
            val lineEnd = report.indexOf('\n', lineStart).takeIf { it >= 0 } ?: report.length
            val line = report.substring(lineStart, lineEnd)
            if (!line.startsWith("Log file ") && !line.startsWith("Log identity:") &&
                !line.startsWith("CoPlay log started ")) break
            headEnd = minOf(lineEnd + 1, report.length)
            lineStart = headEnd
        }
        if (headEnd <= HEAD_MAX_CHARS) return report.substring(0, headEnd)
        val lineEnd = report.lastIndexOf('\n', HEAD_MAX_CHARS - 1) + 1
        val end = when {
            lineEnd > 0 -> lineEnd
            Character.isHighSurrogate(report[HEAD_MAX_CHARS - 1]) -> HEAD_MAX_CHARS - 1
            else -> HEAD_MAX_CHARS
        }
        return report.substring(0, end)
    }
}
