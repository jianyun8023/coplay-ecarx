package run.jianyun.coplay.update

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UpdateCatalogTest {
    private fun manifest(tag: String = "v137", apk: String = "CoPlay-v137-release.apk", notes: String = "- Fix reconnect") =
        JSONObject().put("tag", tag).put("apk", apk).put("notes", notes).toString()

    @Test
    fun buildsGithubUrlsFromTheTag() {
        val release = UpdateCatalog.parse(manifest())!!
        assertEquals("v137", release.tagName)
        assertEquals("CoPlay-v137-release.apk", release.apkName)
        assertEquals("https://github.com/jianyun8023/coplay-ecarx/releases/download/v137/CoPlay-v137-release.apk", release.apkUrl)
        assertEquals("https://github.com/jianyun8023/coplay-ecarx/releases/download/v137/SHA256SUMS.txt", release.checksumsUrl)
        assertEquals("• Fix reconnect", release.notes)
    }

    @Test
    fun manifestIsReadFromTheLatestReleaseOnGithub() {
        assertEquals("https://github.com/jianyun8023/coplay-ecarx/releases/latest/download/coplay-update.json", UpdateCatalog.MANIFEST_URL)
        assertEquals("https://github.com/jianyun8023/coplay-ecarx/releases/download/v143/coplay-update.json", UpdateCatalog.manifestUrl("v143"))
    }

    @Test
    fun missingNotesAreEmptyAndLongNotesAreCut() {
        assertEquals("", UpdateCatalog.parse(JSONObject().put("tag", "v137").put("apk", "a.apk").toString())!!.notes)
        val long = UpdateCatalog.parse(manifest(notes = "x".repeat(UpdateCatalog.MAXIMUM_NOTES_CHARS + 50)))!!.notes
        assertEquals(UpdateCatalog.MAXIMUM_NOTES_CHARS + 1, long.length)
        assertTrue(long.endsWith("…"))
    }

    @Test
    fun refusesTagsThatAreNotABuildNumber() {
        for (tag in listOf("", "137", "v0.2.22", "v137/../../x", "v137?x", "latest")) {
            assertNull(tag, UpdateCatalog.parse(manifest(tag = tag)))
        }
    }

    @Test
    fun refusesAnApkNameThatLeavesTheDownloadFolder() {
        for (name in listOf("", "../../evil.apk", "..\\evil.apk", "/data/evil.apk", "sub/evil.apk", ".apk", "evil.apk\u0000.txt.apk")) {
            assertNull(name, UpdateCatalog.parse(manifest(apk = name)))
        }
    }

    @Test
    fun refusesSomethingThatIsNotAManifest() {
        assertNull(UpdateCatalog.parse("[]"))
        assertNull(UpdateCatalog.parse("<html>rate limited</html>"))
    }

    @Test
    fun deviceAbiSelectsItsPackageOrFallsBackToTheTopLevelApk() {
        val apks = JSONObject()
            .put("arm64-v8a", "CoPlay-v149-arm64-v8a-release.apk")
            .put("armeabi-v7a", "CoPlay-v149-armeabi-v7a-release.apk")
            .put("x86_64", "CoPlay-v149-x86_64-release.apk")
        val json = JSONObject(manifest(tag = "v149", apk = "fallback.apk")).put("apks", apks).toString()
        for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86_64")) {
            val release = checkNotNull(UpdateCatalog.parse(json, abi)) { abi }
            val name = "CoPlay-v149-$abi-release.apk"
            assertEquals(abi, name, release.apkName)
            assertEquals(abi, "https://github.com/jianyun8023/coplay-ecarx/releases/download/v149/$name", release.apkUrl)
        }
        assertEquals("fallback.apk", UpdateCatalog.parse(json, "x86")!!.apkName)
        assertEquals("CoPlay-v137-release.apk", UpdateCatalog.parse(manifest(), "x86_64")!!.apkName)
    }

    @Test
    fun refusesAnUnsafePerAbiNameEvenIfTheTopLevelApkIsSafe() {
        val json = JSONObject()
            .put("tag", "v149")
            .put("apk", "CoPlay-v149-arm64-v8a-release.apk")
            .put("apks", JSONObject().put("x86_64", "../../evil.apk"))
            .toString()
        assertNull(UpdateCatalog.parse(json, "x86_64"))
    }

    @Test
    fun platformAbiPicksTheFirstShippedAbiInDeviceOrder() {
        assertEquals("arm64-v8a", UpdateCatalog.platformAbi(listOf("arm64-v8a", "armeabi-v7a")))
        assertEquals("x86_64", UpdateCatalog.platformAbi(listOf("x86_64", "x86")))
        assertEquals("armeabi-v7a", UpdateCatalog.platformAbi(listOf("armeabi-v7a", "armeabi")))
        assertEquals("arm64-v8a", UpdateCatalog.platformAbi(listOf("riscv64")))
        assertEquals("arm64-v8a", UpdateCatalog.platformAbi(emptyList()))
    }
}
