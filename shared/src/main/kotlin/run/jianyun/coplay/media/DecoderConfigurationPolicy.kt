package run.jianyun.coplay.media

/** One stream's configure/degradation owner; SDK objects and actual codec calls stay on its worker. */
internal class DecoderConfigurationPolicy(rate: Int, vendorRefused: Boolean) {
    private val owner = NativeVideoPolicy.configurationCreate(rate, vendorRefused)
    private fun value(field: Int): Long = NativeVideoPolicy.configurationQuery(owner, field)
    private fun event(kind: Int, a: Int = 0, flags: Int = 0): Int =
        NativeVideoPolicy.configurationEvent(owner, kind, a, flags)
    val operatingRate: Int get() = value(0).toInt()
    val configuredRate: Int get() = value(1).toInt()
    val configuredVendorLowLatency: Boolean get() = value(5) != 0L
    val vendorLowLatencyRefused: Boolean get() = value(7) != 0L
    var hardwareCreateFailed: Boolean
        get() = value(11) != 0L
        set(value) { event(7, if (value) 1 else 0) }
    val probeIntervalMillis: Long get() = value(12)
    fun begin(rate: Int, software: String?, sdk: Int) {
        val flags = (if (software != null) 1 else 0) or
            (if (software?.let(::isSoftwareDecoderName) == true) 2 else 0)
        NativeVideoPolicy.configurationBegin(owner, rate, flags, sdk)
    }
    fun next(software: String?): DecoderAttempt? {
        val values = NativeVideoPolicy.configurationNext(owner)
        if (values.isEmpty()) return null
        return DecoderAttempt(software.takeIf { values[0] != 0 }, values[1] != 0, values[2])
    }
    fun result(success: Boolean): Int = NativeVideoPolicy.configurationResult(owner, success)
    val successfulRate: Int get() = value(22).toInt()
    fun released() { event(13) }
    fun finish(rate: Int) { event(1, rate) }
    fun declineVendor(): Boolean = event(2) != 0
    fun dropRate(): Int = event(3)
    fun dropsRateAfterFailure(codecFailure: Boolean): Boolean = event(12, flags = if (codecFailure) 1 else 0) != 0
    fun firstFrame() { event(17) }
    fun finishedAttempt() { event(18) }
    fun retryWithoutPrivateParameters(submitted: Boolean): Boolean = event(19, flags = if (submitted) 1 else 0) != 0
    fun noteParameters(vendor: Boolean) { event(8, flags = if (vendor) 1 else 0) }
    fun advanceProbeInterval() { event(9, 1) }
    fun probesHardware(hardware: Boolean, software: Boolean, preferred: Boolean, sameHardware: Boolean): Boolean =
        NativeVideoPolicy.softwareOutcome(owner, hardware, software, preferred, sameHardware) != 0
    fun formatFlags(tuned: Boolean, vendor: Boolean, sdk: Int, advertised: Boolean, nameFlags: Int): Int =
        NativeVideoPolicy.formatFlags(owner, tuned, vendor, sdk, advertised, nameFlags)
}
