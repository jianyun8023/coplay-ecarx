package run.jianyun.coplay

import android.app.Application
import run.jianyun.coplay.hud.NavigationWindowProvider

class CoPlayApplication : Application(), NavigationWindowProvider {
    override fun navigationWindow() = CarPlayScreen.intent(this)
}
