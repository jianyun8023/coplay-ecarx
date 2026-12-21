package run.jianyun.coplay

import android.annotation.SuppressLint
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
    private const val COMPILED_INSTALL = "compiled_install"
    private const val ATTEMPT_INSTALL = "attempt_install"
    private const val ATTEMPTS = "attempts"
    private const val NONE = -1L
    private val running = AtomicBoolean(false)

    enum class Outcome { UNSUPPORTED, COMPILED_ALREADY, DEFERRED, GAVE_UP, COMPILED, NOT_COMPILED, FAILED }

    fun ensureAsync(context: Context, done: () -> Unit = {}) {
        val app = context.applicationContext
        if (!running.compareAndSet(false, true)) {
            done()
            return
        }
        Thread({
            try {
                ensure(app, ::connectionBusy, ::compile)
            } finally {
                running.set(false)
                done()
            }
        }, "coplay-compile").start()
    }

    private fun connectionBusy(): Boolean = CarPlayScreen.current() != null || CarPlayBackgroundSession.hasSession()

    @SuppressLint("ApplySharedPref")
    internal fun ensure(context: Context, busy: () -> Boolean, compile: (String) -> Boolean): Outcome {
        if (Build.VERSION.SDK_INT != Build.VERSION_CODES.P) return Outcome.UNSUPPORTED
        val installed = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }
            .getOrNull() ?: return Outcome.UNSUPPORTED
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        if (preferences.getLong(COMPILED_INSTALL, NONE) == installed) return Outcome.COMPILED_ALREADY
        val attempts = if (preferences.getLong(ATTEMPT_INSTALL, NONE) == installed) preferences.getInt(ATTEMPTS, 0) else 0
        if (attempts >= MAX_ATTEMPTS) return Outcome.GAVE_UP
        if (busy()) {
            Log.i(TAG, "filter=$COMPILER_FILTER deferred: CarPlay connection present")
            return Outcome.DEFERRED
        }
        preferences.edit().putLong(ATTEMPT_INSTALL, installed).putInt(ATTEMPTS, attempts + 1).commit()
        val started = SystemClock.elapsedRealtime()
        val result = runCatching { compile(context.packageName) }
        val elapsed = SystemClock.elapsedRealtime() - started
        return result.fold({ compiled ->
            Log.i(TAG, "filter=$COMPILER_FILTER compiled=$compiled attempt=${attempts + 1} elapsedMs=$elapsed")
            if (compiled) preferences.edit().putLong(COMPILED_INSTALL, installed).apply()
            if (compiled) Outcome.COMPILED else Outcome.NOT_COMPILED
        }, {
            Log.w(TAG, "filter=$COMPILER_FILTER failed attempt=${attempts + 1} elapsedMs=$elapsed: ${it.javaClass.simpleName}")
            Outcome.FAILED
        })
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
