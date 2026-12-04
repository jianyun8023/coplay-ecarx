package run.jianyun.coplay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

internal object AppCompilation {
    private const val TAG = "CoPlay-Compile"
    private const val PREFERENCES = "coplay_app_compilation"
    private const val COMPILER_FILTER = "speed"
    private const val MAX_ATTEMPTS = 3
    private val running = AtomicBoolean(false)

    fun ensureAsync(context: Context, done: () -> Unit = {}) {
        val app = context.applicationContext
        if (!running.compareAndSet(false, true)) {
            done()
            return
        }
        Thread({
            try {
                ensure(app)
            } finally {
                running.set(false)
                done()
            }
        }, "coplay-compile").start()
    }

    private fun ensure(context: Context) {
        if (Build.VERSION.SDK_INT != Build.VERSION_CODES.P) return
        val installed = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }
            .getOrNull() ?: return
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        if (preferences.getLong("compiled_install", 0L) == installed) return
        val attempts = if (preferences.getLong("attempt_install", 0L) == installed) preferences.getInt("attempts", 0) else 0
        if (attempts >= MAX_ATTEMPTS) return
        preferences.edit().putLong("attempt_install", installed).putInt("attempts", attempts + 1).commit()
        val started = SystemClock.elapsedRealtime()
        val result = runCatching { compile(context.packageName) }
        val elapsed = SystemClock.elapsedRealtime() - started
        result.onSuccess { compiled ->
            Log.i(TAG, "filter=$COMPILER_FILTER compiled=$compiled attempt=${attempts + 1} elapsedMs=$elapsed")
            if (compiled) preferences.edit().putLong("compiled_install", installed).apply()
        }.onFailure {
            Log.w(TAG, "filter=$COMPILER_FILTER failed attempt=${attempts + 1} elapsedMs=$elapsed: ${it.javaClass.simpleName}")
        }
    }

    private fun compile(packageName: String): Boolean {
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, "package") as IBinder
        val manager = Class.forName("android.content.pm.IPackageManager\$Stub")
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, binder)
        val boolean = java.lang.Boolean.TYPE
        return Class.forName("android.content.pm.IPackageManager")
            .getMethod("performDexOptMode", String::class.java, boolean, String::class.java, boolean, boolean,
                String::class.java)
            .invoke(manager, packageName, false, COMPILER_FILTER, false, true, null) as Boolean
    }
}

class PackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        AppCompilation.ensureAsync(context) { pending.finish() }
    }
}
