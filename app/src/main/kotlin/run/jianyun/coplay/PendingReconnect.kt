package run.jianyun.coplay

import java.lang.ref.WeakReference

internal object PendingReconnect {
    private var session = WeakReference<Any>(null)

    fun mark(session: Any) { this.session = WeakReference(session) }

    fun isPending(current: Any?): Boolean = current != null && current === session.get()

    fun clear() { session = WeakReference(null) }
}
