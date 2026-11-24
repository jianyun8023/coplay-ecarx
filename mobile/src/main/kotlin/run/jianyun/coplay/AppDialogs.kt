// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.graphics.drawable.StateListDrawable
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.widget.AbsListView
import android.widget.ArrayAdapter
import android.widget.CheckedTextView
import android.widget.GridView
import android.widget.TextView
import run.jianyun.coplay.ui.components.ActionButton
import run.jianyun.coplay.ui.components.CoPlayArtwork
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens
import run.jianyun.coplay.ui.components.applyCockpitAction
import run.jianyun.coplay.ui.home.HomeKit
import run.jianyun.coplay.ui.home.resolvePaletteFromContext
import run.jianyun.coplay.ui.home.wrapHomeMaterialContext
import run.jianyun.coplay.ui.tokens.CoPlayTokens as Tokens

internal interface AppAppearanceOwner { val currentAppNight: Boolean }

internal fun Context.appDialogContext(): Context {
    val night = (this as? AppAppearanceOwner)?.currentAppNight ?: resolveAppNightNow()
    val home = if (night) R.style.Theme_CoPlay_Home_Dark else R.style.Theme_CoPlay_Home_Light
    val dialog = if (night) R.style.Theme_CoPlay_Dialog_Dark else R.style.Theme_CoPlay_Dialog_Light
    return ContextThemeWrapper(this, home).apply {
        theme.applyStyle(dialog, true)
        theme.applyStyle(R.style.CoPlayDialogControls, true)
    }
}

internal fun Context.appDialogWidth(): Int =
    minOf(Tokens.dp(this, 860), (resources.displayMetrics.widthPixels * 0.88f).toInt())

internal fun AlertDialog.Builder.setChoiceTiles(
    labels: List<String>,
    icons: List<Int>,
    selected: Int,
    onSelected: (Int) -> Unit,
): AlertDialog.Builder {
    val themed = context
    val inset = Tokens.dp(themed, Tokens.Space.cardPaddingCompact)
    val gap = Tokens.dp(themed, Tokens.Touch.gap)
    val scale = themed.resources.configuration.fontScale.coerceAtLeast(1f)
    val tileWidth = Tokens.dp(themed, CoPlayUiTokens.SETTINGS_CHOICE_TEXT_MIN_WIDTH_DP) * scale + 2 * inset
    val grid = GridView(themed).apply {
        id = R.id.settingsChoiceGrid
        numColumns = if (themed.appDialogWidth() - 2 * inset >= 2 * tileWidth + gap) 2 else 1
        choiceMode = AbsListView.CHOICE_MODE_SINGLE
        horizontalSpacing = gap
        verticalSpacing = gap
        setPadding(inset, gap, inset, gap)
        clipToPadding = false
        adapter = DialogRows(themed, labels, checkable = true, icons = icons)
        setItemChecked(selected, true)
        setOnItemClickListener { _, _, position, _ -> onSelected(position) }
    }
    return setView(grid)
}

internal fun Context.appDialogBuilder(): AlertDialog.Builder = CockpitDialogBuilder(appDialogContext())

internal fun Context.appDialog(): Dialog {
    val themed = appDialogContext()
    return Dialog(themed, R.style.CoPlayDialogControls).apply {
        window?.setBackgroundDrawable(CoPlayArtwork.cardSurface(themed, themed.cockpitDialogPalette()))
    }
}

internal fun CoPlayActivity.dialogAction(
    label: String,
    primary: Boolean = false,
    onClick: () -> Unit,
): ActionButton {
    val kind = if (primary) ActionButton.Kind.PRIMARY else ActionButton.Kind.SECONDARY
    val colors = Tokens.Color.dashboard(CoPlayPalette.of(currentAppNight))
    return ActionButton(wrapHomeMaterialContext(this, colors), colors, kind).apply { bind(label, null, onClick = onClick) }
}

private fun Context.cockpitDialogPalette() = Tokens.Color.dashboard(resolvePaletteFromContext(this))

private class CockpitDialogBuilder(themed: Context) : AlertDialog.Builder(themed, R.style.CoPlayDialogControls) {
    private val palette = themed.cockpitDialogPalette()

