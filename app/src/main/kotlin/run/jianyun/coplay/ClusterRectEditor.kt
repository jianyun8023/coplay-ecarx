// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import run.jianyun.coplay.airplay.CarPlayClusterDisplay
import run.jianyun.coplay.airplay.SafeAreaRect
import run.jianyun.coplay.ui.components.ActionButton
import run.jianyun.coplay.ui.components.CoPlayArtwork

private val AMAP_CLUSTER_SAFE_AREA = SafeAreaRect(682, 274, 1238, 620)

internal fun clusterRectSummary(titleId: Int, rect: SafeAreaRect?): Int = when {
    titleId == R.string.settings_ecarx_cluster_safe_area && rect == null ->
        R.string.settings_cluster_safe_area_standard
    titleId == R.string.settings_ecarx_cluster_safe_area && rect == AMAP_CLUSTER_SAFE_AREA ->
        R.string.settings_cluster_safe_area_amap
    rect == null -> R.string.settings_ecarx_cluster_safe_area_default
    else -> R.string.settings_ecarx_cluster_safe_area_custom
}

internal fun CoPlayActivity.openClusterSafeAreaEditor(setting: Button) {
    val (width, height) = EcarxClusterSession.WIDTH to EcarxClusterSession.HEIGHT
    val default = CarPlayClusterDisplay.ECARX_SAFE_AREA.run {
        SafeAreaRect(left, top, width - right, height - bottom)
    }
    openClusterRectEditor(setting, R.string.settings_ecarx_cluster_safe_area,
        R.string.settings_ecarx_cluster_safe_area_description,
        default, AirPlayPersistence.loadClusterSafeAreaRect(this)) { rect ->
        if (rect == null) AirPlayPersistence.clearClusterSafeAreaRect(this)
        else AirPlayPersistence.saveClusterSafeAreaRect(this, rect)
        markReconnectNeeded()
    }
}

internal fun CoPlayActivity.openClusterJunctionLayoutEditor(setting: Button) {
    openClusterRectEditor(setting, R.string.settings_cluster_junction_layout,
        R.string.settings_cluster_junction_layout_description, DEFAULT_CLUSTER_JUNCTION_RECT,
        AirPlayPersistence.loadClusterJunctionRect(this), getDrawable(R.drawable.cluster_junction_example)) {
        AirPlayPersistence.saveClusterJunctionRect(this, it)
    }
}

private fun CoPlayActivity.openClusterRectEditor(
    setting: Button,
    titleId: Int,
    descriptionId: Int,
    default: SafeAreaRect,
    saved: SafeAreaRect?,
    example: Drawable? = null,
    save: (SafeAreaRect?) -> Unit,
) {
    clusterSafeAreaDialog?.dismiss()
    val (sourceWidth, sourceHeight) = EcarxClusterSession.WIDTH to EcarxClusterSession.HEIGHT
    var draft = saved
    val editor = SafeAreaEditorView(this, palette, example).apply {
        setBackgroundResource(R.drawable.cluster_safe_area_background)
        setRect(saved ?: default, sourceWidth, sourceHeight)
    }
    val dialog = appDialog()
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val blockGap = dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP)
    val controlGap = dp(CoPlayActivity.CONTROL_GAP_DP)
    val content = column().apply { setPadding(blockGap, blockGap, blockGap, blockGap) }
    val title = getString(titleId)
    content.addView(label(title, 20, TEXT, bold = true))
    content.addView(label(getString(descriptionId), 14, MUTED),
        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(CoPlayActivity.NOTE_ATTACH_GAP_DP) })

    val preview = object : FrameLayout(this) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val fittedWidth = minOf(measuredWidth, measuredHeight * sourceWidth / sourceHeight)
            val fittedHeight = fittedWidth * sourceHeight / sourceWidth
            editor.measure(MeasureSpec.makeMeasureSpec(fittedWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(fittedHeight, MeasureSpec.EXACTLY))
        }
    }
    preview.addView(editor, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
    content.addView(preview, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
        topMargin = blockGap
        bottomMargin = blockGap
    })
    if (titleId == R.string.settings_ecarx_cluster_safe_area) {
        val presets = row()
        val buttons = mutableMapOf<SafeAreaRect?, ActionButton>()
        fun select(rect: SafeAreaRect?) {
            draft = rect
            for ((preset, button) in buttons) {
                val selected = preset == rect
                button.isSelected = selected
                button.background = CoPlayArtwork.settingsRowSurface(this, palette, selected)
                button.setTextColor(if (selected) ACCENT else TEXT)
                button.iconTint = ColorStateList.valueOf(button.currentTextColor)
                button.icon = if (selected) getDrawable(R.drawable.ic_cp_check) else null
            }
        }
        for (rect in listOf(null, AMAP_CLUSTER_SAFE_AREA)) {
            val button = dialogAction(getString(clusterRectSummary(titleId, rect))) {
                editor.setRect(rect ?: default, sourceWidth, sourceHeight)
                select(rect)
            }
            buttons[rect] = button
            presets.addView(button, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply {
                if (presets.childCount > 0) marginStart = controlGap
            })
        }
        editor.onRectChanged = { rect ->
            val next = rect.takeUnless { it == default }
            if (draft in buttons || next in buttons) select(next) else draft = next
        }
        select(saved)
        content.addView(presets, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    } else {
        editor.onRectChanged = { draft = it }
        content.addView(dialogAction(getString(R.string.reset)) {
            editor.setRect(default, sourceWidth, sourceHeight)
            draft = null
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    val actions = row()
    actions.addView(dialogAction(getString(R.string.cancel)) { dialog.dismiss() }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
    actions.addView(dialogAction(getString(R.string.save), primary = true) {
        if (draft != saved) save(draft)
        setting.text = title + VALUE_SEPARATOR + getString(clusterRectSummary(titleId, draft))
        dialog.dismiss()
    }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = controlGap })
    content.addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = controlGap })

    dialog.setContentView(content, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    dialog.setOnDismissListener {
        editor.onRectChanged = null
        if (clusterSafeAreaDialog === dialog) clusterSafeAreaDialog = null
    }
    clusterSafeAreaDialog = dialog
    dialog.show()
    val metrics = resources.displayMetrics
    val dialogWidth = if (isCompactLayout) metrics.widthPixels else (metrics.widthPixels * 0.90).toInt()
    val dialogHeight = if (isCompactLayout) metrics.heightPixels else (metrics.heightPixels * 0.85).toInt()
    dialog.window?.setLayout(dialogWidth, dialogHeight)
}
