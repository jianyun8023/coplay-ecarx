package run.jianyun.coplay

import android.app.Application

class TestAnimationFreeApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        runCatching {
            android.animation.ValueAnimator::class.java
                .getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
                .apply { isAccessible = true }
                .invoke(null, 0f)
        }
    }
}
