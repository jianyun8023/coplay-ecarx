package run.jianyun.coplay.airplay

data class AirPlayInsets(
    val top: Int = 0,
    val bottom: Int = 0,
    val left: Int = 0,
    val right: Int = 0,
)

data class AirPlayDisplayConfig(
    val widthPixels: Int,
    val heightPixels: Int,
    val widthPhysicalMm: Int? = null,
    val heightPhysicalMm: Int? = null,
    val fps: Int = 60,
    val primaryInputDevice: Int = 1,
    val viewArea: AirPlayInsets? = null,
    val safeArea: AirPlayInsets? = null,
    val safeAreaDrawOutside: Boolean? = null,
    val initialUrl: String? = null,
    val features: Int? = null,
    val viewAreas: List<AirPlayViewArea>? = null,
    val initialViewArea: Int = 0,
    val mainDisplayCornerMasks: Boolean? = null,
    val useIphoneCornerMask: Boolean = false,
    val mainDisplayDisableSafeArea: Boolean = (mainDisplayCornerMasks == true),
)

data class AirPlayViewArea(
    val width: Int,
    val height: Int,
    val originX: Int = 0,
    val originY: Int = 0,
    val dockEdge: Int? = null,
)

data class AirPlayIcon(
    val widthPixels: Int,
    val heightPixels: Int,
    val data: ByteArray,
)

data class AirPlayConfig(
    val deviceName: String,
    val deviceId: String,
    val btMac: String,
    val sourceVersion: String,
    val main: AirPlayDisplayConfig,
    val cluster: AirPlayDisplayConfig? = null,
    val rightHandDrive: Boolean = false,
    val port: Int = 7000,
    val entertainmentSampleRate: Int = 48000,
    val hevc: Boolean = false,
    val disableAudioOutput: Boolean = false,
    val microphone: Boolean = false,
    val microphoneOpus: Boolean = true,
    val manufacturer: String = "Lynk&Co",
    val model: String = "Lynk&Co",
    val oemLabel: String = "Lynk&Co",
    val icons: List<AirPlayIcon> = emptyList(),
    val videoInCar: Boolean = false,
    val mainBufferedAudio: Boolean = false,
    val speechWithout8And16Khz: Boolean = false,
    val callAtCallRate: Boolean = false,
)

internal val AirPlayConfig.bufferedAudioOutputEnabled: Boolean
    get() = NativeAirPlayProtocol.bufferedEnabled(mainBufferedAudio, disableAudioOutput)
