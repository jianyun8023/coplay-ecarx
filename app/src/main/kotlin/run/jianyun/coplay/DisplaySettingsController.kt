// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.app.AlertDialog
import android.graphics.BitmapFactory
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import java.util.Locale
import run.jianyun.coplay.airplay.AirPlayDisplaySettings
import run.jianyun.coplay.ui.components.AutomotiveText
import run.jianyun.coplay.ui.components.CoPlayArtwork
import run.jianyun.coplay.ui.tokens.CoPlayUiTokens

internal fun CoPlayActivity.textInput(title: String, current: String, secret: Boolean, save: (String) -> Unit) {
    val field = EditText(appDialogContext()).apply {
        setText(current)
        setSingleLine()
        inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            else InputType.TYPE_CLASS_TEXT
    }
    appDialogBuilder().setTitle(title).setView(field)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(R.string.save) { _, _ ->
            val entered = field.text.toString()
            save(if (secret) entered else entered.trim())
        }.show()
}

internal fun CoPlayActivity.resolutionSettingControl(
    parent: LinearLayout, titleId: Int, hintId: Int, range: IntRange, default: Int, summaryId: Int,
    load: () -> Int, save: (Int) -> Unit,
) = integerSetting(parent, titleId, hintId, default, summaryId, R.string.resolution_reset_defaults,
    getString(R.string.resolution_number_error, range.first, range.last), range::contains, load, save,
    reconnect = true)

internal fun CoPlayActivity.nightDelaySettingControl(
    parent: LinearLayout, titleId: Int, hintId: Int, range: IntRange, default: Int, summaryId: Int,
    load: () -> Int, save: (Int) -> Unit,
) = integerSetting(parent, titleId, hintId, default, summaryId, R.string.ambient_light_reset_defaults,
    getString(R.string.custom_number_error, range.first, range.last), range::contains, load, save)

internal fun CoPlayActivity.ambientLightThresholdControl(parent: LinearLayout) {
    integerSetting(parent, R.string.ambient_light_threshold_title, R.string.ambient_light_threshold_hint,
        AmbientLightThreshold.DEFAULT_LUX, R.string.ambient_light_threshold_summary, R.string.ambient_light_reset_defaults,
        getString(R.string.ambient_light_threshold_error), AmbientLightThreshold::isValid,
        { AirPlayPersistence.loadAmbientLightThreshold(this).lux },
        { AirPlayPersistence.saveAmbientLightThreshold(this, AmbientLightThreshold(it)) })
}

private fun CoPlayActivity.integerSetting(
    parent: LinearLayout, title: Int, hint: Int, default: Int, summary: Int, reset: Int,
    invalidMessage: String, valid: (Int) -> Boolean, load: () -> Int, save: (Int) -> Unit,
    reconnect: Boolean = false,
) {
    fun caption() = getString(R.string.contrib_audio_home_choice_summary, getString(title), getString(summary, load()))
    val control = button(caption(), false) {}
    control.setOnClickListener {
        val builder = appDialogBuilder().setTitle(title)
        val input = EditText(appDialogContext()).apply {
            setSingleLine()
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(String.format(Locale.ROOT, "%d", load()))
        }
        val fields = column().apply {
            setPadding(dp(24), dp(8), dp(24), dp(8))
            addView(input)
            addView(label(getString(hint), 14, MUTED))
        }
        val dialog = builder.setView(fields).setNegativeButton(R.string.cancel, null)
            .setNeutralButton(reset, null).setPositiveButton(R.string.save, null).create()
        if (reconnect) showResolutionSettingsDialog(dialog, fields) else showNightModeSettingsDialog(dialog, fields)
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            input.setText(String.format(Locale.ROOT, "%d", default))
            input.error = null
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = input.text.toString().trim().toIntOrNull()
            if (value == null || !valid(value)) {
                input.error = invalidMessage
            } else {
                val needsNewConnection = reconnect && value != load()
                save(value)
                control.text = caption()
                dialog.dismiss()
                if (needsNewConnection) markReconnectNeeded()
            }
        }
    }
    parent.addView(control, matchButton(height = CoPlayActivity.CONTROL_HEIGHT_DP))
    parent.addView(space(12))
}

internal fun CoPlayActivity.showResolutionSettingsDialog(dialog: AlertDialog, fields: LinearLayout) =
    showNightModeSettingsDialog(dialog, fields)

internal fun CoPlayActivity.showNightModeSettingsDialog(dialog: AlertDialog, fields: LinearLayout) {
    dialog.show()
    val window = dialog.window ?: return
    fields.layoutParams = fields.layoutParams.apply { height = WRAP_CONTENT }
    var ancestor = fields.parent as? View
    while (ancestor != null && ancestor !== window.decorView) {
        val layout = ancestor.layoutParams
        if (layout is LinearLayout.LayoutParams && layout.weight > 0f) {
            layout.weight = 0f
            layout.height = WRAP_CONTENT
            ancestor.layoutParams = layout
            break
        }
        ancestor = ancestor.parent as? View
    }
    window.setLayout(window.attributes.width, WRAP_CONTENT)
    window.decorView.post { if (dialog.isShowing) window.decorView.requestLayout() }
}

