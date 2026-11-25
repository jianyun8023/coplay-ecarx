package run.jianyun.coplay.transport

import run.jianyun.coplay.airplay.NativeMedia

internal object NativeIap2ReportSubscription {
    init { NativeMedia.requireAvailable() }
    @JvmStatic external fun create(vehicleStatus: Boolean): LongArray
    @JvmStatic external fun start(state: LongArray, active: Boolean)
    @JvmStatic external fun stop(state: LongArray)
    @JvmStatic external fun active(state: LongArray): Boolean
    @JvmStatic external fun due(state: LongArray, nowNanos: Long): Boolean
    @JvmStatic external fun timeout(state: LongArray, remainingMillis: Long, nowNanos: Long): Long
    @JvmStatic external fun mark(state: LongArray, nowNanos: Long)
    @JvmStatic external fun firstSent(state: LongArray): Boolean
}

internal object NativeNmeaLocation {
    init { NativeMedia.requireAvailable() }
    @JvmStatic external fun prepare(latitude: Double, longitude: Double, altitude: Double,
        bearing: Double, speed: Double, accuracy: Double, presence: Int): DoubleArray
    @JvmStatic external fun frame(formattedParts: Array<String>, flags: Int): String
}
