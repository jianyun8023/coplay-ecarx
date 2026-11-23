package run.jianyun.coplay.hud

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class NavigationServiceAvailabilityTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val pkg = NavigationServiceAvailability.PACKAGE_NAME
    private val results = mutableListOf<NavigationServiceAvailability>()

    private fun packageChanged() {
        app.sendBroadcast(Intent(Intent.ACTION_PACKAGE_CHANGED, Uri.fromParts("package", pkg, null)))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun visibleAdviceFollowsPackagePermissionAndSessionWithoutAcquiringALease() {
        val pm = app.packageManager
        val packages = shadowOf(pm)
        val observation = NavigationServiceAvailability.observe(app) { results.add(it) }
        try {
            assertEquals(NavigationServiceAvailability.NO_INTERFACE, results.last())
            packages.installPackage(PackageInfo().apply { packageName = pkg })
            packageChanged()
            assertEquals(NavigationServiceAvailability.NO_INTERFACE, results.last())
            packages.addResolveInfoForIntent(NavigationServiceAvailability.registryIntent(), ResolveInfo().apply {
                serviceInfo = ServiceInfo().apply {
                    packageName = pkg
                    name = "$pkg.Registry"
                    applicationInfo = pm.getApplicationInfo(pkg, 0)
                    exported = true
                    permission = NavigationServiceAvailability.PERMISSION
                }
            })
            shadowOf(app).denyPermissions(NavigationServiceAvailability.PERMISSION)
            packageChanged()
            assertEquals(NavigationServiceAvailability.PERMISSION_REQUIRED, results.last())
            shadowOf(app).grantPermissions(NavigationServiceAvailability.PERMISSION)
            packageChanged()
            assertEquals(NavigationServiceAvailability.AVAILABLE, results.last())
            NavigationServiceAvailability.updateSessionIssue(NavigationServiceAvailability.LEASE_UNAVAILABLE)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(NavigationServiceAvailability.LEASE_UNAVAILABLE, results.last())
            NavigationServiceAvailability.updateSessionIssue(null)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(NavigationServiceAvailability.AVAILABLE, results.last())
            assertTrue(shadowOf(app).boundServiceConnections.isEmpty())
        } finally {
            observation.close()
            NavigationServiceAvailability.updateSessionIssue(null)
        }
        val count = results.size
        packageChanged()
        assertEquals(count, results.size)
    }

    @Test fun userDisabledAndTemporarilyPausedPackagesGiveDifferentAdvice() {
        val pm = app.packageManager
        shadowOf(pm).installPackage(PackageInfo().apply { packageName = pkg })
        pm.setApplicationEnabledSetting(pkg, PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER, 0)
        val observation = NavigationServiceAvailability.observe(app) { results.add(it) }
        try {
            assertEquals(NavigationServiceAvailability.DISABLED, results.last())
            pm.setApplicationEnabledSetting(pkg, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, 0)
            shadowOf(app).grantPermissions("android.permission.CHANGE_COMPONENT_ENABLED_STATE")
            EcarxFactoryNavigationRestore.pauseForGuidance(app)
            packageChanged()
            assertEquals(NavigationServiceAvailability.PAUSED_BY_COPLAY, results.last())
            EcarxFactoryNavigationRestore.restoreIfPausedByUs(app)
            packageChanged()
            assertEquals(NavigationServiceAvailability.NO_INTERFACE, results.last())
        } finally {
            observation.close()
        }
    }
}
