package run.jianyun.coplay.hud

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.util.Log
import run.jianyun.coplay.diagnostics.diagnosticTimestamp
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

object EcarxSwKeyIntercept {
    private const val TAG = "CoPlay-Ecarx-SwKey"
    private const val READY = "com.ecarx.input.action.ACTION_INPUT_KEY_SERVICE_READY"
    private val activeLabels = linkedMapOf<String, Int>()
    private var recentLabel = "none"
    private var initialAttempts = 0L
    private var readyAttempts = 0L
    private var initialResult = "none"
    private var readyResult = "none"
    private var receiverResult = "none"
    private var acceptedKeys: IntArray? = null
    private var downCount = 0L
    private var upCount = 0L
    private var lastKey = "none"
    private var lastAction = "none"
    private var lastEpochMs = 0L

    private val oneOsKey: IntArray = intArrayOf(
        0x30E27,
        0x30DE4,
        0x30ED0,
        0x30D58,
        0x30D59,
        0x77,
    )

    private val oneOsName: Array<String> = arrayOf(
        "voice", "k200164", "k200400", "vol+", "vol-", "k119",
    )

    interface Listener {
        fun onKeyPressed(keyCode: Int): Boolean
        fun onKeyReleased(keyCode: Int): Boolean
    }

    data class Result(val ok: Boolean, val reason: String)

    fun register(context: Context, listener: Listener, label: String = "app"): Handle? {
        val inputClass = runCatching { Class.forName("com.ecarx.xui.adaptapi.input.Input") }.getOrNull()
        val callbackClass = runCatching { Class.forName("com.ecarx.xui.adaptapi.input.IKeyCallback") }.getOrNull()
        if (inputClass == null || callbackClass == null) {
            synchronized(this) {
                recentLabel = label
                initialAttempts++
                initialResult = "api-unavailable"
                acceptedKeys = null
            }
            return null
        }
        return Handle(context.applicationContext, listener, inputClass, callbackClass, label).also { it.start() }
    }

