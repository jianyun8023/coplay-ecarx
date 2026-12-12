package run.jianyun.coplay.update

import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateNotesTest {
    @Test
    fun markdownBecomesPlainTextWithoutChangingLiteralPunctuation() {
        val examples = listOf(
            "### 主要变化\n## 安装与使用提醒 ##" to "主要变化\n安装与使用提醒",
            "#143 fixed" to "#143 fixed",
            "- one\n  * nested\n+ three" to "• one\n  • nested\n• three",
            "**应用内更新**：下载 `CoPlay-release.apk`，见[车主使用说明](https://github.com/x/y/blob/v143/docs/USER-GUIDE.zh-CN.md)。" to
                "应用内更新：下载 CoPlay-release.apk，见车主使用说明。",
            "__a__ *b* ![c](https://x/c.png)" to "a b c",
            "2 * 3 = 6, a_b_c, 5*" to "2 * 3 = 6, a_b_c, 5*",
            "a\r\n\r\n\r\n\r\nb\r\n" to "a\n\nb",
        )
        for ((source, expected) in examples) assertEquals(source, expected, UpdateNotes.plain(source))
    }

    @Test
    fun matchesTheScriptThatWritesUpdateJson() {
        val body = checkNotNull(javaClass.getResource("/update/release-v143.md")).readText()
        val script = checkNotNull(javaClass.getResource("/update/release-v143.txt")).readText()
        assertEquals(script, UpdateNotes.plain(body))
        assertEquals("Converting plain text again changes nothing", script, UpdateNotes.plain(script))
    }
}
