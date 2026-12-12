package run.jianyun.coplay

import android.app.AppOpsManager
import android.Manifest
import android.os.Process
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
class HomeScreenMonitorTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val appOps get() = shadowOf(context.getSystemService(AppOpsManager::class.java))

    @Test fun foregroundChangesDistinguishLaunchersAndReleaseTheListenerOnStop() {
        appOps.setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName, AppOpsManager.MODE_IGNORED)
        val changes = mutableListOf<Boolean>()
        val monitor = HomeScreenMonitor(context) { changes.add(it) }
        monitor.start()
        try {
            assertTrue(monitor.running)
            for ((pkg, visible) in listOf(
                "com.netease.cloudmusic" to false,
                "com.android.launcher3" to true,
                "com.dudu.android.launcher" to true,
                "com.custom.carlauncher" to false,
                "com.unrelated.desktop.settings" to false,
            )) {
                HomeScreenMonitor.notifyForegroundPackage(pkg)
                ShadowLooper.idleMainLooper()
                assertEquals(pkg, visible, changes.lastOrNull())
            }
            assertEquals(listOf(false, true, false), changes)
        } finally {
            monitor.stop()
        }
        assertFalse(monitor.running)
        val listener = HomeScreenMonitor::class.java.getDeclaredField("foregroundListener").apply { isAccessible = true }
        assertEquals(null, listener.get(null))
    }

    @Test fun unrelatedAccessibilityServiceDoesNotClaimForegroundAccess() {
        appOps.setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName, AppOpsManager.MODE_IGNORED)
        android.provider.Settings.Secure.putString(context.contentResolver,
            android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "${context.packageName}/UnrelatedService")
        assertFalse(HomeScreenMonitor.hasAccess(context))
    }

    @Test fun onlyDefaultUsageModeFallsBackToPackagePermission() {
        val application = shadowOf(context)
        for (granted in listOf(false, true)) {
            if (granted) application.grantPermissions(Manifest.permission.PACKAGE_USAGE_STATS)
            else application.denyPermissions(Manifest.permission.PACKAGE_USAGE_STATS)
            for ((mode, expected) in listOf(
                AppOpsManager.MODE_DEFAULT to granted, AppOpsManager.MODE_ALLOWED to true,
                AppOpsManager.MODE_IGNORED to false, AppOpsManager.MODE_ERRORED to false,
            )) {
                appOps.setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName, mode)
                val input = "mode=$mode granted=$granted"
                assertEquals(input, expected, HomeScreenMonitor.hasAccess(context))
                assertEquals(input, expected, UsbPermissionSetup.Permission.USAGE.granted(context))
            }
        }
    }
}
