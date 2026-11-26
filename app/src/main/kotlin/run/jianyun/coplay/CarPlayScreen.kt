package run.jianyun.coplay

import android.content.Context
import android.content.Intent
import java.lang.ref.WeakReference

internal object CarPlayScreen {
    const val WAIT_FOR_FIRST_FRAME = "wait_for_first_frame"
    @Volatile private var `open`: WeakReference<CarPlayHostActivity>? = null

    fun intent(context: Context, waitForFirstFrame: Boolean = false): Intent =
        Intent(context, CarPlayHostActivity::class.java).putExtra(WAIT_FOR_FIRST_FRAME, waitForFirstFrame)

    fun current(): CarPlayHostActivity? = `open`?.get()?.takeUnless { it.isFinishing || it.isDestroyed }

    fun opened(screen: CarPlayHostActivity) {
        `open` = WeakReference(screen)
    }

    fun destroyed(screen: CarPlayHostActivity) {
        if (`open`?.get() === screen) `open` = null
    }

    fun report(): String = buildString {
        append("host")
        val screen = current()
        if (screen == null) {
            append(" open=none")
        } else {
            append(" open=${screen.javaClass.simpleName} task=${screen.taskId}")
            append(" taskRoot=${runCatching { screen.isTaskRoot }.getOrNull()}")
            append(" multiWindow=${screen.isInMultiWindowMode}")
            append(" display=${screen.window?.decorView?.display?.displayId}")
        }
    }
}
