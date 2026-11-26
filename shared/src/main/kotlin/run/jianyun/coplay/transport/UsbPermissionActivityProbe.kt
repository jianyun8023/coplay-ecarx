package run.jianyun.coplay.transport

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

internal object UsbPermissionActivityProbe {
    private const val SYSTEM_UI = "com.android.systemui"
    private const val PERMISSION_ACTIVITY = "$SYSTEM_UI.usb.UsbPermissionActivity"
    internal const val COMPONENT = "$SYSTEM_UI/$PERMISSION_ACTIVITY"

    enum class State { AVAILABLE, UNAVAILABLE, UNKNOWN }

    data class Result(val state: State) {
        fun diagnostic(): String = "USB permission UI state=$state component=$COMPONENT"
    }

    fun inspect(context: Context): Result {
        if (!supportsProbe()) return Result(State.UNKNOWN)
        return Result(probe(context.applicationContext.packageManager))
    }

    internal fun supportsProbe(sdk: Int = Build.VERSION.SDK_INT): Boolean =
        sdk in Build.VERSION_CODES.N_MR1..Build.VERSION_CODES.P

    internal fun probe(manager: PackageManager): State = try {
        val component = ComponentName(SYSTEM_UI, PERMISSION_ACTIVITY)
        val info = manager.getActivityInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS)
        val activityEnabled = enabled(manager.getComponentEnabledSetting(component), info.enabled)
        val appEnabled = enabled(
            manager.getApplicationEnabledSetting(component.packageName),
            info.applicationInfo.enabled,
        )
        if (activityEnabled && appEnabled) State.AVAILABLE else State.UNAVAILABLE
    } catch (_: PackageManager.NameNotFoundException) {
        State.UNAVAILABLE
    } catch (_: Exception) {
        State.UNKNOWN
    }

    private fun enabled(setting: Int, manifestEnabled: Boolean): Boolean = when (setting) {
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> manifestEnabled
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
        else -> false
    }
}
