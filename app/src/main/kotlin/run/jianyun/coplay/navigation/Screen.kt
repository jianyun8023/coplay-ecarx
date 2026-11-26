// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.navigation

import run.jianyun.coplay.SettingsCategory

internal sealed interface Screen {
    val id: String

    data object Home : Screen {
        override val id get() = "home"
    }
    data object Connection : Screen {
        override val id get() = "connection"
    }
    data object Setup : Screen {
        override val id get() = "setup"
    }
    data object Backup : Screen {
        override val id get() = "backup"
    }
    data object CarPlayStarting : Screen {
        override val id get() = "carplay-starting"
    }
    data object WirelessRecovery : Screen {
        override val id get() = "wireless-recovery"
    }
    data class Settings(val category: SettingsCategory) : Screen {
        override val id get() = "settings"
    }

    companion object {
        val intentIds: Set<String> = setOf("home", "settings", "connection", "setup", "wireless-recovery")

        fun fromRoute(routeId: String?, settingsCategory: SettingsCategory): Screen = when (routeId) {
            "home" -> Home
            "settings" -> Settings(settingsCategory)
            "connection" -> Connection
            "setup" -> Setup
            "backup" -> Backup
            "carplay-starting" -> CarPlayStarting
            "wireless-recovery" -> WirelessRecovery
            else -> Home
        }

        fun fromIntent(intentPage: String?, settingsCategory: SettingsCategory): Screen =
            if (intentPage in intentIds) fromRoute(intentPage, settingsCategory) else Home
    }
}
