package run.jianyun.coplay.testcore

import org.robolectric.annotation.internal.DoNotInstrument
import org.robolectric.internal.ClassTracker
import org.robolectric.internal.ShadowProvider
import java.util.AbstractMap

/** Registered only in unit-test resources; no shadow or Robolectric code enters Android APKs. */
@DoNotInstrument
class CoreShadowProvider : ShadowProvider {
    // Instrument only JNI facades; application clocks and providers must retain normal behavior.
    override fun getProvidedPackageNames(): Array<String> = bindings.map { it.first }.toTypedArray()

    override fun getShadows(): Collection<Map.Entry<String, String>> = bindings.map {
        AbstractMap.SimpleImmutableEntry(it.first, it.second)
    }

    override fun reset(classes: ClassTracker) {
        // Facades own close(). Process-lifetime owners must survive a reused Android sandbox.
    }

    private val bindings = listOf(
        "run.jianyun.coplay.airplay.NativeAirPlayProtocol" to "run.jianyun.coplay.testcore.ShadowNativeAirPlayProtocol",
        "run.jianyun.coplay.airplay.NativeClusterContent" to "run.jianyun.coplay.testcore.ShadowNativeClusterContent",
        "run.jianyun.coplay.orchestration.NativeControllerDashboard" to "run.jianyun.coplay.testcore.ShadowNativeControllerDashboard",
        "run.jianyun.coplay.airplay.NativeDataStream" to "run.jianyun.coplay.testcore.ShadowNativeDataStream",
        "run.jianyun.coplay.transport.NativeNcm" to "run.jianyun.coplay.testcore.ShadowNativeNcm",
        "run.jianyun.coplay.airplay.NativeMfiSap" to "run.jianyun.coplay.testcore.ShadowNativeMfiSap",
        "run.jianyun.coplay.airplay.NativeIapStreamQueue" to "run.jianyun.coplay.testcore.ShadowNativeIapStreamQueue",
        "run.jianyun.coplay.media.NativeAac" to "run.jianyun.coplay.testcore.ShadowNativeAac",
        "run.jianyun.coplay.media.NativeVideoTiming" to "run.jianyun.coplay.testcore.ShadowNativeVideoTiming",
        "run.jianyun.coplay.media.NativeVideoFlow" to "run.jianyun.coplay.testcore.ShadowNativeVideoFlow",
        "run.jianyun.coplay.airplay.AudioStream" to "run.jianyun.coplay.testcore.ShadowAudioStream",
        "run.jianyun.coplay.transport.NativeIap2ReportSubscription" to "run.jianyun.coplay.testcore.ShadowNativeIap2ReportSubscription",
        "run.jianyun.coplay.transport.NativeNmeaLocation" to "run.jianyun.coplay.testcore.ShadowNativeNmeaLocation",
        "run.jianyun.coplay.airplay.NativeMicrophonePacketizer" to "run.jianyun.coplay.testcore.ShadowNativeMicrophonePacketizer",
        "run.jianyun.coplay.transport.NativeIap2FileTransfer" to "run.jianyun.coplay.testcore.ShadowNativeIap2FileTransfer",
        "run.jianyun.coplay.transport.NativeLockdown" to "run.jianyun.coplay.testcore.ShadowNativeLockdown",
        "run.jianyun.coplay.media.NativeAudioScheduler" to "run.jianyun.coplay.testcore.ShadowNativeAudioScheduler",
        "run.jianyun.coplay.media.NativeVideoPolicy" to "run.jianyun.coplay.testcore.ShadowNativeVideoPolicy",
        "run.jianyun.coplay.orchestration.NativeCarPlayController" to "run.jianyun.coplay.testcore.ShadowNativeCarPlayController",
        "run.jianyun.coplay.orchestration.NativeStartupWatchdog" to "run.jianyun.coplay.testcore.ShadowNativeStartupWatchdog",
        "run.jianyun.coplay.transport.NativeUsbMux" to "run.jianyun.coplay.testcore.ShadowNativeUsbMux",
        "run.jianyun.coplay.transport.NativeIap2Handshake" to "run.jianyun.coplay.testcore.ShadowNativeIap2Handshake",
        "run.jianyun.coplay.airplay.NativeScreenCodec" to "run.jianyun.coplay.testcore.ShadowNativeScreenCodec",
        "run.jianyun.coplay.airplay.NativeAirPlayNegotiation" to "run.jianyun.coplay.testcore.ShadowNativeAirPlayNegotiation",
        "run.jianyun.coplay.airplay.NativeTouchSlots" to "run.jianyun.coplay.testcore.ShadowNativeTouchSlots",
        "run.jianyun.coplay.airplay.NativeBplist" to "run.jianyun.coplay.testcore.ShadowNativeBplist",
        "run.jianyun.coplay.airplay.NativeControlCipher" to "run.jianyun.coplay.testcore.ShadowNativeControlCipher",
        "run.jianyun.coplay.airplay.NativeCrypto" to "run.jianyun.coplay.testcore.ShadowNativeCrypto",
        "run.jianyun.coplay.airplay.NativeMedia" to "run.jianyun.coplay.testcore.ShadowNativeMedia",
        "run.jianyun.coplay.airplay.NativeRtsp" to "run.jianyun.coplay.testcore.ShadowNativeRtsp",
        "run.jianyun.coplay.airplay.NativeNtpTiming" to "run.jianyun.coplay.testcore.ShadowNativeNtpTiming",
        "run.jianyun.coplay.hud.NativeClusterArrow" to "run.jianyun.coplay.testcore.ShadowNativeClusterArrow",
        "run.jianyun.coplay.hud.NativeDayNight" to "run.jianyun.coplay.testcore.ShadowNativeDayNight",
        "run.jianyun.coplay.hud.NativeLaneIcon" to "run.jianyun.coplay.testcore.ShadowNativeLaneIcon",
        "run.jianyun.coplay.hud.NativeEcarxMqtt" to "run.jianyun.coplay.testcore.ShadowNativeEcarxMqtt",
        "run.jianyun.coplay.hud.NativeHudPublication" to "run.jianyun.coplay.testcore.ShadowNativeHudPublication",
        "run.jianyun.coplay.hud.NativeRouteGuidance" to "run.jianyun.coplay.testcore.ShadowNativeRouteGuidance",
        "run.jianyun.coplay.iap2.wire.NativeIap2Csm" to "run.jianyun.coplay.testcore.ShadowNativeIap2Csm",
        "run.jianyun.coplay.iap2.wire.NativeIap2Body" to "run.jianyun.coplay.testcore.ShadowNativeIap2Body",
        "run.jianyun.coplay.iap2.wire.NativeIap2Wire" to "run.jianyun.coplay.testcore.ShadowNativeIap2Wire",
        "run.jianyun.coplay.orchestration.NativeWirelessRecovery" to "run.jianyun.coplay.testcore.ShadowNativeWirelessRecovery",
        "run.jianyun.coplay.orchestration.NativeConnectionRecovery" to "run.jianyun.coplay.testcore.ShadowNativeConnectionRecovery",
        "run.jianyun.coplay.orchestration.NativeWiredStack" to "run.jianyun.coplay.testcore.ShadowNativeWiredStack",
        "run.jianyun.coplay.vehicle.NativeWheelInput" to "run.jianyun.coplay.testcore.ShadowNativeWheelInput",
        "run.jianyun.coplay.transport.NativeControlDeadline" to "run.jianyun.coplay.testcore.ShadowNativeControlDeadline",
        "run.jianyun.coplay.bluetooth.NativeBtProfileGuard" to "run.jianyun.coplay.testcore.ShadowNativeBtProfileGuard",
        "run.jianyun.coplay.transport.NativeIap2Link" to "run.jianyun.coplay.testcore.ShadowNativeIap2Link",
        "run.jianyun.coplay.transport.NativeVehicleIdentification" to "run.jianyun.coplay.testcore.ShadowNativeVehicleIdentification",
        "run.jianyun.coplay.transport.NativeVehicleSpeed" to "run.jianyun.coplay.testcore.ShadowNativeVehicleSpeed",
        "run.jianyun.coplay.airplay.NativePairVerify" to "run.jianyun.coplay.testcore.ShadowNativePairVerify",
        "run.jianyun.coplay.airplay.NativePairSetup" to "run.jianyun.coplay.testcore.ShadowNativePairSetup",
        "run.jianyun.coplay.media.NativeEchoReference" to "run.jianyun.coplay.testcore.ShadowNativeEchoReference",
        "run.jianyun.coplay.media.NativeMicrophone" to "run.jianyun.coplay.testcore.ShadowNativeMicrophone",
        "run.jianyun.coplay.media.NativeCaptureStats" to "run.jianyun.coplay.testcore.ShadowNativeCaptureStats",
        "run.jianyun.coplay.media.NativeAudioRouting" to "run.jianyun.coplay.testcore.ShadowNativeAudioRouting",
        "run.jianyun.coplay.network.NativeP2pStartup" to "run.jianyun.coplay.testcore.ShadowNativeP2pStartup",
        "run.jianyun.coplay.media.NativePlaybackCore" to "run.jianyun.coplay.testcore.ShadowNativePlaybackCore",
        "run.jianyun.coplay.media.PlaybackMetadataCore" to "run.jianyun.coplay.testcore.ShadowPlaybackMetadataCore",
        "run.jianyun.coplay.network.NativeHotspotAddress" to "run.jianyun.coplay.testcore.ShadowNativeHotspotAddress",
        "run.jianyun.coplay.network.NativeHotspotRecovery" to "run.jianyun.coplay.testcore.ShadowNativeHotspotRecovery",
        "run.jianyun.coplay.iap2.message.NativeLaneGuidance" to "run.jianyun.coplay.testcore.ShadowNativeLaneGuidance",
    )
}