    override fun setSingleChoiceItems(
        items: Array<out CharSequence>,
        checkedItem: Int,
        listener: DialogInterface.OnClickListener?,
    ): AlertDialog.Builder = super.setSingleChoiceItems(
        DialogRows(context, items.toList(), checkable = true), checkedItem, listener,
    )

    override fun setItems(items: Array<out CharSequence>, listener: DialogInterface.OnClickListener?): AlertDialog.Builder =
        super.setAdapter(DialogRows(context, items.toList(), checkable = false), listener)

    override fun create(): AlertDialog {
        val dialog = super.create()
        dialog.create()
        val window = dialog.window ?: return dialog
        val width = context.appDialogWidth()
        val inset = Tokens.dp(context, Tokens.Space.cardPaddingCompact)
        val gap = Tokens.dp(context, Tokens.Touch.gap)
        window.setBackgroundDrawable(CoPlayArtwork.cardSurface(context, palette))
        window.decorView.outlineProvider = ViewOutlineProvider.BACKGROUND
        window.decorView.clipToOutline = true
        window.setLayout(width, WRAP_CONTENT)

        val grid = dialog.findViewById<GridView>(R.id.settingsChoiceGrid)
        val list = dialog.listView
        list?.apply {
            divider = null
            dividerHeight = 0
            setPadding(paddingLeft, 0, paddingRight, 0)
        }
        (grid ?: list)?.apply {
            selector = CoPlaySurfaceViews.focusRingDrawable(context, palette, Tokens.Radius.tile)
            setDrawSelectorOnTop(true)
        }

        val positive = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
        val negative = dialog.getButton(DialogInterface.BUTTON_NEGATIVE)
        val neutral = dialog.getButton(DialogInterface.BUTTON_NEUTRAL)
        val visible = listOf(positive, negative, neutral).filterNotNull().filter { it.visibility == View.VISIBLE }
        (visible.firstOrNull()?.parent as? View)?.setPadding(inset, gap, inset, inset)
        if (positive in visible && negative in visible) {
            (positive.layoutParams as ViewGroup.MarginLayoutParams).apply { marginStart = gap }
            if (grid != null) {
                val buttonWidth = (width - 2 * inset - gap) / 2
                positive.minWidth = buttonWidth
                negative.minWidth = buttonWidth
            }
        }
        for (button in visible) {
            val kind = if (button == positive) ActionButton.Kind.PRIMARY else ActionButton.Kind.SECONDARY
            button.applyCockpitAction(palette, kind)
            button.typeface = HomeKit.semibold
            val minHeight = Tokens.dp(context, Tokens.Size.secondaryAction)
            button.minHeight = minHeight
            button.minimumHeight = minHeight
        }
        return dialog
    }
}

private class DialogRows(
    themed: Context,
    labels: List<CharSequence>,
    private val checkable: Boolean,
    private val icons: List<Int> = emptyList(),
) : ArrayAdapter<CharSequence>(themed, if (checkable) R.layout.coplay_dialog_choice else R.layout.coplay_dialog_item, labels) {
    private val palette = themed.cockpitDialogPalette()
    private val layout = if (checkable) R.layout.coplay_dialog_choice else R.layout.coplay_dialog_item

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val row = (convertView ?: LayoutInflater.from(context).inflate(layout, parent, false).also { view ->
            val text = view as TextView
            text.typeface = HomeKit.semibold
            text.textSize = Tokens.Type.vehicleLabel
            if (icons.isNotEmpty()) text.minHeight = Tokens.dp(context, CoPlayUiTokens.SETTINGS_ROW_MIN_HEIGHT_DP)
            text.compoundDrawablePadding = Tokens.dp(context, Tokens.Space.gapTiny)
            val surface = CoPlayArtwork.tileSurface(context, palette)
            text.background = if (text is CheckedTextView) StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_checked), CoPlayArtwork.tileSurface(context, palette, selected = true))
                addState(intArrayOf(), surface)
            } else surface
        }) as TextView
        row.text = getItem(position)
        val icon = icons.getOrNull(position)?.takeIf { it != 0 }?.let { context.getDrawable(it)?.mutate() }
        icon?.let {
            val size = Tokens.dp(context, Tokens.Icon.cardHeader)
            it.setBounds(0, 0, size, size)
            it.setTint(palette.accent)
        }
        row.setCompoundDrawablesRelative(icon, null, null, null)
        return row
    }
}
