package run.jianyun.coplay.media

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class MicrophoneCaptureNativeTest : MicrophoneCaptureContract()
