// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.navigation

import run.jianyun.coplay.SettingsCategory

internal class AppCoordinator {
    var screen: Screen = Screen.Home
        private set

    var settingsCategory: SettingsCategory = SettingsCategory.CONNECTION
        private set

    val pageId: String get() = screen.id

    fun restoreFrom(savedPage: String?, savedCategory: SettingsCategory?) {
        settingsCategory = savedCategory ?: SettingsCategory.CONNECTION
        screen = Screen.fromRoute(savedPage, settingsCategory)
    }

    fun screenForIntent(intentPage: String?): Screen {
        val next = Screen.fromIntent(intentPage, settingsCategory)
        apply(next)
        return next
    }

    fun navigate(next: Screen) = apply(next)

    fun openSettings(category: SettingsCategory) = apply(Screen.Settings(category))

    fun updateSettingsCategory(category: SettingsCategory) {
        settingsCategory = category
        if (screen is Screen.Settings) screen = Screen.Settings(category)
    }

    fun toHome() = apply(Screen.Home)

    private fun apply(next: Screen) {
        if (next is Screen.Settings) settingsCategory = next.category
        screen = next
    }
}