    class Handle internal constructor(
        private val app: Context,
        private var listener: Listener?,
        private val inputClass: Class<*>,
        private val callbackClass: Class<*>,
        val label: String,
    ) {
        private var live = true
        private var receiverRegistered = false
        private var input: Any? = null
        private var callback: Any? = null
        private var callbackHandler: CallbackHandler? = null
        private var state = "waiting"
        var registered: IntArray? = null
            private set
        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == READY) rebind(ready = true)
            }
        }

        internal fun start() {
            synchronized(EcarxSwKeyIntercept) {
                recentLabel = label
                activeLabels[label] = (activeLabels[label] ?: 0) + 1
            }
            receiverRegistered = runCatching {
                if (Build.VERSION.SDK_INT >= 33) {
                    app.registerReceiver(receiver, IntentFilter(READY), Context.RECEIVER_EXPORTED)
                } else {
                    @Suppress("UnspecifiedRegisterReceiverFlag")
                    app.registerReceiver(receiver, IntentFilter(READY))
                }
            }.onFailure { Log.i(TAG, "READY receiver failed: ${describe(it)}") }.isSuccess
            synchronized(EcarxSwKeyIntercept) { receiverResult = if (receiverRegistered) "registered" else "register-failed" }
            rebind(ready = false)
        }

        @Synchronized private fun rebind(ready: Boolean) {
            if (!live) return
            val oldInput = input
            val oldCallback = callback
            callbackHandler?.deactivate()
            input = null; callback = null; callbackHandler = null; registered = null
            if (oldInput != null && oldCallback != null) abandon(oldInput, oldCallback)
            val fresh = runCatching { inputClass.getMethod("create", Context::class.java).invoke(null, app) }.getOrNull()
            val current = listener
            val method = fresh?.let { lookup(it, "requestKeysInterception", arrayOf(IntArray::class.java, callbackClass)) }
            val result = when {
                fresh == null -> "create-failed"
                current == null -> "released"
                method == null -> "request-unavailable"
                else -> {
                    val handler = CallbackHandler(current, label)
                    val proxy = Proxy.newProxyInstance(callbackClass.classLoader, arrayOf(callbackClass), handler)
                    runCatching { method.invoke(fresh, oneOsKey, proxy) as? IntArray }.fold(
                        onSuccess = { keys ->
                            input = fresh; callback = proxy; callbackHandler = handler
                            registered = keys?.copyOf()
                            "registered"
                        },
                        onFailure = { error ->
                            handler.deactivate()
                            abandon(fresh, proxy)
                            "request-failed:${describe(error)}"
                        },
                    )
                }
            }
            state = result
            synchronized(EcarxSwKeyIntercept) {
                recentLabel = label
                if (ready) { readyAttempts++; readyResult = result }
                else { initialAttempts++; initialResult = result }
                acceptedKeys = registered?.copyOf()
            }
            Log.i(TAG, "interception $label trigger=${if (ready) "READY" else "initial"} ${describe()} result=$result")
        }

        fun release() {
            synchronized(this) {
                if (!live) return
                live = false
                callbackHandler?.deactivate()
                listener = null
                val oldInput = input
                val oldCallback = callback
                input = null; callback = null; callbackHandler = null
                if (receiverRegistered) {
                    receiverRegistered = false
                    runCatching { app.unregisterReceiver(receiver) }
                        .onFailure { Log.i(TAG, "READY receiver unregister failed: ${describe(it)}") }
                }
                if (oldInput != null && oldCallback != null) abandon(oldInput, oldCallback)
                state = "released"
                synchronized(EcarxSwKeyIntercept) {
                    recentLabel = label
                    val remaining = (activeLabels[label] ?: 1) - 1
                    if (remaining > 0) activeLabels[label] = remaining else activeLabels.remove(label)
                    receiverResult = "released"
                }
            }
        }

        fun describe(): String {
            val registeredKeys = registered ?: return "keys=${oneOsKey.size} registered=unknown state=$state"
            if (registeredKeys.isEmpty()) return "keys=${oneOsKey.size} registered=none state=$state"
            val answer = StringBuilder("registered=")
            var named = 0
            for (key in registeredKeys) {
                if (named > 0) answer.append('|')
                answer.append(nameFor(key))
                named += 1
            }
            return "keys=${oneOsKey.size} $answer state=$state"
        }

        private fun abandon(input: Any, callback: Any) {
            runCatching {
                val abandon = lookup(input, "abandonKeysInterception", arrayOf(callbackClass))
                if (abandon != null) abandon.invoke(input, callback)
                else lookup(input, "releaseKeysInterception", arrayOf(IntArray::class.java, callbackClass))
                    ?.invoke(input, oneOsKey, callback)
            }.onFailure { Log.i(TAG, "abandonKeysInterception failed: ${describe(it)}") }
        }
    }

    @Synchronized fun diagnosticReport(): String {
        val active = if (activeLabels.isEmpty()) "none" else activeLabels.entries.joinToString("|") { "${it.key}:${it.value}" }
        val accepted = acceptedKeys?.joinToString("|") { nameFor(it) } ?: "unknown"
        return "ECARX Input activeHandles=$active recent=$recentLabel lastReceiverResult=$receiverResult " +
            "initialAttempts=$initialAttempts initialResult=$initialResult READYAttempts=$readyAttempts READYResult=$readyResult " +
            "requested=${oneOsKey.joinToString("|") { nameFor(it) }} lastSDKAccepted=$accepted " +
            "received=${downCount + upCount} DOWN=$downCount UP=$upCount lastKey=$lastKey lastAction=$lastAction " +
            "lastAt=${lastEpochMs.takeIf { it > 0 }?.let(::diagnosticTimestamp) ?: "unknown"}; " +
            "counts are process-lifetime; SDKAccepted is whitelist only, not exclusive delivery; received=0 cannot establish HY interception"
    }

    private fun nameFor(keyCode: Int): String {
        var index = 0
        while (index < oneOsKey.size) {
            if (oneOsKey[index] == keyCode) return oneOsName[index]
            index += 1
        }
        return keyCode.toString()
    }


    private fun lookup(target: Any, name: String, params: Array<Class<*>>): Method? =
        runCatching { target.javaClass.getMethod(name, *params) }
            .recoverCatching { target.javaClass.getDeclaredMethod(name, *params).also { it.isAccessible = true } }
            .getOrNull()

    private fun describe(error: Throwable): String {
        val cause = (error as? java.lang.reflect.InvocationTargetException)?.targetException ?: error
        return "${cause.javaClass.simpleName}: ${cause.message}"
    }

    @Synchronized private fun received(label: String, keyCode: Int, action: String) {
        recentLabel = label
        if (action == "DOWN") downCount++ else upCount++
        lastKey = nameFor(keyCode)
        lastAction = action
        lastEpochMs = System.currentTimeMillis()
    }

    private class CallbackHandler(@Volatile private var listener: Listener?, private val label: String) : InvocationHandler {
        @Volatile private var active = true
        fun deactivate() { active = false; listener = null }
        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? = when (method.name) {
            "onKeyPressed", "onKeyReleased" -> {
                val target = listener
                val key = args?.firstOrNull() as? Int
                if (!active || target == null || key == null || key !in oneOsKey) false else {
                    val pressed = method.name == "onKeyPressed"
                    received(label, key, if (pressed) "DOWN" else "UP")
                    if (pressed) target.onKeyPressed(key) else target.onKeyReleased(key)
                }
            }
            "toString" -> "EcarxSwKeyCallback"
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args?.firstOrNull()
            else -> null
        }
    }
}
