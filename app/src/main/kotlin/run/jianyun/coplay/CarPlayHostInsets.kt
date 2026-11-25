package run.jianyun.coplay

import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat

internal fun carPlayHostContentInsets(
    insets: WindowInsetsCompat,
    hideTop: Boolean,
    hideBottom: Boolean,
): Insets {
    var safe = insets.getInsets(WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
    if (!hideTop) safe = Insets.max(safe,
        insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars()))
    if (!hideBottom) safe = Insets.max(safe,
        insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.navigationBars()))
    return safe
}
