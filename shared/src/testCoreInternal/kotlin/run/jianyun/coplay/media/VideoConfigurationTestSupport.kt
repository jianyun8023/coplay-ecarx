package run.jianyun.coplay.media

internal fun videoDecoderAttempts(
    operatingRate: Int,
    softwareDecoder: String?,
): List<DecoderAttempt> {
    val policy = DecoderConfigurationPolicy(operatingRate, vendorRefused = false)
    policy.begin(operatingRate, softwareDecoder, 29)
    val attempts = mutableListOf<DecoderAttempt>()
    while (true) {
        val attempt = policy.next(softwareDecoder) ?: break
        attempts += attempt
        policy.result(false)
    }
    return attempts
}

internal fun nextOperatingRate(requested: Int, used: DecoderAttempt?): Int {
    val policy = DecoderConfigurationPolicy(requested, vendorRefused = false)
    policy.begin(requested, null, 29)
    while (true) {
        val attempt = policy.next(null) ?: break
        val result = policy.result(attempt == used)
        if (attempt == used) return if (result and 1 != 0) 0 else requested
    }
    return requested
}
