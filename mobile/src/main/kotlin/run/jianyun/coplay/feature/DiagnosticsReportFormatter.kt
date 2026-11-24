// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.feature

import run.jianyun.coplay.SessionLogFile

internal object DiagnosticsReportFormatter {
    const val VIEW_MAX_CHARS = 200_000
    const val HEAD_MAX_CHARS = 20_000

    private val logNames = SessionLogFile.REPORT_NAMES
    private val heading = Regex(
        """(?m)^--- (${logNames.joinToString("|") { Regex.escape(it) }}) ---\r?$""",
    )

    fun head(report: String): String {
        val firstHeading = heading.find(report) ?: return ""
        var end = firstHeading.range.first
        var lineStart = firstHeading.range.last + 2
        while (
            report.startsWith("Log file ", lineStart) ||
            report.startsWith("Log identity:", lineStart) ||
            report.startsWith("CoPlay log started ", lineStart)
        ) {
            val newline = report.indexOf('\n', lineStart)
            end = if (newline == -1) report.length else newline + 1
            lineStart = end
        }

        if (end <= HEAD_MAX_CHARS) return report.substring(0, end)
        val lastCompleteLine = report.lastIndexOf('\n', HEAD_MAX_CHARS - 1)
        if (lastCompleteLine >= 0) return report.substring(0, lastCompleteLine + 1)
        end = HEAD_MAX_CHARS
        if (report[end - 1].isHighSurrogate() && report[end].isLowSurrogate()) end--
        return report.substring(0, end)
    }

    fun tail(report: String): String {
        if (report.length <= VIEW_MAX_CHARS) return report

        val currentName = logNames.first()
        val archive = heading.findAll(report)
            .dropWhile { it.groupValues[1] != currentName }
            .firstOrNull { it.groupValues[1] != currentName }
        val visible = if (archive == null) {
            report
        } else {
            var end = archive.range.first
            if (end > 0 && report[end - 1] == '\n') end--
            if (end > 0 && report[end - 1] == '\r') end--
            report.substring(0, end)
        }

        var result = visible
        if (visible.length > VIEW_MAX_CHARS) {
            val prefix = head(visible)
            var start = visible.length - VIEW_MAX_CHARS
            if (start > prefix.length) {
                val nextLine = visible.indexOf('\n', start - 1) + 1
                if (nextLine in start..(visible.length - VIEW_MAX_CHARS / 2)) start = nextLine
                if (visible[start].isLowSurrogate() && visible[start - 1].isHighSurrogate()) start++
                result = prefix + "…\n" + visible.substring(start)
            }
        }
        if (archive != null) result += "\n…\nHistory retained in the full exported report."
        return result
    }
}
