// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.StateListDrawable
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.widget.AbsListView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckedTextView
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import run.jianyun.coplay.ui.components.ActionButton
import run.jianyun.coplay.ui.components.CoPlayArtwork
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.tokens.CoPlayUiTokens
import run.jianyun.coplay.ui.components.applyCockpitAction
import run.jianyun.coplay.ui.components.requireDrawable
import run.jianyun.coplay.ui.home.HomeKit
import run.jianyun.coplay.ui.home.resolvePaletteFromContext
import run.jianyun.coplay.ui.theme.wrapHomeMaterialContext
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
    minOf(Tokens.dp(this, Tokens.Dialog.maxWidth), (resources.displayMetrics.widthPixels * Tokens.Dialog.viewportFraction).toInt())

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
    val colors = Tokens.Color.settings(CoPlayPalette.of(currentAppNight))
    return ActionButton(wrapHomeMaterialContext(this, colors), colors, kind).apply { bind(label, null, onClick = onClick) }
}

private fun Context.cockpitDialogPalette() = Tokens.Color.settings(resolvePaletteFromContext(this))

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
        window.setDimAmount(Tokens.Dialog.scrim)

        val grid = dialog.findViewById<GridView>(R.id.settingsChoiceGrid)
        val list = dialog.listView
        list?.apply {
            divider = Color.TRANSPARENT.toDrawable()
            dividerHeight = gap
            setPadding(inset, gap, inset, gap)
            clipToPadding = false
        }
        (grid ?: list)?.apply {
            selector = CoPlaySurfaceViews.focusRingDrawable(context, palette, Tokens.Radius.tile)
            setDrawSelectorOnTop(true)
        }

        val positive = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
        val negative = dialog.getButton(DialogInterface.BUTTON_NEGATIVE)
        val neutral = dialog.getButton(DialogInterface.BUTTON_NEUTRAL)
        val visible = listOf(positive, negative, neutral).filterNotNull().filter { it.isVisible }
        (visible.firstOrNull()?.parent as? View)?.setPadding(inset, gap, inset, inset)
        if (positive in visible && negative in visible) {
            (positive.layoutParams as ViewGroup.MarginLayoutParams).apply { marginStart = gap }
            if (grid != null || list != null) {
                val buttonWidth = (width - 2 * inset - gap) / 2
                positive.minWidth = buttonWidth
                negative.minWidth = buttonWidth
            }
        }
        val controlRadius = if (palette.systemBarIconsAreDark) Tokens.Radius.control else Tokens.DarkMaterial.controlRadius
        for (button in visible) {
            val kind = if (button == positive) ActionButton.Kind.PRIMARY else ActionButton.Kind.SECONDARY
            button.applyCockpitAction(palette, kind, controlRadius)
            val enabledBackground = if (button == positive) button.background else
                CoPlaySurfaceViews.automotiveRipple(context, palette, palette.button, null, controlRadius)
            button.background = CoPlaySurfaceViews.stateSurface(
                context,
                CoPlaySurfaceViews.surfaceDrawable(context, palette.panel, palette.border, controlRadius),
                enabledBackground,
                controlRadius,
            )
            button.setTextColor(ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(palette.secondaryText, if (button == positive) palette.onAccent else palette.primaryText),
            ))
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
            val surface = CoPlayArtwork.settingsRowSurface(context, palette)
            text.background = if (text is CheckedTextView) StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_checked), CoPlayArtwork.settingsRowSurface(context, palette, selected = true))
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

internal fun CoPlayActivity.showDevicePicker(
    labels: List<String>,
    selected: Int,
    connecting: Boolean,
    onPair: () -> Unit,
    onCancel: () -> Unit,
    onConfirm: (Int) -> Unit,
): AlertDialog {
    val themed = appDialogContext()
    val colors = themed.cockpitDialogPalette()
    val inset = Tokens.dp(themed, Tokens.Dialog.inset)
    val gap = Tokens.dp(themed, Tokens.Touch.gap)
    var draft = selected
    lateinit var dialog: AlertDialog
    val header = LinearLayout(themed).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(inset, inset, inset, 0)
        addView(LinearLayout(themed).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(themed).apply {
                text = getString(if (labels.isEmpty()) R.string.pair_your_iphone else R.string.choose_your_iphone)
                textSize = Tokens.Type.cardTitle
                typeface = HomeKit.semibold
                setTextColor(colors.primaryText)
                ViewCompat.setAccessibilityHeading(this, true)
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(ImageButton(themed).apply {
                contentDescription = getString(R.string.close)
                setImageResource(R.drawable.ic_cp_close)
                imageTintList = ColorStateList.valueOf(colors.primaryText)
                background = CoPlaySurfaceViews.automotiveRipple(themed, colors, colors.panel, null, Tokens.Radius.pill)
                foreground = CoPlaySurfaceViews.focusRingDrawable(themed, colors, Tokens.Radius.inner)
                setPadding(gap, gap, gap, gap)
                setOnClickListener { dialog.cancel() }
            }, LinearLayout.LayoutParams(Tokens.dp(themed, Tokens.Touch.minimum), Tokens.dp(themed, Tokens.Touch.minimum)))
        })
        addView(TextView(themed).apply {
            text = if (labels.isEmpty()) getString(R.string.on_your_iphone_open_settings_bluetooth_and_pair_with_the_c)
                else getString(R.string.settings_paired_device_count, labels.size)
            textSize = Tokens.Type.infoRowTitle
            setTextColor(colors.secondaryText)
            setPadding(0, 0, 0, gap)
        })
    }
    val builder = appDialogBuilder().setCustomTitle(header)
        .setSingleChoiceItems(DialogRows(themed, labels, checkable = true,
            icons = List(labels.size) { R.drawable.ic_settings_phone }), selected) { _, index ->
            draft = index
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled = true
        }
        .setNegativeButton(R.string.cancel) { _, _ -> onCancel() }
        .setPositiveButton(if (connecting) R.string.settings_connect_device else R.string.settings_use_device) { _, _ ->
            onConfirm(draft)
        }
        .setOnCancelListener { onCancel() }
    dialog = builder.create()
    val pair = Button(themed).apply {
        id = R.id.devicePickerPair
        stateListAnimator = null
        elevation = 0f
        text = getString(R.string.settings_pair_new_device)
        applyCockpitAction(colors, ActionButton.Kind.SECONDARY)
        isAllCaps = false
        typeface = HomeKit.semibold
        setPadding(inset, gap, inset, gap)
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        background = CoPlayArtwork.settingsRowSurface(themed, colors)
        minHeight = Tokens.dp(themed, CoPlayUiTokens.SETTINGS_ROW_MIN_HEIGHT_DP)
        val icon = themed.requireDrawable(R.drawable.ic_settings_plus).mutate().apply {
            val size = Tokens.dp(themed, Tokens.Icon.cardHeader)
            setBounds(0, 0, size, size)
            setTint(colors.accent)
        }
        setCompoundDrawablesRelative(icon, null, null, null)
        compoundDrawablePadding = gap
        setOnClickListener {
            dialog.dismiss()
            onPair()
        }
    }
    dialog.listView.addFooterView(FrameLayout(themed).apply {
        setPadding(0, gap, 0, 0)
        addView(pair, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, WRAP_CONTENT))
    }, null, false)
    dialog.show()
    dialog.getButton(DialogInterface.BUTTON_POSITIVE).apply {
        id = R.id.devicePickerConfirm
        isEnabled = draft >= 0
    }
    dialog.window?.let(::applyFullscreenMode)
    return dialog
}
