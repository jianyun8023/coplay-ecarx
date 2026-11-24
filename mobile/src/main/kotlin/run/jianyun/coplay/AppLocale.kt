// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import run.jianyun.coplay.storage.PreferenceFiles
import java.util.Locale

object AppLocale {
    const val SYSTEM = "system"
    const val ENGLISH = "en"
    const val SIMPLIFIED_CHINESE = "zh"
    const val TRADITIONAL_CHINESE = "zh-TW"
    val ALL = listOf(SYSTEM, ENGLISH, SIMPLIFIED_CHINESE, TRADITIONAL_CHINESE)

    private const val LANGUAGE = "app_language"
    private const val PLATFORM_MIGRATED = "app_language_platform_migrated"

    fun preference(context: Context): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val locales = context.getSystemService(LocaleManager::class.java).applicationLocales
            return platformLanguage(locales[0])
        }
        return storedLanguage(settings(context))
    }

    fun save(context: Context, language: String) {
        require(language in ALL) { "Unsupported app language: $language" }
        val settings = settings(context)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            settings.edit().putString(LANGUAGE, language).apply()
            return
        }

        val manager = context.getSystemService(LocaleManager::class.java)
        manager.applicationLocales = localeFor(language)?.let { LocaleList(it) }
            ?: LocaleList.getEmptyLocaleList()
        finishMigration(settings)
    }

    fun wrap(context: Context): Context {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            val locale = localeFor(preference(context)) ?: return context
            return context.createConfigurationContext(configurationFor(context.resources, locale))
        }

        val manager = context.getSystemService(LocaleManager::class.java)
        val platformLocales = manager.applicationLocales
        val settings = settings(context)
        if (!settings.getBoolean(PLATFORM_MIGRATED, false)) {
            if (platformLocales.isEmpty) {
                localeFor(storedLanguage(settings))?.let { manager.applicationLocales = LocaleList(it) }
            }
            finishMigration(settings)
        }
        if (!platformLocales.isEmpty && platformLanguage(platformLocales[0]) == SYSTEM) {
            manager.applicationLocales = LocaleList.getEmptyLocaleList()
        }
        return context
    }

    @Suppress("DEPRECATION")
    fun enforce(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return false
        val resources = context.resources
        val locale = localeFor(preference(context)) ?: Resources.getSystem().configuration.locales[0]
        if (locale == null || resources.configuration.locales[0] == locale) return false
        resources.updateConfiguration(configurationFor(resources, locale), resources.displayMetrics)
        return true
    }

    fun showPicker(activity: Activity) {
        val activeLanguage = preference(activity)
        var pendingLanguage = activeLanguage
        val names = ALL.map { displayName(activity, it) }.toTypedArray()
        activity.appDialogBuilder()
            .setTitle(R.string.language_app_language)
            .setSingleChoiceItems(names, ALL.indexOf(activeLanguage)) { _, index ->
                pendingLanguage = ALL[index]
            }
            .setPositiveButton(R.string.language_apply) { _, _ ->
                if (pendingLanguage != preference(activity)) {
                    save(activity, pendingLanguage)
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) activity.recreate()
                }
            }
            .setNegativeButton(R.string.common_cancel, null)
            .show()
    }

    fun displayName(context: Context, language: String): String = when (language) {
        SYSTEM -> context.getString(R.string.language_system_default)
        ENGLISH -> "English"
        SIMPLIFIED_CHINESE -> "简体中文"
        TRADITIONAL_CHINESE -> "繁體中文"
        else -> language
    }

    private fun settings(context: Context) =
        context.getSharedPreferences(PreferenceFiles.SETTINGS, Context.MODE_PRIVATE)

    private fun storedLanguage(settings: SharedPreferences): String {
        val language = settings.getString(LANGUAGE, SYSTEM)
        return if (language != null && language in ALL) language else SYSTEM
    }

    private fun finishMigration(settings: SharedPreferences) {
        settings.edit().putBoolean(PLATFORM_MIGRATED, true).remove(LANGUAGE).apply()
    }

    private fun localeFor(language: String): Locale? = when (language) {
        ENGLISH -> Locale.ENGLISH
        SIMPLIFIED_CHINESE -> Locale.SIMPLIFIED_CHINESE
        TRADITIONAL_CHINESE -> Locale.TRADITIONAL_CHINESE
        else -> null
    }

    private fun platformLanguage(locale: Locale?): String = when (locale?.language) {
        "en" -> ENGLISH
        "zh" -> when (locale.script) {
            "Hant" -> TRADITIONAL_CHINESE
            "Hans" -> SIMPLIFIED_CHINESE
            else -> when (locale.country) {
                "TW", "HK", "MO" -> TRADITIONAL_CHINESE
                else -> SIMPLIFIED_CHINESE
            }
        }
        else -> SYSTEM
    }

    private fun configurationFor(resources: Resources, locale: Locale) =
        Configuration(resources.configuration).apply {
            setLocale(locale)
            setLayoutDirection(locale)
        }
}
