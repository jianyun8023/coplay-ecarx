package run.jianyun.coplay

import android.app.Application

/**
 * Test-only Application used by robolectric.properties for every unit test in this module.
 *
 * The suite renders real Activities whose views start finite animations (state-list/ripple/elevation,
 * AnimatorSet). Under Robolectric's paused looper an unfinished animation keeps re-posting frame callbacks,
 * so an unrelated later class that calls idle() can spin forever (the intermittent cross-class hangs).
 * Collapsing the animation duration scale to 0 makes those finite animations finish on their first frame,
 * so idle() always drains. Infinite animators are already disabled under Robolectric at the view level.
 */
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
