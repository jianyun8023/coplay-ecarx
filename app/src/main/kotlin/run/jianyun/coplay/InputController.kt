// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.view.KeyEvent
import run.jianyun.coplay.airplay.CarPlayMediaButton

internal fun CoPlayActivity.handleKeyEvent(event: KeyEvent, superDispatch: (KeyEvent) -> Boolean): Boolean {
    CarPlayMediaSession.handleHySiriKey(event, hySiriKeys)?.let { return it || superDispatch(event) }
    if (MediaSessionSettings.mode(this) == MediaSessionMode.ECARX && CarPlayMediaButton.forKeyCode(event.keyCode) != null) {
        return superDispatch(event)
    }
    val down = when (event.action) {
        KeyEvent.ACTION_DOWN -> true
        KeyEvent.ACTION_UP -> false
        else -> return superDispatch(event)
    }
    val first = down && event.repeatCount == 0
    val back = event.keyCode == KeyEvent.KEYCODE_BACK
    if (first && ecarxSwLearning != null) {
        if (back) {
            cancelEcarxSwLearning()
            return true
        }
        if (inCall(this)) {
            cancelEcarxSwLearning()
            return superDispatch(event)
        }
        learnEcarxSwKey(event.keyCode)
        return true
    }

    val id = Triple(event.deviceId, event.keyCode, event.scanCode)
    val disposition = windowLearningPresses.filter(id, down, first) {
        val learning = windowLearning
        if (!back && learning != null && completeWindowLearning(learning, WheelKey.of(event), "the settings window")) {
            WheelZoomKeys.Action.CONSUME
        } else {
            WheelZoomKeys.Action.PASS
        }
    }
    return disposition != WheelZoomKeys.Action.PASS || superDispatch(event)
}
