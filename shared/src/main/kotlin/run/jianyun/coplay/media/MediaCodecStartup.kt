package run.jianyun.coplay.media

internal object MediaCodecStartup {
    fun <T> create(
        create: () -> T,
        configure: (T) -> Unit,
        start: (T) -> Unit,
        release: (T) -> Unit,
    ): T {
        val candidate = create()
        try {
            configure(candidate)
            start(candidate)
            return candidate
        } catch (failure: Throwable) {
            runCatching { release(candidate) }
            throw failure
        }
    }
}
