package run.jianyun.coplay.transport

import run.jianyun.coplay.airplay.NativeMedia
import java.util.Locale

enum class VehicleGear(val letter: Char) { PARK('P'), REVERSE('R'), NEUTRAL('N'), DRIVE('D') }

data class VehicleSpeedSample(val elapsedMillis: Long, val metersPerSecond: Double)

data class VehicleSpeedReading(val gear: VehicleGear, val samples: List<VehicleSpeedSample>)

interface VehicleSpeedSource {
    fun start()

    fun stop()

    fun drain(): VehicleSpeedReading?

    fun status(): String? = null
}

object PascdEncoder {
    init { NativeMedia.requireAvailable() }
    fun encode(reading: VehicleSpeedReading): String? {
        val samples = reading.samples.takeIf { it.isNotEmpty() } ?: return null
        val start = samples.first().elapsedMillis
        val parts = Array(samples.size * 2 + 1) { "" }
        parts[0] = format("%.3f", start / 1000.0)
        samples.forEachIndexed { index, sample ->
            parts[index * 2 + 1] = format("%.2f", (sample.elapsedMillis - start) / 1000.0)
            parts[index * 2 + 2] = format("%.3f", sample.metersPerSecond.coerceAtLeast(0.0))
        }
        return NativeVehicleSpeed.pascdEncode(reading.gear.ordinal, parts)
    }

    private fun format(format: String, vararg arguments: Any): String = String.format(Locale.US, format, *arguments)
}

internal object NativeVehicleSpeed {
    init { NativeMedia.requireAvailable() }
    @JvmStatic external fun pascdEncode(gear: Int, formattedParts: Array<String>): String?
    @JvmStatic external fun speedGear(state: LongArray, gear: Int): LongArray
    @JvmStatic external fun speedSample(state: LongArray, elapsedMillis: Long, metersPerSecond: Double): LongArray
    @JvmStatic external fun speedSnapshot(state: LongArray): DoubleArray
}

class VehicleSpeedLocationProvider(
    private val position: Iap2LocationProvider,
    private val speed: VehicleSpeedSource,
    private val log: (String) -> Unit = {},
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) : Iap2LocationProvider {
    @Volatile private var speedRequested = false
    private var windowStart = -1L
    private var updates = 0
    private var withFix = 0
    private var withSpeed = 0
    private var speedSamples = 0
    private var lastKmh: Double? = null

    override fun onRequested(components: Set<Int>) {
        speedRequested = Iap2LocationMessages.VEHICLE_SPEED_DATA in components
        position.onRequested(components)
    }

    override fun start(): Boolean {
        val started = position.start()
        if (speedRequested) speed.start() else speed.stop()
        return started || speedRequested
    }

    override fun stop() {
        speed.stop()
        position.stop()
    }

    override fun latestNmea(): String? {
        val fix = position.latestNmea()
        val reading = if (speedRequested) speed.drain() else null
        val pascd = reading?.let(PascdEncoder::encode)
        record(fix != null, reading)
        return if (fix == null) pascd else fix + pascd.orEmpty()
    }

    private fun record(hasFix: Boolean, reading: VehicleSpeedReading?) {
        val now = nowMillis()
        if (windowStart < 0) windowStart = now
        updates++
        if (hasFix) withFix++
        if (!reading?.samples.isNullOrEmpty()) {
            withSpeed++
            speedSamples += reading!!.samples.size
            lastKmh = reading.samples.last().metersPerSecond * 3.6
        }
        if (now - windowStart < SUMMARY_MILLIS) return
        val reads = if (speedRequested && withSpeed == 0) speed.status()?.let { " wheelSpeedReads=[$it]" }.orEmpty() else ""
        log("Location: last ${(now - windowStart) / 1000} s updates=$updates withPosition=$withFix " +
            "withWheelSpeed=$withSpeed wheelSpeedSamples=$speedSamples " +
            "lastWheelSpeed=${lastKmh?.let { String.format(Locale.US, "%.1f", it) + " km/h" } ?: "none"} " +
            "speedRequested=$speedRequested$reads")
        windowStart = now
        updates = 0
        withFix = 0
        withSpeed = 0
        speedSamples = 0
    }

    internal companion object {
        const val SUMMARY_MILLIS = 60_000L
    }
}
