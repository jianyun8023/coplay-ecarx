// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BootReceiverSettingsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val receiver get() = ComponentName(context, BootReceiver::class.java)

    @Test fun manifestDefaultEnablesBothBootBroadcastsInTheInstalledPackage() {
        val manager = context.packageManager
        val info = manager.getReceiverInfo(receiver, 0)
        assertTrue(info.enabled)
        assertTrue(info.directBootAware)
        assertTrue(BootReceiverSettings.isEnabled(context))
        for (action in listOf(Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED)) {
            assertTrue(manager.queryBroadcastReceivers(Intent(action).setPackage(context.packageName), 0).any {
                it.activityInfo.name == receiver.className && it.activityInfo.packageName == context.packageName
            })
        }
    }

    @Test fun enablingExplicitlyRepairsTheReceiverWithoutChangingOtherComponents() {
        val manager = context.packageManager
        val other = ComponentName(context, CoPlayActivity::class.java)
        manager.setComponentEnabledSetting(other, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        for (state in listOf(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.COMPONENT_ENABLED_STATE_DISABLED)) {
            manager.setComponentEnabledSetting(receiver, state, PackageManager.DONT_KILL_APP)
            AirPlayPersistence.saveAutoStartOnBoot(context, true)
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, manager.getComponentEnabledSetting(receiver))
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, manager.getComponentEnabledSetting(other))
            assertTrue(AirPlayPersistence.loadAutoStartOnBoot(context))
            assertTrue(BootStartupPreferences.loadAutoStartOnBoot(context))
        }
    }

    @Test fun turningOffAutomaticLaunchKeepsTheReceiverAvailableForRecovery() {
        AirPlayPersistence.saveAutoStartOnBoot(context, true)
        AirPlayPersistence.saveAutoStartOnBoot(context, false)
        assertFalse(AirPlayPersistence.loadAutoStartOnBoot(context))
        assertFalse(BootStartupPreferences.loadAutoStartOnBoot(context))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, BootReceiverSettings.state(context))
    }

    @Test fun rejectedAndUnappliedChangesLeaveBothSavedChoicesOff() {
        AirPlayPersistence.saveAutoStartOnBoot(context, false)
        val manager = mock(PackageManager::class.java)
        `when`(manager.getComponentEnabledSetting(receiver)).thenReturn(PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
        val restricted = object : ContextWrapper(context) {
            override fun getPackageManager() = manager
        }
        doThrow(SecurityException("ROM rejected state change")).`when`(manager).setComponentEnabledSetting(
            receiver, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP,
        )
        assertTrue(runCatching { AirPlayPersistence.saveAutoStartOnBoot(restricted, true) }.exceptionOrNull() is SecurityException)
        assertFalse(AirPlayPersistence.loadAutoStartOnBoot(context))
        assertFalse(BootStartupPreferences.loadAutoStartOnBoot(context))

        doNothing().`when`(manager).setComponentEnabledSetting(
            receiver, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP,
        )
        assertTrue(runCatching { AirPlayPersistence.saveAutoStartOnBoot(restricted, true) }.exceptionOrNull() is IllegalStateException)
        assertFalse(AirPlayPersistence.loadAutoStartOnBoot(context))
        assertFalse(BootStartupPreferences.loadAutoStartOnBoot(context))
    }
}
