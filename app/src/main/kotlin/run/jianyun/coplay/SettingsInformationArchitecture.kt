// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

internal enum class SettingsCategory {
    OVERVIEW,
    CONNECTION,
    DISPLAY,
    AUDIO,
    NAVIGATION,
    VEHICLE,
    LANGUAGE,
    DIAGNOSTICS,
    ADVANCED,
    ABOUT,
}

internal enum class SettingsSection {
    CARPLAY_CONTROLS,
    WHEEL_KEYS,
    CONNECTION_SETUP,
    DIAGNOSTICS,
    AUTOMATIC_CONNECTION,
    DISPLAY_AND_PERFORMANCE,
    EXPERIMENTAL_DISPLAY,
    ECARX_CLUSTER_DISPLAY,
    ADVANCED_MEDIA,
    MEDIA_OUTPUT,
    CAR_BUTTON,
    AUDIO_ROUTING,
    AUTHENTICATION,
    MFI_IDENTITY,
    NAVIGATION_WHEEL,
    LOCATION,
    LAUNCHER_BUBBLE,
    PERMISSIONS_AND_HELP,
    LANGUAGE,
}

internal object SettingsInformationArchitecture {
    val primaryCategories = listOf(
        SettingsCategory.CONNECTION,
        SettingsCategory.NAVIGATION,
        SettingsCategory.DISPLAY,
        SettingsCategory.AUDIO,
        SettingsCategory.VEHICLE,
        SettingsCategory.ABOUT,
    )

    val sectionsByCategory: Map<SettingsCategory, Set<SettingsSection>> = mapOf(
        SettingsCategory.OVERVIEW to emptySet(),
        SettingsCategory.CONNECTION to setOf(
            SettingsSection.CONNECTION_SETUP,
            SettingsSection.AUTOMATIC_CONNECTION,
            SettingsSection.PERMISSIONS_AND_HELP,
        ),
        SettingsCategory.DISPLAY to setOf(SettingsSection.DISPLAY_AND_PERFORMANCE),
        SettingsCategory.AUDIO to setOf(SettingsSection.MEDIA_OUTPUT, SettingsSection.AUDIO_ROUTING),
        SettingsCategory.NAVIGATION to setOf(SettingsSection.LOCATION, SettingsSection.ECARX_CLUSTER_DISPLAY),
        SettingsCategory.VEHICLE to setOf(
            SettingsSection.CARPLAY_CONTROLS,
            SettingsSection.WHEEL_KEYS,
            SettingsSection.CAR_BUTTON,
        ),
        SettingsCategory.LANGUAGE to emptySet(),
        SettingsCategory.DIAGNOSTICS to emptySet(),
        SettingsCategory.ADVANCED to setOf(
            SettingsSection.LAUNCHER_BUBBLE,
            SettingsSection.AUTHENTICATION,
            SettingsSection.EXPERIMENTAL_DISPLAY,
            SettingsSection.ADVANCED_MEDIA,
            SettingsSection.NAVIGATION_WHEEL,
        ),
        SettingsCategory.ABOUT to setOf(
            SettingsSection.LANGUAGE,
            SettingsSection.MFI_IDENTITY,
            SettingsSection.DIAGNOSTICS,
        ),
    )
}
