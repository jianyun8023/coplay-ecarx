package run.jianyun.coplay.network

import run.jianyun.coplay.orchestration.ConnectionFailureCause
import run.jianyun.coplay.orchestration.ConnectionFailureException

/** A Wi-Fi Direct band choice: the car picks the channel, but only inside [frequenciesMHz]. */
enum class WifiP2pBand(val label: String, val frequenciesMHz: IntRange) {
    TWO_GHZ("2.4 GHz", 2412..2484),
    FIVE_GHZ("5 GHz", 5150..5895);

    fun contains(frequencyMHz: Int?): Boolean = frequencyMHz != null && frequencyMHz in frequenciesMHz
}

object WifiP2pChannels {
    const val AUTO = 0
    const val AUTO_5_GHZ = -5
    const val AUTO_2_4_GHZ = -2
    val bandChoices: List<Int> = listOf(AUTO_5_GHZ, AUTO_2_4_GHZ)
    val channels: List<Int> = listOf(36, 40, 44, 48, 149, 153, 157, 161, 165) + (1..11)

    fun isValid(channel: Int): Boolean = NativeP2pStartup.validChannel(channel)

    fun band(channel: Int): WifiP2pBand? = when (channel) {
        AUTO_5_GHZ -> WifiP2pBand.FIVE_GHZ
        AUTO_2_4_GHZ -> WifiP2pBand.TWO_GHZ
        else -> null
    }

    fun frequencyMhz(channel: Int): Int? {
        require(isValid(channel)) { "Unsupported Wi-Fi Direct channel: $channel" }
        return NativeP2pStartup.frequency(channel).takeIf { it != 0 }
    }

    fun describe(channel: Int): String = when {
        channel == AUTO -> "auto"
        band(channel) != null -> "auto-${requireNotNull(band(channel)).label.replace(" ", "")}"
        else -> channel.toString()
    }
}

internal class P2pChannelUnavailableException(channel: Int, details: String, cause: Throwable? = null) :
    ConnectionFailureException(
        ConnectionFailureCause.WIFI_DIRECT_CHANNEL_UNAVAILABLE,
        WifiP2pChannels.band(channel)?.let { "Wi-Fi Direct could not use the ${it.label} band. Choose Auto or another channel. $details" }
            ?: "Wi-Fi Direct could not use channel $channel. Choose Auto or another channel. $details",
        cause,
    )
