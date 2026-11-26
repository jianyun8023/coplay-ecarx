package run.jianyun.coplay.testcore

import org.robolectric.Robolectric
import org.robolectric.android.controller.ServiceController
import run.jianyun.coplay.network.CarPlayVpnService

internal fun buildBoundVpnService(): ServiceController<CarPlayVpnService> =
    Robolectric.buildService(CarPlayVpnService::class.java).create().also { controller ->
        val binder = controller.get().onBind(null)
        val bind = binder.javaClass.declaredMethods.single { it.name.substringBefore('$') == "bindAttachmentState" }
        val state = Class.forName("run.jianyun.coplay.orchestration.VpnAttachmentCore").getDeclaredConstructor()
        val createState = { state.newInstance() }
        bind.invoke(binder, createState)
    }
