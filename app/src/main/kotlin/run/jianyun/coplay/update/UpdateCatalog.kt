package run.jianyun.coplay.update

import org.json.JSONObject

internal data class UpdateRelease(
    val tagName: String,
    val apkName: String,
    val apkUrl: String,
    val checksumsUrl: String,
    val notes: String = "",
)

internal object UpdateCatalog {
    internal const val REPOSITORY = "https://github.com/jianyun8023/coplay-ecarx"
    internal const val MANIFEST_FILE = "coplay-update.json"
    internal const val MANIFEST_URL = "$REPOSITORY/releases/latest/download/$MANIFEST_FILE"
    internal const val CHECKSUMS_FILE = "SHA256SUMS.txt"
    internal const val MAXIMUM_NOTES_CHARS = 4000
    private val TAG = Regex("v\\d{1,9}")
    private val APK_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]*\\.apk")

    internal val ABIS = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
    internal const val DEFAULT_ABI = "arm64-v8a"

    internal fun manifestUrl(tag: String) = "$REPOSITORY/releases/download/$tag/$MANIFEST_FILE"

    internal fun platformAbi(supportedAbis: List<String>): String =
        supportedAbis.firstOrNull { it in ABIS } ?: DEFAULT_ABI

    internal fun parse(json: String, abi: String = DEFAULT_ABI): UpdateRelease? {
        val manifest = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val tag = manifest.optString("tag")
        val apkName = apkNameFor(manifest, abi)
        if (!TAG.matches(tag) || apkName == null || !APK_NAME.matches(apkName)) return null
        val notes = UpdateNotes.plain(manifest.optString("notes")).let {
            if (it.length > MAXIMUM_NOTES_CHARS) it.take(MAXIMUM_NOTES_CHARS).trimEnd() + "…" else it
        }
        val base = "$REPOSITORY/releases/download/$tag/"
        return UpdateRelease(tag, apkName, base + apkName, base + CHECKSUMS_FILE, notes)
    }

    private fun apkNameFor(manifest: JSONObject, abi: String): String? {
        val apks = manifest.optJSONObject("apks")
        apks?.optString(abi)?.takeIf { it.isNotEmpty() }?.let { return it }
        return manifest.optString("apk").takeIf { it.isNotEmpty() }
            ?: apks?.optString(DEFAULT_ABI)?.takeIf { it.isNotEmpty() }
    }
}
