package run.jianyun.coplay.airplay

import android.view.KeyEvent

object CarPlayMediaButton {
    const val PLAY = 1
    const val PAUSE = 2
    const val PLAY_PAUSE = 3
    const val NEXT = 4
    const val PREVIOUS = 5

    const val ANSWER = 1
    const val HANGUP = 3

    const val ECARX_VOICE_8001 = 0x1F41
    const val ECARX_VOICE_200231 = 200231
    const val ECARX_ANSWER_8003 = 0x1F43
    const val ECARX_OFFSET = 200_000

    fun opensSiri(keyCode: Int): Boolean = keyCode == KeyEvent.KEYCODE_VOICE_ASSIST ||
        keyCode == ECARX_VOICE_200231 ||
        keyCode == KeyEvent.KEYCODE_ASSIST ||
        keyCode == ECARX_VOICE_8001 ||
        keyCode == ECARX_OFFSET + KeyEvent.KEYCODE_VOICE_ASSIST

    fun forKeyCode(keyCode: Int): Int? = when (keyCode) {
        KeyEvent.KEYCODE_MEDIA_NEXT, ECARX_OFFSET + KeyEvent.KEYCODE_MEDIA_NEXT -> NEXT
        KeyEvent.KEYCODE_MEDIA_PREVIOUS, ECARX_OFFSET + KeyEvent.KEYCODE_MEDIA_PREVIOUS -> PREVIOUS
        KeyEvent.KEYCODE_MEDIA_PLAY,
        KeyEvent.KEYCODE_MEDIA_PAUSE,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_HEADSETHOOK,
        ECARX_OFFSET + KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> PLAY_PAUSE
        else -> null
    }

    fun forCallKeyCode(keyCode: Int): Int? = when (keyCode) {
        KeyEvent.KEYCODE_CALL, ECARX_ANSWER_8003, ECARX_OFFSET + KeyEvent.KEYCODE_CALL -> ANSWER
        KeyEvent.KEYCODE_ENDCALL, ECARX_OFFSET + KeyEvent.KEYCODE_ENDCALL -> HANGUP
        else -> null
    }

    fun forCarPlayWindow(
        keyCode: Int,
        sessionActive: Boolean,
        inCall: Boolean,
    ): Int? {
        if (!sessionActive || inCall) return null
        return when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_NEXT -> NEXT
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> PREVIOUS
            else -> null
        }
    }
}
