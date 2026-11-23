package run.jianyun.coplay

import run.jianyun.coplay.orchestration.HostFailureState
import org.robolectric.util.ReflectionHelpers

internal fun CarPlayHostActivity.testFailureState(): HostFailureState =
    ReflectionHelpers.getField(this, "failureState")
