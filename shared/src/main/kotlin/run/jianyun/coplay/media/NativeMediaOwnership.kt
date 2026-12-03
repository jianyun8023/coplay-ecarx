package run.jianyun.coplay.media

import run.jianyun.coplay.airplay.NativeMedia

data class OwnershipFacts(val schedulerSuspended: Boolean, val nowMillis: Long)

enum class OwnershipTimer(internal val code: Int) {
    PAUSE_TIMEOUT(1), SUSTAIN_CHECK(2), SETTLE_CHECK(3);
    internal companion object { fun of(code: Long) = entries.single { it.code.toLong() == code } }
}

data class OwnershipSchedule(val timer: OwnershipTimer, val delayMillis: Long, val generation: Long)

data class OwnershipEffects(
    val sendPause: Boolean = false,
    val sendPlay: Boolean = false,
    val schedule: OwnershipSchedule? = null,
    val resumeOutput: Boolean = false,
    val reclaim: Boolean = false,
    val yieldSource: Boolean = false,
    val presenceChanged: Boolean = false,
    val suspendOutput: Boolean = false,
    val sessionReset: Boolean = false,
) {
    internal companion object {
        fun decode(out: LongArray): OwnershipEffects {
            val mask = out[0]
            fun has(bit: Long) = mask and bit != 0L
            return OwnershipEffects(
                sendPause = has(1),
                sendPlay = has(2),
                schedule = if (has(4)) OwnershipSchedule(OwnershipTimer.of(out[1]), out[2], out[3]) else null,
                resumeOutput = has(8),
                reclaim = has(16),
                yieldSource = has(32),
                presenceChanged = has(64),
                suspendOutput = has(128),
                sessionReset = has(256),
            )
        }
    }
}

sealed class MediaKeyInput(internal val code: Int, internal val button: Int = 0, internal val headUnitHandles: Boolean = false) {
    data object HeadUnitPlay : MediaKeyInput(0)
    data object HeadUnitPause : MediaKeyInput(1)
    data object HeadUnitSkip : MediaKeyInput(2)
    data object HeadUnitSourceSelect : MediaKeyInput(3)
    class VehicleKey(index: Int, headUnitHandles: Boolean) : MediaKeyInput(4, index, headUnitHandles)
    class ReceiverUi(index: Int) : MediaKeyInput(5, index)
    data object SystemPause : MediaKeyInput(6)
}

data class MediaKeyFacts(
    val headUnitKeys: Boolean,
    val headUnitRegistered: Boolean,
    val schedulerSuspended: Boolean,
    val foreignMusic: Boolean,
)

enum class MediaKeyRoute(internal val code: Int) {
    FORWARD(0), DROP(1), SELECT(2), RESUME_THEN_PLAY(3);
    internal companion object { fun of(code: Int) = entries.single { it.code == code } }
}

class MediaPresence {
    internal val token = LongArray(1)
    val displaced: Boolean get() = NativeMediaOwnership.displaced(token)
    fun userExit(): Boolean = NativeMediaOwnership.userExit(token)
}

class OwnershipView private constructor(internal val ownership: LongArray?, internal val presence: LongArray) {
    val held: Boolean get() = NativeMediaOwnership.held(ownership, presence)

    companion object {
        fun capture(ownership: MediaOwnership?, presence: MediaPresence) =
            OwnershipView(ownership?.token?.copyOf(), presence.token.copyOf())
    }
}

class MediaOwnership private constructor() {
    internal val token = LongArray(11)

    fun focusLost(presence: MediaPresence, facts: OwnershipFacts) = event(presence, EVENT_FOCUS_LOST, 0, 0L, facts)
    fun mediaStreamStarted(presence: MediaPresence, facts: OwnershipFacts) = event(presence, EVENT_STREAM_STARTED, 0, 0L, facts)
    fun mediaStreamEnded(presence: MediaPresence, facts: OwnershipFacts) = event(presence, EVENT_STREAM_ENDED, 0, 0L, facts)
    fun timer(presence: MediaPresence, timer: OwnershipTimer, generation: Long, facts: OwnershipFacts) =
        event(presence, EVENT_TIMER, timer.code, generation, facts)
    fun userResume(presence: MediaPresence, facts: OwnershipFacts) = event(presence, EVENT_USER_RESUME, 0, 0L, facts)

