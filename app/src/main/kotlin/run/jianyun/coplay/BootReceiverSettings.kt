// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

internal object BootReceiverSettings {
    fun state(context: Context): Int = context.packageManager.getComponentEnabledSetting(
        ComponentName(context, BootReceiver::class.java),
    )

    fun isEnabled(context: Context): Boolean = when (state(context)) {
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
        else -> false
    }

    fun enable(context: Context) {
        if (state(context) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) return
        context.packageManager.setComponentEnabledSetting(
            ComponentName(context, BootReceiver::class.java),
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP,
        )
        check(state(context) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
            "Boot receiver was not enabled"
        }
    }
}
