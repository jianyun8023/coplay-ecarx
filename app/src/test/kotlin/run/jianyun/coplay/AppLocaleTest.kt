package run.jianyun.coplay

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import android.view.View
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class AppLocaleTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val manager get() = context.getSystemService(LocaleManager::class.java)
    private val removedLanguages = listOf("ar", "ru", "es", "uk", "ja", "it")

    @Test fun pickerAndSystemSettingsShareTheSamePreference() {
        for (language in listOf(AppLocale.ENGLISH, AppLocale.TRADITIONAL_CHINESE)) {
            AppLocale.save(context, language)
            assertEquals(language, manager.applicationLocales.toLanguageTags())
            assertEquals(language, AppLocale.preference(context))
        }
        manager.applicationLocales = LocaleList.forLanguageTags("zh-CN")
        assertEquals(AppLocale.SIMPLIFIED_CHINESE, AppLocale.preference(context))
        assertSame(context, AppLocale.wrap(context))
        AppLocale.save(context, AppLocale.SYSTEM)
        assertTrue(manager.applicationLocales.isEmpty)
        assertEquals(AppLocale.SYSTEM, AppLocale.preference(context))
    }

    @Test fun oldPreferenceMigratesOnceAndCannotOverrideLaterSystemChanges() {
        val prefs = context.getSharedPreferences("coplay_settings", Context.MODE_PRIVATE)
        for ((legacy, later) in listOf("en" to "", "zh-TW" to "zh-HK")) {
            prefs.edit().clear().putString("app_language", legacy).commit()
            manager.applicationLocales = LocaleList.getEmptyLocaleList()
            AppLocale.wrap(context)
            assertEquals(legacy, manager.applicationLocales.toLanguageTags())

            manager.applicationLocales = LocaleList.forLanguageTags(later)
            AppLocale.wrap(context)
            assertEquals(legacy, later, manager.applicationLocales.toLanguageTags())
            val expected = if (later.isEmpty()) AppLocale.SYSTEM else AppLocale.TRADITIONAL_CHINESE
            assertEquals(legacy, expected, AppLocale.preference(context))
        }
    }

    @Test fun existingSystemChoiceWinsOverLegacyPreference() {
        context.getSharedPreferences("coplay_settings", Context.MODE_PRIVATE).edit()
            .putString("app_language", "en").commit()
        manager.applicationLocales = LocaleList.forLanguageTags("zh-CN")
        AppLocale.wrap(context)
        assertEquals(AppLocale.SIMPLIFIED_CHINESE, AppLocale.preference(context))
        assertEquals("zh-CN", manager.applicationLocales.toLanguageTags())
    }

    @Test @Config(sdk = [28, 32])
    fun olderAndroidWrapsEnglishAndReturnsToSystemWithoutChangingGlobalResources() {
        val original = context.resources.configuration.locales.toLanguageTags()
        AppLocale.save(context, AppLocale.ENGLISH)
        val wrapped = AppLocale.wrap(context)
        assertEquals(Locale.ENGLISH, wrapped.resources.configuration.locales[0])
        assertEquals(View.LAYOUT_DIRECTION_LTR, wrapped.resources.configuration.layoutDirection)
        assertEquals(original, context.resources.configuration.locales.toLanguageTags())
        AppLocale.save(context, AppLocale.SYSTEM)
        assertSame(context, AppLocale.wrap(context))
    }

    @Test fun chinesePlatformLocalesPreferScriptThenRegion() {
        val locales = mapOf(
            AppLocale.TRADITIONAL_CHINESE to listOf("zh-HK", "zh-MO", "zh-Hant-HK", "zh-Hant", "zh-Hant-CN"),
            AppLocale.SIMPLIFIED_CHINESE to listOf("zh-Hans-TW", "zh-Hans-HK", "zh-Hans-MO"),
        )
        for ((expected, tags) in locales) {
            for (tag in tags) {
                manager.applicationLocales = LocaleList.forLanguageTags(tag)
                assertEquals(tag, expected, AppLocale.preference(context))
            }
        }
    }

    @Test @Config(sdk = [28, 29, 30, 31, 32])
    fun traditionalChineseWrapsResourcesOnOlderAndroid() {
        AppLocale.save(context, AppLocale.TRADITIONAL_CHINESE)
        val wrapped = AppLocale.wrap(context)
        assertEquals("zh-TW", wrapped.resources.configuration.locales.toLanguageTags())
        assertEquals("應用程式語言", wrapped.getString(R.string.language_app_language))
        assertEquals("解析度", wrapped.getString(R.string.resolution))
    }

    @Test fun pickerContainsOnlySystemEnglishAndChineseVariants() {
        assertEquals(listOf("system", "en", "zh", "zh-TW"), AppLocale.ALL)
        assertEquals("English", AppLocale.displayName(context, AppLocale.ENGLISH))
        assertEquals("简体中文", AppLocale.displayName(context, AppLocale.SIMPLIFIED_CHINESE))
        assertEquals("繁體中文", AppLocale.displayName(context, AppLocale.TRADITIONAL_CHINESE))
        for (removed in removedLanguages) {
            assertThrows(IllegalArgumentException::class.java) { AppLocale.save(context, removed) }
        }
    }

    @Test fun removedPlatformLocalesReturnToSystemEvenAfterMigration() {
        val prefs = context.getSharedPreferences("coplay_settings", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("app_language_platform_migrated", true).commit()
        for (removed in removedLanguages) {
            manager.applicationLocales = LocaleList.forLanguageTags(removed)
            assertEquals(AppLocale.SYSTEM, AppLocale.preference(context))
            assertSame(context, AppLocale.wrap(context))
            assertTrue(manager.applicationLocales.isEmpty)
        }
    }

    @Test fun unsupportedLegacyPreferencesAreNeverMigrated() {
        val prefs = context.getSharedPreferences("coplay_settings", Context.MODE_PRIVATE)
        for (removed in removedLanguages) {
            prefs.edit().clear().putString("app_language", removed).commit()
            manager.applicationLocales = LocaleList.getEmptyLocaleList()
            AppLocale.wrap(context)
            assertTrue(manager.applicationLocales.isEmpty)
            assertEquals(AppLocale.SYSTEM, AppLocale.preference(context))
            assertFalse(prefs.contains("app_language"))
        }
    }

    @Test fun removedPlatformChoiceDoesNotResurrectAnOldSupportedPreference() {
        context.getSharedPreferences("coplay_settings", Context.MODE_PRIVATE).edit()
            .putString("app_language", AppLocale.TRADITIONAL_CHINESE).commit()
        manager.applicationLocales = LocaleList.forLanguageTags("ja")
        AppLocale.wrap(context)
        assertTrue(manager.applicationLocales.isEmpty)
        assertEquals(AppLocale.SYSTEM, AppLocale.preference(context))
    }

    @Test @Config(sdk = [28, 32])
    fun unsupportedLegacyPreferencesUseSystemWithoutChangingGlobalResources() {
        val original = context.resources.configuration.locales.toLanguageTags()
        val prefs = context.getSharedPreferences("coplay_settings", Context.MODE_PRIVATE)
        for (removed in removedLanguages) {
            prefs.edit().putString("app_language", removed).commit()
            assertEquals(AppLocale.SYSTEM, AppLocale.preference(context))
            assertSame(context, AppLocale.wrap(context))
            assertEquals(original, context.resources.configuration.locales.toLanguageTags())
        }
    }

    @Test @Config(sdk = [28, 32])
    fun systemDefaultKeepsLayoutDirectionAndTraditionalChineseResources() {
        AppLocale.save(context, AppLocale.SYSTEM)
        for (tag in listOf("ar", "zh-TW", "zh-HK", "zh-MO", "zh-Hant")) {
            val systemContext = context.createConfigurationContext(
                android.content.res.Configuration(context.resources.configuration).apply {
                    setLocale(Locale.forLanguageTag(tag))
                },
            )
            assertSame(tag, systemContext, AppLocale.wrap(systemContext))
            if (tag == "ar") {
                assertEquals(tag, View.LAYOUT_DIRECTION_RTL, systemContext.resources.configuration.layoutDirection)
            } else {
                assertEquals(tag, "應用程式語言", systemContext.getString(R.string.language_app_language))
            }
        }
    }
}
