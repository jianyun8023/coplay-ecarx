// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

internal class AppearanceState {
    var resumed = false
    var appearanceObserverRemoval: (() -> Unit)? = null
    var renderPending = false
    var buttonFocusPending = false
}
