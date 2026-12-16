package run.jianyun.coplay.hud

internal class LaneFrameAnalysis(private val native: Native = Native.Jni) {
    interface Native {
        fun create(): Long
        fun reset(analyzer: Long)
        fun release(analyzer: Long)
        fun analyze(analyzer: Long, frame: Long, frameAgeNanos: Long): Int

        object Jni : Native {
            override fun create() = NativeHudPublication.createLaneAnalyzer()
            override fun reset(analyzer: Long) = NativeHudPublication.resetLaneAnalyzer(analyzer)
            override fun release(analyzer: Long) = NativeHudPublication.releaseLaneAnalyzer(analyzer)
            override fun analyze(analyzer: Long, frame: Long, frameAgeNanos: Long) =
                NativeHudPublication.analyzeLaneFrame(analyzer, frame, frameAgeNanos)
        }
    }

    enum class Kind { NONE, FULL, REGION, REUSED, SKIPPED }

    private var analyzer = 0L
    private var ticket: Long? = null

    fun analyze(ticket: Long, frame: Long, capturedAtNanos: Long): Kind {
        if (frame == 0L) return Kind.NONE
        if (analyzer == 0L) analyzer = native.create()
        if (this.ticket != ticket) {
            native.reset(analyzer)
            this.ticket = ticket
        }
        val code = native.analyze(analyzer, frame, (System.nanoTime() - capturedAtNanos).coerceAtLeast(0))
        return Kind.entries.getOrElse(code) { Kind.NONE }
    }

    fun close() {
        if (analyzer != 0L) native.release(analyzer)
        analyzer = 0L
        ticket = null
    }
}
