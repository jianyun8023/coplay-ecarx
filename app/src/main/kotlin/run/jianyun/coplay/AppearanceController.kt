// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.os.Build
import android.os.Looper
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.WindowInsetsControllerCompat
import run.jianyun.coplay.ui.theme.CoPlayTheme
import run.jianyun.coplay.ui.tokens.CoPlayTokens

internal fun CoPlayActivity.startAppearanceUpdates() {
    appearanceState.resumed = true
    appearanceState.appearanceObserverRemoval?.invoke()
    val sync = Runnable { if (appearanceState.resumed) checkForAppearanceChange() }
    appearanceState.appearanceObserverRemoval = AppAppearanceRuntime.observeHost {
        if (Looper.myLooper() === handler.looper) sync.run() else handler.post(sync)
    }
    handler.removeCallbacks(appearancePoll)
    handler.post(appearancePoll)
    applyPendingAppearanceRender()
}

internal fun CoPlayActivity.checkForAppearanceChange() {
    if (refreshAppearance()) requestAppearanceRender()
}

internal fun CoPlayActivity.requestAppearanceRender(focusAppearanceButton: Boolean = false) {
    val state = appearanceState
    state.renderPending = true
    if (focusAppearanceButton) state.buttonFocusPending = true
    if (!state.resumed || shouldDeferAppearanceRender(windowLearning != null, WheelKeyService.isLearning())) return

    val focus = CoPlayActivity.APPEARANCE_BUTTON_TAG.takeIf { state.buttonFocusPending }
    state.buttonFocusPending = false
    state.renderPending = false
    render(appearanceOnly = true, preferredFocusTag = focus)
}

internal fun CoPlayActivity.applyPendingAppearanceRender() {
    if (appearanceState.renderPending) handler.post {
        if (appearanceState.renderPending) requestAppearanceRender()
    }
}

internal fun CoPlayActivity.refreshAppearance(): Boolean {
    val colors = CoPlayTheme.colors(this)
    val night = colors === CoPlayPalette.DARK
    val next = if (usesSettingsLayout) CoPlayTokens.Color.settings(colors) else colors
    val changed = appNight != night || palette !== next
    palette = next
    appNight = night
    return changed
}

internal fun CoPlayActivity.rememberLaunchAppearance() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val light = AirPlayPersistence.loadAppAppearance(this) == AppAppearance.LIGHT
        splashScreen.setSplashScreenTheme(if (light) R.style.Theme_CoPlay_Light else R.style.Theme_CoPlay)
    }
}

internal fun CoPlayActivity.applyWindowAppearance() {
    window.setBackgroundDrawable(palette.background.toDrawable())
    window.statusBarColor = palette.systemBar
    window.navigationBarColor = palette.systemBar
    WindowInsetsControllerCompat(window, window.decorView).apply {
        isAppearanceLightStatusBars = palette.systemBarIconsAreDark
        isAppearanceLightNavigationBars = palette.systemBarIconsAreDark
    }
    applyFullscreenMode()
}
