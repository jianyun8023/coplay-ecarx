package run.jianyun.coplay.hud

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.PatternMatcher
import java.util.concurrent.CopyOnWriteArraySet

enum class NavigationServiceAvailability {
    AVAILABLE, NO_INTERFACE, PERMISSION_REQUIRED, PAUSED_BY_COPLAY, DISABLED, LEASE_UNAVAILABLE, SERVICE_UNAVAILABLE;

    companion object {
        internal const val PACKAGE_NAME = "ecarx.naviservice"
        internal const val PERMISSION = "ecarx.oem.permission.NAVI_EXTERNAL_SOURCE"
        internal fun registryIntent() = Intent("ecarx.naviservice.NAVI_EXTERNAL_SOURCE").setPackage(PACKAGE_NAME)

        private val observers = CopyOnWriteArraySet<() -> Unit>()
        private val main by lazy { Handler(Looper.getMainLooper()) }
        @Volatile private var sessionIssue: NavigationServiceAvailability? = null

        internal fun updateSessionIssue(issue: NavigationServiceAvailability?) {
            if (sessionIssue == issue) return
            sessionIssue = issue
            if (observers.isNotEmpty()) main.post { observers.forEach { it() } }
        }

        private fun inspect(context: Context): NavigationServiceAvailability {
            val pm = context.packageManager
            val app = try {
                pm.getApplicationInfo(PACKAGE_NAME, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                return NO_INTERFACE
            }
            if (!app.enabled || EcarxFactoryNavigationRestore.isDisabled(pm.getApplicationEnabledSetting(PACKAGE_NAME))) {
                return if (EcarxFactoryNavigationRestore.ownsPause(context)) PAUSED_BY_COPLAY else DISABLED
            }
            val service = pm.resolveService(registryIntent(), 0)?.serviceInfo
            if (service?.exported != true) return NO_INTERFACE
            if (context.checkSelfPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED ||
                service.permission?.let { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED } == true) {
                return PERMISSION_REQUIRED
            }
            return sessionIssue ?: AVAILABLE
        }

        fun observe(context: Context, show: (NavigationServiceAvailability) -> Unit): AutoCloseable {
            val refresh = { show(inspect(context)) }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = refresh()
            }
            context.registerReceiver(receiver, IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addDataScheme("package")
                addDataSchemeSpecificPart(PACKAGE_NAME, PatternMatcher.PATTERN_LITERAL)
            })
            observers.add(refresh)
            refresh()
            return AutoCloseable {
                observers.remove(refresh)
                context.unregisterReceiver(receiver)
            }
        }
    }
}
