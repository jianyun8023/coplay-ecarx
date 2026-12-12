package run.jianyun.coplay

import android.content.res.Configuration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class NightModeResourcesTest {
    private fun context(tag: String) = RuntimeEnvironment.getApplication().let { base ->
        base.createConfigurationContext(Configuration(base.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(tag))
        })
    }

    @Test fun customSettingsFollowEverySupportedResourceLocale() {
        val expected = listOf(
            Triple("en", "Transition delay", "2 s"),
            Triple("zh-CN", "切换延迟", "2 秒"),
            Triple("zh-TW", "切換延遲", "2 秒"),
        )
        for ((tag, title, summary) in expected) {
            val c = context(tag)
            assertEquals(tag, title, c.getString(R.string.ambient_delay_title))
            assertEquals(tag, summary, c.getString(R.string.ambient_delay_summary, 2))
            assertTrue(tag, c.getString(R.string.carplay_night_time_note).isNotBlank())
            assertEquals(tag, "30 lux", c.getString(R.string.ambient_light_threshold_summary, 30))
        }
    }

    @Test fun removedResourceLocalesFallBackToEnglish() {
        for (tag in listOf("ar", "ru", "es", "uk", "ja", "it")) {
            assertEquals(tag, "Transition delay", context(tag).getString(R.string.ambient_delay_title))
        }
    }
}