    fun nowPlaying(presence: MediaPresence, playing: Boolean, elapsedMillis: Long?, title: String?, album: String?,
        artist: String?, facts: OwnershipFacts): OwnershipEffects = effects { out ->
        NativeMediaOwnership.nowPlaying(token, presence.token, playing, elapsedMillis?.takeIf { it >= 0 } ?: -1L,
            title, album, artist, facts.schedulerSuspended, facts.nowMillis, out)
    }

    private fun event(presence: MediaPresence, code: Int, timer: Int, generation: Long, facts: OwnershipFacts) = effects { out ->
        NativeMediaOwnership.event(token, presence.token, code, timer, generation, facts.schedulerSuspended, facts.nowMillis, out)
    }

    companion object {
        private const val EVENT_FOCUS_LOST = 1
        private const val EVENT_STREAM_STARTED = 2
        private const val EVENT_STREAM_ENDED = 3
        private const val EVENT_TIMER = 4
        private const val EVENT_USER_RESUME = 5

        private inline fun effects(call: (LongArray) -> Unit): OwnershipEffects =
            OwnershipEffects.decode(LongArray(4).also(call))

        fun start(presence: MediaPresence, facts: OwnershipFacts): Pair<MediaOwnership, OwnershipEffects> {
            val ownership = MediaOwnership()
            return ownership to effects { out ->
                NativeMediaOwnership.start(ownership.token, presence.token, facts.schedulerSuspended, facts.nowMillis, out)
            }
        }

        fun end(presence: MediaPresence): OwnershipEffects = effects { out -> NativeMediaOwnership.end(presence.token, out) }

        fun outputAttached(presence: MediaPresence): OwnershipEffects =
            effects { out -> NativeMediaOwnership.outputAttached(presence.token, out) }

        fun route(view: OwnershipView, input: MediaKeyInput, facts: MediaKeyFacts): MediaKeyRoute =
            MediaKeyRoute.of(NativeMediaOwnership.route(view.ownership, view.presence, input.code, input.button,
                input.headUnitHandles, facts.headUnitKeys, facts.headUnitRegistered, facts.schedulerSuspended,
                facts.foreignMusic))
    }
}

internal object NativeMediaOwnership {
    init { NativeMedia.requireAvailable() }

    @JvmStatic external fun start(ownership: LongArray, presence: LongArray, schedulerSuspended: Boolean, nowMs: Long, effects: LongArray)
    @JvmStatic external fun end(presence: LongArray, effects: LongArray)
    @JvmStatic external fun outputAttached(presence: LongArray, effects: LongArray)
    @JvmStatic external fun event(ownership: LongArray, presence: LongArray, event: Int, timer: Int, generation: Long,
        schedulerSuspended: Boolean, nowMs: Long, effects: LongArray)
    @JvmStatic external fun nowPlaying(ownership: LongArray, presence: LongArray, playing: Boolean, elapsedMs: Long,
        title: String?, album: String?, artist: String?, schedulerSuspended: Boolean, nowMs: Long, effects: LongArray)
    @JvmStatic external fun held(ownership: LongArray?, presence: LongArray): Boolean
    @JvmStatic external fun displaced(presence: LongArray): Boolean
    @JvmStatic external fun userExit(presence: LongArray): Boolean
    @JvmStatic external fun route(ownership: LongArray?, presence: LongArray, input: Int, button: Int, headUnitHandles: Boolean,
        headUnitMode: Boolean, headUnitRegistered: Boolean, schedulerSuspended: Boolean, foreignMusic: Boolean): Int
}
