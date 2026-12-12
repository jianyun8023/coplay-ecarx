package run.jianyun.coplay

import android.content.Intent
import android.view.ViewGroup
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import run.jianyun.coplay.feature.DiagnosticsReportFormatter

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-w1920dp-h1080dp-land-mdpi")
class DiagnosticReportViewTest {
    private var activity: CoPlayActivity? = null

    @After fun tearDown() { activity?.finish() }

    private fun maxSizeReport(): String = buildString {
        appendLine("CoPlay 1.0 · private beta diagnostic report")
        for (name in SessionLogFile.REPORT_NAMES) {
            appendLine("--- $name ---")
            var bytes = 0L
            var index = 0
            while (bytes < SessionLogFile.MAX_BYTES) {
                val line = "12:00:00.000  $name line=${index++} Video: video stats rx=29.8fps shown=29.8fps maxGap=150ms kbps=4000"
                appendLine(line)
                bytes += line.length + 1
            }
        }
    }

    private fun showReport(report: String): String {
        val screen = Robolectric.buildActivity(
            CoPlayActivity::class.java,
            Intent(RuntimeEnvironment.getApplication(), CoPlayActivity::class.java).putExtra("page", "settings"),
        ).setup().get().also { activity = it }
        screen.showDiagnosticReport(report)
        awaitSettingsWork { ShadowAlertDialog.getLatestAlertDialog()?.isShowing == true }
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        val views = generateSequence(listOf(dialog.window!!.decorView)) { level ->
            level.flatMap { v -> if (v is ViewGroup) (0 until v.childCount).map { v.getChildAt(it) } else emptyList() }
                .takeIf { it.isNotEmpty() }
        }.flatten()
        val reportView = views.filterIsInstance<TextView>().single { it.isTextSelectable }
        return reportView.text.toString()
    }

    @Test fun viewShowsOnlyTheNewestPartOfALargeReport() {
        val report = maxSizeReport()
        val shown = showReport(report)
        assertEquals(tail(report), shown)
        assertTrue(shown.contains("\n…\n"))
        val body = shown.substringAfter("\n…\n").substringBeforeLast("\n…\n")
        val current = report.substringBefore("\n--- previous.log ---")
        assertEquals('\n', current[current.length - body.length - 1])
        assertTrue(current.endsWith(body))
        assertTrue("view holds ${shown.length} of ${report.length} chars", shown.length <= 250_000)
        assertTrue(body.length >= 1_000)
        assertTrue(!shown.contains("previous-7.log line="))
        assertTrue(shown.endsWith("History retained in the full exported report."))
    }

    @Test fun smallReportIsShownInFull() {
        val report = "CoPlay 1.0\n--- coplay.log ---\n12:00:00.000  CarPlay connected\n"
        assertEquals(report, showReport(report))
    }

    @Test fun smallReportKeepsItsHistoryAndLargeHistoryCannotHideTheCurrentRun() {
        val current = "CoPlay 1.0\n--- coplay.log ---\n12:00:00.000  current session connected\n"
        val small = current + "--- previous.log ---\n11:00:00.000  old failure\n"
        assertEquals(small, tail(small))
        val large = current + "--- previous-2.log ---\n" + "11:00:00.000  old failure\n".repeat(20_000)
        val shown = tail(large)
        assertTrue(shown.startsWith(current.trimEnd()))
        assertTrue(!shown.contains("old failure"))
    }

    @Test fun trimmedCurrentLogKeepsItsVersionAndCaptureIdentityVisible() {
        val identity = "CoPlay log started yesterday pid=7042 version=0.2-v151 revision=c16beb57 logId=123\n"
        val head = "CoPlay 0.2-v152\n--- coplay.log ---\nLog file scope=current bytesAtReadStart=524288\n" + identity
        val report = head + "12:00:00.000  current stream evidence\n".repeat(20_000) +
            "--- previous.log ---\nold failure\n"
        val shown = tail(report)
        assertTrue(shown.startsWith(head + "…\n"))
        assertTrue(shown.contains("current stream evidence"))
        assertTrue(!shown.contains("old failure"))
    }

    private val max = 200_000

    private fun tail(report: String): String = DiagnosticsReportFormatter.tail(report)

    @Test fun tailHonorsTheLimitAndHandlesLineBreaksAtTheCut() {
        val exact = "a".repeat(max)
        assertEquals("exact limit", exact, tail(exact))
        assertEquals("one over", "…\n" + exact, tail("x" + exact))
        assertEquals("newline before cut", "…\n" + exact, tail("x\n" + exact))
        val shorter = exact.drop(1)
        assertEquals("newline at cut", "…\n" + shorter, tail("x\n" + shorter))
        assertEquals("trailing newline", "…\n" + shorter + "\n", tail(exact + "\n"))
        assertEquals("surrogate pair at cut", "…\n" + shorter, tail("😀" + shorter))
    }

    @Test fun crlfReportStartsOnALineBoundary() {
        val report = "12:00:00.000  line\r\n".repeat(30_000)
        val body = tail(report).removePrefix("…\n")
        assertTrue(report.endsWith(body))
        assertTrue(body.startsWith("12:00:00.000"))
        assertTrue(body.length <= max)
        assertEquals('\n', report[report.length - body.length - 1])
    }

    private fun headLines(count: Int) = (1 until count + 1).joinToString("") { "header line $it\n" }

    @Test fun theHeaderAboveTheFirstLogIsKeptWhenTheMiddleIsCut() {
        val header = headLines(100)
        val firstLogLine = "12:00:00.000  first log line\n"
        val report = header + "--- previous-7.log ---\n" + firstLogLine + "12:00:01.000  filler\n".repeat(30_000)
        val shown = tail(report)
        assertTrue(shown.startsWith(header + "…\n"))
        assertTrue(!shown.contains(firstLogLine))
        assertTrue(shown.endsWith(report.takeLast(1_000)))
        assertTrue(shown.length <= max + 20_000 + 2)
    }

    @Test fun aHeaderOverTheCapIsCutAtALineBoundary() {
        val report = headLines(5_000) + "--- coplay.log ---\n" + "12:00:01.000  filler\n".repeat(30_000)
        val shown = tail(report)
        val head = shown.substringBefore("…\n")
        assertTrue("head is ${head.length} chars", head.length in 19_000..20_000)
        assertTrue(head.endsWith("\n"))
        assertTrue(report.startsWith(head))
    }

    @Test fun aLargeReportWithoutAMarkerKeepsOnlyTheTail() {
        val report = headLines(100) + "12:00:01.000  filler\n".repeat(30_000)
        assertTrue(tail(report).startsWith("…\n"))
    }

    @Test fun aHeaderThatTheTailAlreadyReachesIsNotRepeated() {
        val report = headLines(1_000) + "--- coplay.log ---\n" + "12:00:01.000  filler\n".repeat(9_000)
        assertEquals(report, tail(report))
    }

    @Test fun aSurrogatePairAtTheHeaderCapIsNotSplit() {
        val report = "x".repeat(19_999) + "\uD83D\uDE00" + "\n--- coplay.log ---\n" + "12:00:01.000  filler\n".repeat(30_000)
        val head = tail(report).substringBefore("…\n")
        assertTrue("head ends in a lone high surrogate", head.isEmpty() || !Character.isHighSurrogate(head.last()))
    }
}
