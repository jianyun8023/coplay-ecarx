package run.jianyun.coplay

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.graphics.drawable.StateListDrawable
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckedTextView
import android.widget.GridView
import android.widget.LinearLayout
import android.widget.TextView
import run.jianyun.coplay.host.R
import run.jianyun.coplay.ui.components.ActionButton
import run.jianyun.coplay.ui.components.CoPlayArtwork
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens
import run.jianyun.coplay.ui.components.applyCockpitAction
import run.jianyun.coplay.ui.home.HomeKit
import run.jianyun.coplay.ui.home.resolvePaletteFromContext
import run.jianyun.coplay.ui.home.wrapHomeMaterialContext
import run.jianyun.coplay.ui.tokens.CoPlayTokens

internal interface AppAppearanceOwner {
    val currentAppNight: Boolean
}

private fun Context.dialogBase(): Context {
    val night = (this as? AppAppearanceOwner)?.currentAppNight ?: resolveAppNightNow()
    val cockpit = if (night) R.style.Theme_CoPlay_Home_Dark else R.style.Theme_CoPlay_Home_Light
    return ContextThemeWrapper(this, cockpit).apply {
        theme.applyStyle(if (night) R.style.Theme_CoPlay_Dialog_Dark else R.style.Theme_CoPlay_Dialog_Light, true)
    }
}

internal fun Context.appDialogContext(): Context = ContextThemeWrapper(dialogBase(), R.style.CoPlayDialogControls)

internal fun Context.appDialogWidth(): Int =
    CoPlayUiTokens.dp(this, 860).coerceAtMost((resources.displayMetrics.widthPixels * 0.88f).toInt())

private fun Context.dialogItems(items: Array<out CharSequence>, layout: Int, icons: List<Int>? = null) =
    object : ArrayAdapter<CharSequence>(this, layout, items) {
        val palette = CoPlayTokens.Color.dashboard(resolvePaletteFromContext(context))
        val iconSize = CoPlayTokens.dp(context, CoPlayTokens.Icon.cardHeader)

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = super.getView(position, convertView, parent) as TextView
            if (convertView == null) {
                val surface = CoPlayArtwork.tileSurface(context, palette)
                row.background = if (row is CheckedTextView) StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_checked), CoPlayArtwork.tileSurface(context, palette, selected = true))
                    addState(intArrayOf(), surface)
                } else surface
                row.typeface = HomeKit.semibold
                row.textSize = CoPlayTokens.Type.vehicleLabel
                if (icons != null) {
                    row.minHeight = CoPlayUiTokens.dp(context, CoPlayUiTokens.SETTINGS_ROW_MIN_HEIGHT_DP)
                    row.compoundDrawablePadding = CoPlayTokens.dp(context, CoPlayTokens.Space.gapTiny)
                }
            }
            if (icons != null) {
                val icon = context.getDrawable(icons[position])!!.mutate().apply {
                    setBounds(0, 0, iconSize, iconSize)
                    setTint(palette.accent)
                }
                row.setCompoundDrawablesRelative(icon, null, null, null)
            }
            return row
        }
    }

internal fun AlertDialog.Builder.setChoiceTiles(
    labels: List<String>, icons: List<Int>, selected: Int, onSelected: (Int) -> Unit,
): AlertDialog.Builder {
    val inset = CoPlayTokens.dp(context, CoPlayTokens.Space.cardPaddingCompact)
    val gap = CoPlayTokens.dp(context, CoPlayTokens.Touch.gap)
    val minTile = CoPlayUiTokens.dp(context, CoPlayUiTokens.SETTINGS_CHOICE_TEXT_MIN_WIDTH_DP) *
        context.resources.configuration.fontScale.coerceAtLeast(1f) + 2 * inset
    return setView(GridView(context).apply {
        id = R.id.settingsChoiceGrid
        numColumns = if (context.appDialogWidth() - 2 * inset >= 2 * minTile + gap) 2 else 1
        horizontalSpacing = gap
        verticalSpacing = gap
        setPaddingRelative(inset, gap, inset, gap)
        clipToPadding = false
        choiceMode = GridView.CHOICE_MODE_SINGLE
        adapter = context.dialogItems(labels.toTypedArray(), R.layout.coplay_dialog_choice, icons)
        setItemChecked(selected, true)
        setOnItemClickListener { _, _, position, _ -> onSelected(position) }
    })
}

