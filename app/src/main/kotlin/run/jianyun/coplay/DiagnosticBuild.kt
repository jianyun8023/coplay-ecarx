// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

internal object DiagnosticBuild {
    val description = "version=${BuildConfig.VERSION_NAME} buildNumber=${BuildConfig.VERSION_CODE} revision=${BuildConfig.SOURCE_REVISION}"
    private val headerField = Regex(""" (version|buildNumber|versionCode|revision)=(\S+)""")
    private val shortRevision = Regex("[0-9a-f]{7,23}")

    fun relationToLog(header: String): String {
        val fields = headerField.findAll(header).associate { it.groupValues[1] to it.groupValues[2] }
        val version = fields["version"]
        val number = (fields["buildNumber"] ?: fields["versionCode"])?.toIntOrNull()
        if (version != null && version != BuildConfig.VERSION_NAME ||
            number != null && number != BuildConfig.VERSION_CODE
        ) return "different"

        val revision = fields["revision"]?.takeIf(shortRevision::matches)
        val current = BuildConfig.SOURCE_REVISION
        if (revision == null || current == "unknown") return "unknown"
        if (!current.startsWith(revision) && !revision.startsWith(current)) return "different"
        return if (version != null && number != null) "same" else "unknown"
    }
}
