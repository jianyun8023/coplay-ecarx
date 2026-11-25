package run.jianyun.coplay.hud

import android.content.Context
import android.os.Build

object EcarxCapabilities {
    const val DIM_INTERACTION = "com.ecarx.xui.adaptapi.diminteraction.DimInteraction"
    const val NAVI_INTERACTION = "com.ecarx.xui.adaptapi.diminteraction.INaviInteraction"
    const val NAVI_INFO = "com.ecarx.xui.adaptapi.diminteraction.INaviInteraction\$INavigationInfo"
    const val LANE_INFO = "com.ecarx.xui.adaptapi.diminteraction.INaviInteraction\$ILaneInfo"
    const val MEDIA_INTERACTION = "com.ecarx.xui.adaptapi.diminteraction.IMediaInteraction"
    const val MEDIA_PLAYBACK_INFO = "com.ecarx.xui.adaptapi.diminteraction.IMediaInteraction\$IPlaybackInfo"
    const val MEDIA_ITEM = "com.ecarx.xui.adaptapi.diminteraction.IMediaInteraction\$IMedia"
    const val PHONE_INTERACTION = "com.ecarx.xui.adaptapi.diminteraction.IPhoneCallInteraction"
    const val CALL_INFO = "com.ecarx.xui.adaptapi.diminteraction.IPhoneCallInteraction\$ICallInfo"

    const val DIM_CALLBACK = "com.ecarx.xui.adaptapi.diminteraction.DimInteraction\$IInteractionCallback"
    const val NAVI_CALLBACK = "com.ecarx.xui.adaptapi.diminteraction.INaviInteraction\$INavigationInteractionCallback"

    const val DIM_PROTOCOL_MANAGER = "ecarx.dimprotocol.DIMProtocolManager"
    const val CAR = "com.ecarx.xui.adaptapi.car.Car"
    const val DEVICE = "com.ecarx.xui.adaptapi.device.Device"

    const val POLICY_API = "com.ecarx.sdk.policy.PolicyAPI"
    const val POLICY_CALLBACK = "com.ecarx.sdk.openapi.ECarXApiClient\$Callback"
    const val AUDIO_POLICY = "com.ecarx.sdk.policy.IAudioPolicy"
    const val MIC_CALLBACK = "com.ecarx.sdk.policy.IMicResourceCallback"

    private val ecarxPackages = listOf(
        "com.ecarx.xui.service",
        "com.ecarx.eas.service",
        "com.ecarx.assistant",
        "com.ecarx.xiaoka",
        "ecarx.naviservice",
    )

    private val ecarxBuildMarkers = listOf(
        Build.BRAND, Build.MANUFACTURER, Build.PRODUCT, Build.DEVICE, Build.HARDWARE, Build.FINGERPRINT,
    )

    fun classPresent(name: String): Boolean = runCatching { Class.forName(name) }.isSuccess

    fun dimPresent(): Boolean = classPresent(DIM_INTERACTION)

    fun dimMediaPresent(): Boolean = classPresent(MEDIA_INTERACTION)

    enum class Detection {
        DIM_INTERFACE, BUILD_MARKER, VENDOR_PACKAGE, NONE;

        val identified: Boolean get() = this != NONE
    }

    fun detect(context: Context): Detection {
        if (dimPresent()) return Detection.DIM_INTERFACE
        if (ecarxBuildMarkers.any { it.contains("ecarx", ignoreCase = true) }) return Detection.BUILD_MARKER
        return if (ecarxPackages.any { installed(context, it) }) Detection.VENDOR_PACKAGE else Detection.NONE
    }

    private fun installed(context: Context, pkg: String): Boolean =
        runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess

    fun describe(context: Context): String = buildString {
        append("dim=").append(classPresent(DIM_INTERACTION))
        append(" navi=").append(classPresent(NAVI_INTERACTION))
        append(" naviInfo=").append(classPresent(NAVI_INFO))
        append(" media=").append(classPresent(MEDIA_INTERACTION))
        append(" phone=").append(classPresent(PHONE_INTERACTION))
        append(" dimProtocol=").append(classPresent(DIM_PROTOCOL_MANAGER))
        append(" car=").append(classPresent(CAR))
        append(" device=").append(classPresent(DEVICE))
        append(" brand=").append(Build.BRAND)
        append(" product=").append(Build.PRODUCT)
        val detection = detect(context)
        append(" available=").append(detection.identified)
        append(" detection=").append(detection)
    }
}
