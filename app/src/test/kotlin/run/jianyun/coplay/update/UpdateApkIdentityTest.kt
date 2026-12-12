package run.jianyun.coplay.update

import android.content.pm.PackageInfo
import android.content.pm.Signature
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UpdateApkIdentityTest {
    @Suppress("DEPRECATION")
    private fun info(packageName: String = "run.jianyun.coplay", versionCode: Int = 137, signature: String = "0a0b") =
        PackageInfo().apply {
            this.packageName = packageName
            this.versionCode = versionCode
            signatures = arrayOf(Signature(signature))
        }

    @Test fun acceptsANewerBuildOfThisAppWithTheSameSignature() {
        UpdateApkIdentity.check(info(), info(versionCode = 136), 136)
    }

    @Test fun refusesMismatchedPackagesSignaturesAndNonNewerBuilds() {
        val installed = info(versionCode = 136)
        val refused = listOf(
            info(signature = "0c0d") to "Downloaded update is not signed like this app",
            info(packageName = "com.example.other") to "Downloaded update is for another app",
            info(versionCode = 136) to "Downloaded update is not newer",
        )
        for ((archive, reason) in refused) {
            val error = assertThrows(reason, IOException::class.java) { UpdateApkIdentity.check(archive, installed, 136) }
            assertEquals(reason, error.message)
        }
    }
}
