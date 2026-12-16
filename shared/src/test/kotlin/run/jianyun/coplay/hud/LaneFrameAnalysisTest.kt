package run.jianyun.coplay.hud

import org.junit.Assert.assertEquals
import org.junit.Test

class LaneFrameAnalysisTest {
    private class FakeNative(var result: Int = 1) : LaneFrameAnalysis.Native {
        val calls = mutableListOf<String>()
        var nextHandle = 40L

        override fun create(): Long = (++nextHandle).also { calls += "create:$it" }
        override fun reset(analyzer: Long) { calls += "reset:$analyzer" }
        override fun release(analyzer: Long) { calls += "release:$analyzer" }
        override fun analyze(analyzer: Long, frame: Long, frameAgeNanos: Long): Int {
            calls += "analyze:$analyzer:$frame"
            assert(frameAgeNanos >= 0)
            return result
        }
    }

    @Test fun `a new sampling ticket resets the cache before the next frame`() {
        val native = FakeNative()
        val analysis = LaneFrameAnalysis(native)
        assertEquals(LaneFrameAnalysis.Kind.FULL, analysis.analyze(7, 100, System.nanoTime()))
        native.result = 3
        assertEquals(LaneFrameAnalysis.Kind.REUSED, analysis.analyze(7, 101, System.nanoTime()))
        native.result = 2
        assertEquals(LaneFrameAnalysis.Kind.REGION, analysis.analyze(8, 102, System.nanoTime()))
        assertEquals(
            listOf("create:41", "reset:41", "analyze:41:100", "analyze:41:101", "reset:41", "analyze:41:102"),
            native.calls,
        )
    }

    @Test fun `missing frames are not analyzed and close releases the analyzer once`() {
        val native = FakeNative()
        val analysis = LaneFrameAnalysis(native)
        assertEquals(LaneFrameAnalysis.Kind.NONE, analysis.analyze(1, 0, System.nanoTime()))
        analysis.close()
        assertEquals(emptyList<String>(), native.calls)
        analysis.analyze(1, 5, System.nanoTime() + 1_000_000)
        analysis.close()
        analysis.close()
        analysis.analyze(1, 6, System.nanoTime())
        assertEquals(
            listOf("create:41", "reset:41", "analyze:41:5", "release:41", "create:42", "reset:42", "analyze:42:6"),
            native.calls,
        )
    }

    @Test fun `a frame skipped under the junction pane is reported as skipped`() {
        assertEquals(LaneFrameAnalysis.Kind.SKIPPED, LaneFrameAnalysis(FakeNative(result = 4)).analyze(1, 5, System.nanoTime()))
    }

    @Test fun `unknown result codes are reported as no analysis`() {
        val analysis = LaneFrameAnalysis(FakeNative(result = 9))
        assertEquals(LaneFrameAnalysis.Kind.NONE, analysis.analyze(1, 5, System.nanoTime()))
        assertEquals(LaneFrameAnalysis.Kind.NONE, LaneFrameAnalysis(FakeNative(result = 0)).analyze(1, 5, System.nanoTime()))
    }
}
