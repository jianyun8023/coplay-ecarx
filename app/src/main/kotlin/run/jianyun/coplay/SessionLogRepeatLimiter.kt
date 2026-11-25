package run.jianyun.coplay

internal class SessionLogRepeatLimiter(
    private val now: () -> Long,
    private val summaryIntervalMillis: Long = SUMMARY_INTERVAL_MILLIS,
) {
    private class Rule(val label: String, val prefix: String, val changesOnly: Boolean = false, val key: (String) -> String)

    private val written = HashSet<String>()
    private val lastWritten = HashMap<String, String>()
    private val suppressed = LinkedHashMap<String, Int>()
    private var lastSummaryAt = now()
    private var focusLostSinceGain = false

    @Synchronized
    fun filter(message: String): List<String> {
        if (message.startsWith(FOCUS_CHANGE) && !message.startsWith(FOCUS_GAIN)) focusLostSinceGain = true
        if (message.startsWith(FOCUS_GAIN) && focusLostSinceGain) {
            focusLostSinceGain = false
            return listOf(message)
        }
        val rule = if (RAW_IAP.matches(message)) IAP_RULE else
            RULES.firstOrNull { message.startsWith(it.prefix) } ?: return listOf(message)
        val key = rule.key(message)
        val fresh = if (rule.changesOnly) lastWritten.put(rule.label + "|" + STREAM_TYPE.find(message)?.value, key) != key
            else written.add(rule.label + "|" + key)
        if (fresh) return listOf(message)
        if (message.startsWith("Audio: feedback ") && message.contains(" overrun=true")) return listOf(message)
        suppressed[rule.label] = (suppressed[rule.label] ?: 0) + 1
        val summary = if (now() - lastSummaryAt >= summaryIntervalMillis) summaryLine() else null
        return listOfNotNull(summary)
    }

    @Synchronized
    fun newSession(): String? {
        written.clear()
        lastWritten.clear()
        focusLostSinceGain = false
        return summaryLine()
    }

    @Synchronized
    fun flush(): String? = summaryLine()

    private fun summaryLine(): String? {
        lastSummaryAt = now()
        if (suppressed.isEmpty()) return null
        val line = "Log repeats not written (same as earlier in this session): " +
            suppressed.entries.joinToString(", ") { "${it.key}×${it.value}" }
        suppressed.clear()
        return line
    }

    internal companion object {
        const val SUMMARY_INTERVAL_MILLIS = 10 * 60_000L

        private val PER_STREAM_IDS = Regex("(dataPort|controlPort|streamConnectionID|streamID|id)=\\d+")
        private fun withoutIds(line: String) = line.replace(PER_STREAM_IDS, "$1=#")

        private val MEASURED_HZ = Regex("measuredHz=(\\d+)")
        private fun rtpClockKey(line: String) = MEASURED_HZ.replace(line) {
            "measuredHz~" + Math.round(it.groupValues[1].toDouble() / 100.0) * 100
        }

        private val FEEDBACK_VOLATILE = Regex("(id|reported|received|maxAheadMs|overrunSamples|overrunObservedSpanMs|sinceNewestRxMs)=-?\\d+")
        private val AHEAD = Regex("aheadMs=(-?\\d+)")
        private fun feedbackKey(line: String) = AHEAD.replace(FEEDBACK_VOLATILE.replace(line, "$1=#")) {
            "aheadMs~" + Math.floorDiv(it.groupValues[1].toInt(), 50) * 50
        }

        private val RULES = listOf(
            Rule("SETUP keys=[streams]", "airplay SETUP keys=[streams]") { it },
            Rule("SETUP response", "airplay SETUP response streams=") { withoutIds(it) },
            Rule("audio stream accepted", "airplay audio stream type=") { withoutIds(it) },
            Rule("UDP receive buffer", "Audio UDP receive buffer ") { it },
            Rule("Audio starting", "Audio: starting ") { it },
            Rule("Audio ready", "Audio: ready ") { it },
            Rule("Audio decoded format", "Audio: decoded format ") { it },
            Rule("rtp clock", "Audio: rtp clock ", changesOnly = true) { rtpClockKey(it) },
            Rule("feedback", "Audio: feedback ", changesOnly = true) { feedbackKey(it) },
            Rule("prompt focus requested", "Audio: navigation prompt focus requested ", changesOnly = true) {
                it.replace(TRIGGER, "")
            },
            Rule("focus regained", FOCUS_GAIN) { it },
        )
        private val STREAM_TYPE = Regex("\\btype=\\d+")
        private val RAW_IAP = Regex("(?:iAP tunnel )?iap2 rx=0x[0-9a-fA-F]{4}")
        private val IAP_RULE = Rule("iAP receive notices", "") { it }
        private val TRIGGER = Regex("trigger=\\S+ ")
        private const val FOCUS_CHANGE = "Audio: focus change="
        private const val FOCUS_GAIN = "Audio: focus change=1 "
    }
}