internal fun CoPlayActivity.carPlayDockControl(card: LinearLayout) {
    val options = listOf(R.string.carplay_dock_automatic, R.string.carplay_dock_driver_side, R.string.carplay_dock_bottom)
    segments(card, getString(R.string.carplay_dock), options.map { getString(it) }, CarPlayDock.load(this).ordinal) {
        val previous = CarPlayDock.load(this)
        val selected = CarPlayDock.entries[it]
        CarPlayDock.save(this, selected)
        val snapshot = CarPlayBackgroundSession.snapshot()
        val areas = snapshot?.display?.viewAreas
        val target = selected.edge?.let { edge -> areas?.withDock(edge) }
        if (snapshot != null && areas != null && target != null && CarPlayDock.movesLive(previous, selected)) {
            if (snapshot.controller.showViewArea(target)) areas.use(target)
        } else {
            markReconnectNeeded()
        }
    }
    card.addView(label(getString(R.string.carplay_dock_hint), 14, MUTED).apply { setPadding(0, 0, 0, dp(18)) })
}

internal fun CoPlayActivity.carPlaySizeControl(parent: LinearLayout) {
    fun caption(): String {
        val width = AirPlayPersistence.loadWidthPhysicalMm(this)
        val selected = carPlaySizeChoices(this, width).first { it.widthMillimeters == width }
        return getString(R.string.carplay_size) + VALUE_SEPARATOR + selected.label
    }
    val control = button(caption(), false) {}
    control.setOnClickListener {
        val width = AirPlayPersistence.loadWidthPhysicalMm(this)
        val choices = carPlaySizeChoices(this, width)
        var selected = choices.indexOfFirst { it.widthMillimeters == width }
        fun applyWidth(value: Int) {
            AirPlayPersistence.saveWidthPhysicalMm(this, value)
            control.text = caption()
            markReconnectNeeded()
        }
        appDialogBuilder().setTitle(R.string.carplay_size)
            .setSingleChoiceItems(choices.map { it.label }.toTypedArray(), selected) { _, index -> selected = index }
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                val choice = choices[selected]
                if (choice.custom) askCarPlayLength(width, ::applyWidth)
                else if (choice.widthMillimeters != width) applyWidth(choice.widthMillimeters)
            }.show()
    }
    parent.addView(control, matchButton(height = CoPlayActivity.CONTROL_HEIGHT_DP))
    parent.addView(space(12))
    parent.addView(label(getString(R.string.changes_the_size_of_carplay_icons_and_text_applying_a_size), 14, MUTED).apply {
        setPadding(0, 0, 0, dp(18))
    })
}

internal fun CoPlayActivity.frameRateControl(parent: LinearLayout) {
    val rates = listOf(30, 60)
    segments(parent, getString(R.string.frame_rate), rates.map { "$it fps" },
        rates.indexOf(AirPlayPersistence.loadFps(this))) {
        AirPlayPersistence.saveFps(this, rates[it])
        markReconnectNeeded()
    }
}

internal fun CoPlayActivity.askCarPlayLength(start: Int, onApply: (Int) -> Unit) {
    val steps = with(AirPlayDisplaySettings) { (MIN_WIDTH_PHYSICAL_MM..MAX_WIDTH_PHYSICAL_MM step WIDTH_PHYSICAL_MM_STEP).toList() }
    val title = getString(R.string.physical_length)
    var draft = start
    val controls = overlaySliderRow(title, steps, start) { "$it mm" }.apply {
        setPadding(dp(24), 0, dp(24), 0)
        slider.contentDescription = title
        onSave = { draft = it }
    }
    appDialogBuilder().setTitle(R.string.carplay_size).setView(controls).setNegativeButton(R.string.cancel, null)
        .setPositiveButton(R.string.save) { _, _ -> if (draft != start) onApply(draft) }.show()
}

