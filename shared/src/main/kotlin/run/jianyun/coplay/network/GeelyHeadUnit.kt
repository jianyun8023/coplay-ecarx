package run.jianyun.coplay.network

import android.os.Build

object GeelyHeadUnit {

    private val identifiers: List<String>
        get() = runCatching {
            listOf(Build.PRODUCT, Build.DEVICE, Build.MODEL, Build.MANUFACTURER, Build.BRAND)
                .map { it.lowercase() }
        }.getOrDefault(emptyList())

    private const val PRODUCT = "geely_fx11"

    private const val MODEL = "cs11_a4"

    val detected: Boolean = identifiers.any { id ->
        id == PRODUCT || id == MODEL || id.contains("geely") || id.contains("lynk")
    }
}
