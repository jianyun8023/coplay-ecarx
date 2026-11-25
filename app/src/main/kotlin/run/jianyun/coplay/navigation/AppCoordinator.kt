// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.navigation

import run.jianyun.coplay.SettingsCategory

/**
 * Single owner of navigation state (C2 P4): the current [Screen] plus the retained settings category.
 * All page/settingsCategory changes flow through here; the Activity only reads [pageId]/[settingsCategory]
 * to render. Back-navigation decisions are supplied by CoPlayBackPolicy (kept pure and unit-tested).
 */
internal class AppCoordinator {
    var screen: Screen = Screen.Home
        private set

    /** Retained separately from [screen] because the old `settingsCategory` outlived leaving Settings. */
    var settingsCategory: SettingsCategory = SettingsCategory.CONNECTION
        private set

    val pageId: String get() = screen.id

    /** Restore from saved state; null saved page means a fresh launch (caller then applies the Intent). */
    fun restoreFrom(savedPage: String?, savedCategory: SettingsCategory?) {
        settingsCategory = savedCategory ?: SettingsCategory.CONNECTION
        screen = Screen.fromRoute(savedPage, settingsCategory)
    }

    /** Resolve the launch screen for a fresh start from an external Intent's page extra. */
    fun screenForIntent(intentPage: String?): Screen {
        val next = Screen.fromIntent(intentPage, settingsCategory)
        apply(next)
        return next
    }

    fun navigate(next: Screen) = apply(next)

    fun openSettings(category: SettingsCategory) = apply(Screen.Settings(category))

    /** Update the retained category without forcing a page change (only reflects if already on Settings). */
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