internal fun CoPlayActivity.carButtonControls(parent: LinearLayout) {
    val bitmap = AirPlayPersistence.loadCustomAirPlayIconFile(this)?.let { BitmapFactory.decodeFile(it.absolutePath) }
    val preview = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = CoPlayArtwork.settingsRowSurface(context, palette)
    }
    val image = ImageView(this).apply {
        setImageBitmap(bitmap ?: BitmapFactory.decodeResource(resources, R.raw.ic_car_home))
        scaleType = ImageView.ScaleType.CENTER_CROP
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        clipToOutline = true
        background = rounded(SURFACE, BORDER)
    }
    preview.addView(image, LinearLayout.LayoutParams(dp(64), dp(64)).apply { marginEnd = dp(16) })
    preview.addView(column().apply {
        addView(settingsLabel(getString(R.string.car_button_icon), AutomotiveText.CURRENT_VALUE))
        addView(settingsLabel(getString(if (bitmap != null) R.string.car_button_icon_custom else R.string.default_icon), AutomotiveText.DETAIL, MUTED)
            .apply { setPadding(0, dp(4), 0, 0) })
    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    fun imageAction(title: Int, run: () -> Unit) {
        preview.addView(compactActionButton(getString(title), false, run).apply { setTextColor(ACCENT) },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(10) })
    }
    if (bitmap != null) imageAction(R.string.default_icon) {
        AirPlayPersistence.clearCustomAirPlayIcon(this)
        refreshCarButton()
        carButtonSaved()
    }
    imageAction(R.string.choose_image) {
        launchCarButtonImagePicker({ iconDocumentPicker.launch(arrayOf("image/*")) },
            { iconPicker.launch("image/*") }, documentPickerIsSystem()).onFailure {
            toast(getString(R.string.this_head_unit_has_no_image_picker))
        }
    }
    parent.addView(preview)
    val title = getString(R.string.car_button_name)
    parent.addView(button(title + VALUE_SEPARATOR + AirPlayPersistence.loadOemLabel(this), false) {
        textInput(title, AirPlayPersistence.loadOemLabel(this), false) {
            AirPlayPersistence.saveOemLabel(this, it)
            refreshCarButton()
            carButtonSaved()
        }
    }, matchButton(top = 10, height = CoPlayActivity.CONTROL_HEIGHT_DP))
    parent.addView(label(getString(R.string.car_button_description), 14, MUTED).apply { setPadding(0, dp(12), 0, 0) })
}

internal fun CoPlayActivity.carButtonSaved() {
    markReconnectNeeded()
    if (CarPlayBackgroundSession.hasSession()) toast(getString(R.string.car_button_saved_next_connection))
}

internal fun CoPlayActivity.refreshCarButton() {
    val parent = carButtonCard ?: return
    if (parent.childCount > 1) parent.removeViews(1, parent.childCount - 1)
    carButtonControls(parent)
    normalizeSpacing(parent)
}

internal fun CoPlayActivity.scheduleTimeControl(parent: LinearLayout, start: Boolean) {
    val title = getString(if (start) R.string.carplay_night_start else R.string.carplay_night_end)
    fun selected(schedule: CarPlayNightSchedule) = if (start) schedule.startMinute else schedule.endMinute
    fun digits(value: Int) = String.format(Locale.getDefault(), "%02d", value)
    fun caption(): String {
        val time = selected(AirPlayPersistence.loadCarPlayNightSchedule(this))
        return title + VALUE_SEPARATOR + digits(time / 60) + ":" + digits(time % 60)
    }
    val control = button(caption(), false) {}
    control.setOnClickListener {
        val schedule = AirPlayPersistence.loadCarPlayNightSchedule(this)
        val time = selected(schedule)
        val builder = appDialogBuilder().setTitle(title)
        fun timeField(name: Int, value: Int) = EditText(builder.context).apply {
            setSingleLine()
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(2))
            hint = getString(name)
            contentDescription = hint
            gravity = Gravity.CENTER
            setSelectAllOnFocus(true)
            setText(digits(value))
        }
        val hours = timeField(R.string.schedule_hours, time / 60)
        val minutes = timeField(R.string.schedule_minutes, time % 60)
        val fields = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            val inset = dp(CoPlayUiTokens.AUTOMOTIVE_INSET_DP)
            setPadding(inset, 0, inset, 0)
            addView(hours, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(settingsLabel(":", AutomotiveText.CURRENT_VALUE))
            addView(minutes, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        val dialog = builder.setView(fields).setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val hour = hours.text.toString().toIntOrNull()
            val minute = minutes.text.toString().toIntOrNull()
            when {
                hour == null || hour !in 0..23 -> hours.error = getString(R.string.custom_number_error, 0, 23)
                minute == null || minute !in 0..59 -> minutes.error = getString(R.string.custom_number_error, 0, 59)
                else -> {
                    val edited = hour * 60 + minute
                    val opposite = if (start) schedule.endMinute else schedule.startMinute
                    if (edited == opposite) {
                        toast(getString(R.string.carplay_night_schedule_same_time))
                    } else {
                        val updated = if (start) schedule.copy(startMinute = edited) else schedule.copy(endMinute = edited)
                        AirPlayPersistence.saveCarPlayNightSchedule(this, updated)
                        control.text = caption()
                        dialog.dismiss()
                        handler.post { checkForAppearanceChange() }
                    }
                }
            }
        }
    }
    parent.addView(control, matchButton(height = CoPlayActivity.CONTROL_HEIGHT_DP))
    parent.addView(space(12))
}
