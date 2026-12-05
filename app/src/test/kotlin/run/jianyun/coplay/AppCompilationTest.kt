package run.jianyun.coplay

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AppCompilationTest {
    private val app: Context = RuntimeEnvironment.getApplication()
    private var compiles = 0

    @Before fun install() = installedAt(1_000L)

    private fun installedAt(millis: Long) {
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).lastUpdateTime = millis
    }

    private fun ensure(busy: Boolean = false, result: () -> Boolean = { true }) =
        AppCompilation.ensure(app, { busy }) { compiles++; result() }

    @Test fun aConnectionDefersTheCompileWithoutUsingAnAttempt() {
        repeat(5) { assertEquals(AppCompilation.Outcome.DEFERRED, ensure(busy = true)) }
        assertEquals(0, compiles)
        assertEquals(AppCompilation.Outcome.COMPILED, ensure())
        assertEquals(AppCompilation.Outcome.COMPILED_ALREADY, ensure())
        assertEquals(1, compiles)
    }

    @Test fun failuresStopAfterThreeAttemptsUntilTheNextInstall() {
        repeat(3) { assertEquals(AppCompilation.Outcome.FAILED, ensure { error("refused") }) }
        assertEquals(AppCompilation.Outcome.GAVE_UP, ensure())
        assertEquals(3, compiles)
        installedAt(2_000L)
        assertEquals(AppCompilation.Outcome.COMPILED, ensure())
    }

    @Test @Config(sdk = [29]) fun otherAndroidVersionsNeverCompile() {
        assertEquals(AppCompilation.Outcome.UNSUPPORTED, ensure())
        assertEquals(0, compiles)
    }

    @Test fun aSkippedCompileIsRetried() {
        assertEquals(AppCompilation.Outcome.NOT_COMPILED, ensure { false })
        assertEquals(AppCompilation.Outcome.COMPILED, ensure())
        assertEquals(2, compiles)
    }
}
