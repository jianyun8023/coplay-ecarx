package run.jianyun.coplay

import android.app.Activity
import android.os.Bundle

class SiriActionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == "$packageName.action.SIRI") CarPlayMediaSession.requestSiriFromAction()
        finish()
    }
}