internal fun Context.appDialogBuilder(): AlertDialog.Builder =
    object : AlertDialog.Builder(dialogBase(), R.style.CoPlayDialogControls) {
        override fun setSingleChoiceItems(
            items: Array<out CharSequence>, checked: Int, listener: DialogInterface.OnClickListener,
        ): AlertDialog.Builder =
            setSingleChoiceItems(context.dialogItems(items, R.layout.coplay_dialog_choice), checked, listener)

        override fun setItems(items: Array<out CharSequence>, listener: DialogInterface.OnClickListener): AlertDialog.Builder =
            setAdapter(context.dialogItems(items, R.layout.coplay_dialog_item), listener)

        override fun create(): AlertDialog = super.create().also { dialog ->
            dialog.create()
            val palette = CoPlayTokens.Color.dashboard(resolvePaletteFromContext(context))
            dialog.window?.setBackgroundDrawable(CoPlayArtwork.cardSurface(context, palette))
            dialog.window?.decorView?.let(CoPlayArtwork::clipToOutline)
            dialog.window?.setLayout(context.appDialogWidth(), ViewGroup.LayoutParams.WRAP_CONTENT)
            val inset = CoPlayTokens.dp(context, CoPlayTokens.Space.cardPaddingCompact)
            val gap = CoPlayTokens.dp(context, CoPlayTokens.Touch.gap)
            val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val negative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
            val bar = positive.parent as? LinearLayout
            bar?.setPaddingRelative(inset, gap, inset, inset)
            val choiceGrid = dialog.findViewById<GridView>(R.id.settingsChoiceGrid)
            if (positive.visibility == View.VISIBLE && negative.visibility == View.VISIBLE) {
                (positive.layoutParams as? LinearLayout.LayoutParams)?.marginStart = gap
                if (choiceGrid != null) {
                    val halfWidth = (context.appDialogWidth() - 2 * inset - gap) / 2
                    positive.minWidth = halfWidth
                    negative.minWidth = halfWidth
                }
            }
            for (which in listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)) {
                val button = dialog.getButton(which)
                if (button.visibility != View.VISIBLE) continue
                val kind = if (which == AlertDialog.BUTTON_POSITIVE) ActionButton.Kind.PRIMARY else ActionButton.Kind.SECONDARY
                button.applyCockpitAction(palette, kind)
                button.typeface = HomeKit.semibold
                button.minHeight = CoPlayTokens.dp(context, CoPlayTokens.Size.secondaryAction)
            }
            dialog.listView?.apply {
                setPaddingRelative(inset, 0, inset, 0)
                divider = null
            }
            (choiceGrid ?: dialog.listView)?.apply {
                selector = CoPlaySurfaceViews.focusRingDrawable(context, palette, CoPlayTokens.Radius.tile)
                setDrawSelectorOnTop(true)
            }
        }
    }

internal fun Context.appDialog(): Dialog = Dialog(dialogBase(), R.style.CoPlayDialogControls).apply {
    val palette = CoPlayTokens.Color.dashboard(resolvePaletteFromContext(context))
    window?.setBackgroundDrawable(CoPlayArtwork.cardSurface(context, palette))
}

internal fun CoPlayActivity.dialogAction(label: String, primary: Boolean = false, onClick: () -> Unit): ActionButton {
    val colors = CoPlayTokens.Color.dashboard(palette)
    val kind = if (primary) ActionButton.Kind.PRIMARY else ActionButton.Kind.SECONDARY
    return ActionButton(wrapHomeMaterialContext(this, colors), colors, kind).apply {
        text = label
        setOnClickListener { onClick() }
    }
}
