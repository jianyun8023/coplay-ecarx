package run.jianyun.coplay.ui.components

import android.graphics.Typeface
import android.os.Build
import android.util.TypedValue
import android.widget.TextView

/** Type roles for the driver-facing large-text surfaces; legacy screens keep their own sizes. */
internal enum class AutomotiveText(val sp: Float, val weight: Int, val lineHeight: Float) {
    PAGE_TITLE(36f, 700, 1.2f),
    SECTION_TITLE(30f, 600, 1.25f),
    ACTION(28f, 600, 1.25f),
    ROW_TITLE(28f, 600, 1.25f),
    CATEGORY(26f, 600, 1.25f),
    CURRENT_VALUE(24f, 500, 1.25f),
    BODY(22f, 400, 1.4f),
    STATUS(22f, 600, 1.25f),
    DETAIL(20f, 400, 1.4f),
}

internal fun TextView.applyAutomotiveText(role: AutomotiveText) {
    setTextSize(TypedValue.COMPLEX_UNIT_SP, role.sp)
    typeface = when {
        role.weight >= 700 -> Typeface.create("sans-serif", Typeface.BOLD)
        role.weight >= 500 -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
        else -> Typeface.create("sans-serif", Typeface.NORMAL)
    }
    if (Build.VERSION.SDK_INT >= 28) isFallbackLineSpacing = true
    setLineSpacing((textSize * role.lineHeight - paint.fontSpacing).coerceAtLeast(0f), 1f)
}
