// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay

/** Appearance (day/night) observation + render state, owned away from CoPlayActivity (C2 refactor). */
internal class AppearanceState {
    var appearanceObserverRemoval: (() -> Unit)? = null
    var resumed = false
    var renderPending = false
    var buttonFocusPending = false
}
