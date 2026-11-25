package run.jianyun.coplay

import android.os.Looper
import run.jianyun.coplay.airplay.AirPlayConfig
import run.jianyun.coplay.orchestration.CarPlayRuntimeConfig
import java.util.concurrent.ExecutorService
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.util.concurrent.PausedExecutorService
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter.from

/** Drive the new preparation boundary without changing the existing behavior assertions. */
internal object HostStartupTestAccess {
    fun request(host: CarPlayHostActivity, width: Int = 1920, height: Int = 990): HostStartupRequest =
        ReflectionHelpers.callInstanceMethod(host, "createStartupRequest",
            from(CarPlayHostActivity.DisplaySize::class.java, CarPlayHostActivity.DisplaySize(width, height)))

    fun runtime(host: CarPlayHostActivity): CarPlayRuntimeConfig =
        host.sessionFactory.createRuntimeConfig(host.applicationContext, request(host), AirPlayPersistence.loadIdentity(host))

    fun display(host: CarPlayHostActivity, width: Int, height: Int): AirPlayConfig {
        val prepared = host.sessionFactory.prepareDisplay(host.applicationContext, request(host, width, height), AirPlayPersistence.loadIdentity(host))
        ReflectionHelpers.callInstanceMethod<Void>(host, "applyPreparedDisplay", from(PreparedHostDisplay::class.java, prepared))
        return prepared.air
    }

    fun pausePreparation(host: CarPlayHostActivity): PausedExecutorService {
        ReflectionHelpers.getField<ExecutorService>(host, "preparationExecutor").shutdownNow()
        return PausedExecutorService().also { ReflectionHelpers.setField(host, "preparationExecutor", it) }
    }

    fun finishPreparation(host: CarPlayHostActivity) {
        ReflectionHelpers.getField<PausedExecutorService>(host, "preparationExecutor").runAll()
        shadowOf(Looper.getMainLooper()).idle()
    }
}
