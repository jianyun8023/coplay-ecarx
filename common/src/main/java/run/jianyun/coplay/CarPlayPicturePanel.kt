package run.jianyun.coplay

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import run.jianyun.coplay.host.R
import run.jianyun.coplay.host.databinding.OverlayPicturePanelBinding
import run.jianyun.coplay.host.databinding.OverlayPictureSliderRowBinding
import run.jianyun.coplay.settings.SettingsWidgets
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens
import kotlin.math.roundToInt

/**
 * Floating Lynk & Co OEM glass overlay for live CarPlay video adjustments.
 * Keeps CarPlay video un-dimmed behind it so brightness, contrast, saturation and warmth
 * can be judged in real time with zero decoder restart or stream renegotiation.
 * Backed by standard Android XML + ConstraintLayout + Material Components + ViewBinding.
 */
internal class CarPlayPicturePanel(
    context: Context,
    private val adjustmentsAvailable: Boolean = true,
    initialPalette: CoPlayPalette = CoPlayPalette.DARK,
    close: () -> Unit,
) : FrameLayout(context) {

    internal var currentPalette: CoPlayPalette = initialPalette
        private set

    private val prefs = CarPlayPicture.preferences(context)
    private val binding: OverlayPicturePanelBinding
    private val sliderRows = linkedMapOf<String, SliderRowHolder>()
    private val originalSwitch: Switch

    private data class SliderRowHolder(
        val key: String,
        val labelRes: Int,
        val binding: OverlayPictureSliderRowBinding,
    )

    init {
        val isDark = ColorUtils.calculateLuminance(initialPalette.overlayBackground) < 0.5
        val themedContext = ContextThemeWrapper(
            context,
            if (isDark) R.style.Theme_CoPlay_Home_Dark else R.style.Theme_CoPlay_Home_Light,
        )
        val inflater = LayoutInflater.from(themedContext)
        binding = OverlayPicturePanelBinding.inflate(inflater, this, true)
        originalSwitch = binding.pictureOriginalSwitch

        isClickable = true
        binding.pictureHintText.text = themedContext.getString(
            if (adjustmentsAvailable) R.string.picture_live_hint else R.string.picture_surface_output_unavailable,
        )
        binding.pictureStatusBadgeText.text = themedContext.getString(
            if (adjustmentsAvailable) R.string.picture_badge_live else R.string.picture_badge_unavailable,
        )

        val labels = listOf(
            R.string.picture_brightness,
            R.string.picture_contrast,
            R.string.picture_saturation,
            R.string.picture_warmth,
        )
        CarPlayPicture.keys.forEachIndexed { index, key ->
            val rowBinding = OverlayPictureSliderRowBinding.inflate(
                inflater,
                binding.pictureSlidersContainer,
                true,
            )
            val labelRes = labels[index]
            val range = CarPlayPicture.range(key)
            val currentValue = CarPlayPicture.value(prefs, key)
            rowBinding.pictureSliderLabel.text = themedContext.getString(labelRes)
            rowBinding.pictureSliderSeekBar.apply {
                max = range.last - range.first
                progress = currentValue - range.first
                contentDescription = themedContext.getString(labelRes)
                isEnabled = adjustmentsAvailable
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seek: SeekBar, progress: Int, fromUser: Boolean) {
                        val value = progress + range.first
                        updateValueBadge(rowBinding.pictureSliderValueBadge, key, value)
                        if (fromUser && adjustmentsAvailable) {
                            prefs.edit().putInt(key, value).apply()
                        }
                    }
                    override fun onStartTrackingTouch(seek: SeekBar) = Unit
                    override fun onStopTrackingTouch(seek: SeekBar) = Unit
                })
            }
            sliderRows[key] = SliderRowHolder(key, labelRes, rowBinding)
        }

        originalSwitch.apply {
            isEnabled = adjustmentsAvailable
            setOnCheckedChangeListener { _, checked ->
                if (!adjustmentsAvailable) return@setOnCheckedChangeListener
                CarPlayPicture.showOriginal(checked)
                sliderRows.values.forEach { holder ->
                    holder.binding.pictureSliderSeekBar.isEnabled = adjustmentsAvailable && !checked
                    holder.binding.pictureSliderCard.alpha = if (checked) 0.56f else 1f
                }
            }
        }
        binding.pictureOriginalRow.isEnabled = adjustmentsAvailable
        binding.pictureOriginalRow.setOnClickListener {
            if (adjustmentsAvailable) originalSwitch.toggle()
        }

        binding.pictureResetButton.apply {
            isEnabled = adjustmentsAvailable
            alpha = if (adjustmentsAvailable) 1f else 0.45f
            setOnClickListener {
                if (!adjustmentsAvailable) return@setOnClickListener
                originalSwitch.isChecked = false
                CarPlayPicture.reset(prefs)
                sliderRows.forEach { (key, holder) ->
                    val defaultVal = CarPlayPicture.defaultValue(key)
                    holder.binding.pictureSliderSeekBar.progress = defaultVal - CarPlayPicture.range(key).first
                    updateValueBadge(holder.binding.pictureSliderValueBadge, key, defaultVal)
                }
            }
        }
        binding.pictureDoneButton.setOnClickListener { close() }

        applyPalette(initialPalette)
    }

    fun applyPalette(palette: CoPlayPalette) {
        currentPalette = palette
        val isDark = ColorUtils.calculateLuminance(palette.overlayBackground) < 0.5

        if (Build.VERSION.SDK_INT >= 28) {
            binding.picturePanelCard.outlineSpotShadowColor = if (isDark) 0xDD000000.toInt() else 0x36101C2A
            binding.picturePanelCard.outlineAmbientShadowColor = if (isDark) 0x88000000.toInt() else 0x1E101C2A
        }
        binding.picturePanelSurface.setBackgroundResource(
            if (isDark) R.drawable.bg_cockpit_card_dark else R.drawable.bg_cockpit_card_light,
        )
        binding.picturePanelGlow.configure(
            palette = palette,
            color = palette.overlayAccent,
            anchorX = 0.22f,
            anchorY = 0.10f,
            radiusFraction = 0.76f,
            peakAlphaDark = 44,
            peakAlphaLight = 22,
            active = adjustmentsAvailable,
        )

        // Header styling
        binding.pictureHeaderIconPod.background = CoPlaySurfaceViews.surfaceDrawable(
            context,
            fill = if (adjustmentsAvailable) palette.accentSoft else palette.button,
            stroke = ColorUtils.setAlphaComponent(
                if (adjustmentsAvailable) palette.overlayAccent else palette.outline,
                if (isDark) 0x55 else 0x3A,
            ),
            radiusDp = 12,
        )
        binding.pictureHeaderIcon.imageTintList = ColorStateList.valueOf(
            if (adjustmentsAvailable) palette.overlayAccent else palette.overlaySecondaryText,
        )
        binding.pictureHeaderTitle.setTextColor(palette.overlayPrimaryText)
        binding.pictureHintText.setTextColor(palette.overlaySecondaryText)
        binding.pictureHeaderDivider.setBackgroundColor(palette.divider)

        val statusTone = if (adjustmentsAvailable) palette.success else palette.warning
        val statusSoft = if (adjustmentsAvailable) palette.successSoft else palette.warningSoft
        binding.pictureStatusDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(statusTone)
        }
        binding.pictureStatusBadgeText.setTextColor(statusTone)
        binding.pictureStatusBadge.background = CoPlaySurfaceViews.surfaceDrawable(
            context,
            fill = statusSoft,
            stroke = ColorUtils.setAlphaComponent(statusTone, if (isDark) 0x4A else 0x38),
            radiusDp = CoPlayUiTokens.PILL_RADIUS_DP,
        )

        // Sliders styling
        val innerGlassRes = if (isDark) R.drawable.bg_inner_glass_dark else R.drawable.bg_inner_glass_light
        val trackBgColor = if (isDark) 0x33FFFFFF else 0x26102030
        sliderRows.forEach { (key, holder) ->
            holder.binding.pictureSliderCard.setBackgroundResource(innerGlassRes)
            holder.binding.pictureSliderLabel.setTextColor(palette.overlayPrimaryText)
            val seekBar = holder.binding.pictureSliderSeekBar
            seekBar.progressTintList = ColorStateList.valueOf(palette.overlayAccent)
            seekBar.progressBackgroundTintList = ColorStateList.valueOf(trackBgColor)
            seekBar.thumb = createPrecisionThumb(isDark, palette.overlayAccent)
            seekBar.thumbTintList = null
            val currentVal = seekBar.progress + CarPlayPicture.range(key).first
            updateValueBadge(holder.binding.pictureSliderValueBadge, key, currentVal)
        }

        // Original A/B toggle row styling
        binding.pictureOriginalRow.setBackgroundResource(innerGlassRes)
        binding.pictureOriginalRow.foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette, 16)
        binding.pictureOriginalTitle.setTextColor(palette.overlayPrimaryText)
        binding.pictureOriginalSubtitle.setTextColor(palette.overlaySecondaryText)
        SettingsWidgets.applyLargeSwitchStyle(
            originalSwitch,
            palette.overlayAccent,
            palette.overlaySecondaryText,
            palette.overlayAccentTrack,
            palette.overlayTrackOff,
        )

        // Action buttons styling
        binding.pictureResetButton.apply {
            setTextColor(palette.overlayPrimaryText)
            backgroundTintList = ColorStateList.valueOf(palette.button)
            strokeColor = ColorStateList.valueOf(palette.outline)
            rippleColor = ColorStateList.valueOf(palette.ripple)
            foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette, 15)
        }
        binding.pictureDoneButton.apply {
            setTextColor(palette.overlayOnAccent)
            backgroundTintList = null
            setBackgroundResource(if (isDark) R.drawable.bg_primary_cta_dark else R.drawable.bg_primary_cta_light)
            rippleColor = ColorStateList.valueOf(palette.ripple)
            foreground = CoPlaySurfaceViews.focusRingDrawable(context, palette, 15)
        }
    }

    private fun updateValueBadge(badge: TextView, key: String, value: Int) {
        val isDefault = value == CarPlayPicture.defaultValue(key)
        val isDark = ColorUtils.calculateLuminance(currentPalette.overlayBackground) < 0.5
        val formatted = when (key) {
            CarPlayPicture.BRIGHTNESS, CarPlayPicture.WARMTH -> if (value > 0) "+$value" else "$value"
            else -> "$value%"
        }
        badge.text = formatted
        badge.setTextColor(if (isDefault) currentPalette.overlaySecondaryText else currentPalette.overlayAccent)
        badge.background = CoPlaySurfaceViews.surfaceDrawable(
            context,
            fill = if (isDefault) {
                if (isDark) 0x16FFFFFF else 0x12102030
            } else {
                currentPalette.accentSoft
            },
            stroke = if (isDefault) null else ColorUtils.setAlphaComponent(currentPalette.overlayAccent, if (isDark) 0x55 else 0x40),
            radiusDp = CoPlayUiTokens.PILL_RADIUS_DP,
        )
    }

    private fun createPrecisionThumb(isDark: Boolean, accentColor: Int): LayerDrawable {
        val density = resources.displayMetrics.density
        fun px(dp: Float) = (dp * density).roundToInt().coerceAtLeast(1)
        val halo = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setSize(px(26f), px(26f))
            setColor(ColorUtils.setAlphaComponent(accentColor, if (isDark) 0x42 else 0x2A))
        }
        val knob = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setSize(px(20f), px(20f))
            setColor(Color.WHITE)
            setStroke(px(2.5f), accentColor)
        }
        return LayerDrawable(arrayOf(halo, knob)).apply {
            val inset = px(3f)
            setLayerInset(1, inset, inset, inset, inset)
        }
    }
}
