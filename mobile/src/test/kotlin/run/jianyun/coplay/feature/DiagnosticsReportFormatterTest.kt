// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay.feature

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import run.jianyun.coplay.SessionLogFile

class DiagnosticsReportFormatterTest {
    private val currentLogMarker = "--- ${SessionLogFile.REPORT_NAMES.first()} ---"

    @Test fun shortReportPassesThroughUnchanged() {
        val report = "CoPlay diagnostics\n$currentLogMarker\nhello"
        assertEquals(report, DiagnosticsReportFormatter.tail(report))
    }

    @Test fun headStopsAtFirstLogMarker() {
        val report = "Header: version 1.0\nDevice: dcy11\n$currentLogMarker\nlog body"
        assertEquals("Header: version 1.0\nDevice: dcy11\n", DiagnosticsReportFormatter.head(report))
    }

    @Test fun tailTrimsOversizeReportKeepingEllipsis() {
        val report = currentLogMarker + "\n" + "A".repeat(DiagnosticsReportFormatter.VIEW_MAX_CHARS + 5_000)
        val trimmed = DiagnosticsReportFormatter.tail(report)
        assertTrue("trimmed should be shorter than original", trimmed.length < report.length)
        assertTrue("trimmed should mark the elision", trimmed.contains("…"))
        assertTrue(
            "trimmed should stay within head+view budget",
            trimmed.length <= DiagnosticsReportFormatter.HEAD_MAX_CHARS + DiagnosticsReportFormatter.VIEW_MAX_CHARS + 64,
        )
    }

    @Test fun headWithNoLogMarkerIsEmpty() {
        assertEquals("", DiagnosticsReportFormatter.head("no markers here"))
    }
}
