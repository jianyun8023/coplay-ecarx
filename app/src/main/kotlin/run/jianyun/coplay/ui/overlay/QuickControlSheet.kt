package run.jianyun.coplay.ui.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.CarPlayNightMode
import run.jianyun.coplay.R
import run.jianyun.coplay.ui.components.ActionButton
import run.jianyun.coplay.ui.components.AutomotiveText
import run.jianyun.coplay.ui.components.CoPlayArtwork
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.tokens.CoPlayUiTokens as Tokens
import run.jianyun.coplay.ui.components.applyAutomotiveText
import run.jianyun.coplay.ui.theme.wrapHomeMaterialContext
import run.jianyun.coplay.ui.tokens.CoPlayTokens
import kotlin.math.roundToInt

@SuppressLint("ViewConstructor")
internal class QuickControlSheet(
    context: Context,
    palette: CoPlayPalette,
    nightMode: CarPlayNightMode,
    automaticMode: CarPlayNightMode,
    selectNightMode: (CarPlayNightMode) -> Unit,
    settings: () -> Unit,
    openHome: () -> Unit,
    launcher: () -> Unit,
    disconnect: () -> Unit,
    private val close: () -> Unit,
    nightActive: Boolean = true,
    wirelessTransport: Boolean = true,
    markLane: (() -> Unit)? = null,
) : FrameLayout(context) {
    private val colors = CoPlayTokens.Color.quickControls(palette)
    private val edge = dp(Tokens.PAGE_EDGE_DP)
    private val compactEdge = dp(Tokens.CONTROL_GAP_DP)
    private val panelPadding = dp(Tokens.AUTOMOTIVE_INSET_DP)
    private var safeInsets = androidx.core.graphics.Insets.NONE
    private var consumedAction = false

    private data class Action(
        val id: Int,
        val icon: Int,
        val title: Int,
        val invoke: () -> Unit,
        val status: Int? = null,
    )

    private val panel = LinearLayout(context).apply {
        id = R.id.quickSheetCard
        orientation = LinearLayout.VERTICAL
        background = CoPlayArtwork.cardSurface(context, colors)
        setPadding(panelPadding, panelPadding, panelPadding, panelPadding)
        if (colors.systemBarIconsAreDark) elevation = dp(Tokens.COMPACT_GAP_DP).toFloat()
        isClickable = true
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    init {
        setBackgroundColor(CoPlayTokens.Color.quickControlsScrim(colors))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setOnClickListener { dismiss() }
        isFocusable = false

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = text(R.string.quick_control_header_title, AutomotiveText.PAGE_TITLE, colors.primaryText).apply {
            ViewCompat.setAccessibilityHeading(this, true)
        }
        val heading = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(text(
                if (wirelessTransport) R.string.wireless_carplay else R.string.home_usb_carplay,
                AutomotiveText.STATUS, colors.automotiveSecondaryText,
            ))
        }
        header.addView(heading, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val closeSize = dp(Tokens.HIT_TARGET_DP)
        header.addView(ImageButton(context).apply {
            id = R.id.quickCloseButton
            contentDescription = context.getText(R.string.close)
            setImageResource(R.drawable.ic_cp_close)
            imageTintList = ColorStateList.valueOf(colors.primaryText)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val inset = (closeSize - dp(Tokens.INLINE_ICON_DP)) / 2
            setPadding(inset, inset, inset, inset)
            stateListAnimator = null
            background = RippleDrawable(ColorStateList.valueOf(colors.ripple), null,
                CoPlaySurfaceViews.surfaceDrawable(context, colors.primaryText, radiusDp = CoPlayTokens.Radius.pill))
            foreground = CoPlaySurfaceViews.focusRingDrawable(context, colors, CoPlayTokens.Radius.pill)
            setOnClickListener { dismiss() }
        }, LinearLayout.LayoutParams(closeSize, closeSize).apply { marginStart = compactEdge })
        panel.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val grid = QuickActionGrid(context)
        val actions = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val nightStatus = when {
            nightMode.isAutomatic && nightActive -> R.string.quick_control_auto_night
            nightMode.isAutomatic -> R.string.quick_control_auto_day
            nightActive -> R.string.quick_control_subtitle_night
            else -> R.string.quick_control_subtitle_day
        }
        listOf(
            Action(R.id.quickTile0, if (nightActive) R.drawable.ic_dp_night else R.drawable.ic_dp_day,
                R.string.quick_control_night, {
                    val modes = listOf(automaticMode, CarPlayNightMode.DAY, CarPlayNightMode.NIGHT)
                    val selected = modes.indexOf(nightMode)
                    val picker = CoPlaySurfaceViews.createSegmentedTrack(context, CoPlayTokens.Color.dashboard(palette),
                        listOf(R.string.auto, R.string.carplay_night_day, R.string.carplay_night_night).map(context::getString),
                        selected, automotive = true) { index -> dismiss { selectNightMode(modes[index]) } }
                    title.setText(R.string.quick_control_night)
                    actions.removeAllViews()
                    actions.addView(picker)
                    picker.getChildAt(selected).requestFocus()
                }, nightStatus),
            Action(R.id.quickTile2, R.drawable.ic_dp_controls, R.string.quick_control_settings, { dismiss(settings) }),
            Action(R.id.quickTile3, R.drawable.ic_dp_home, R.string.quick_control_home, { dismiss(openHome) }),
            Action(R.id.quickTile4, R.drawable.ic_dp_car, R.string.quick_control_launcher, { dismiss(launcher) }),
        ).forEach { grid.addView(tile(it)) }

        actions.apply {
            addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            if (markLane != null) addView(ActionButton(wrapHomeMaterialContext(context, colors), colors,
                ActionButton.Kind.SECONDARY, radiusDp = CoPlayTokens.Radius.tile).apply {
                text = context.getText(R.string.lane_samples_mark)
                applyAutomotiveText(AutomotiveText.ACTION)
                setOnClickListener { dismiss(markLane) }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(Tokens.AUTOMOTIVE_GAP_DP) })
            addView(ActionButton(wrapHomeMaterialContext(context, colors), colors, ActionButton.Kind.DANGER,
                radiusDp = CoPlayTokens.Radius.tile).apply {
                id = R.id.quickTile5
                text = context.getText(R.string.quick_control_disconnect)
                applyAutomotiveText(AutomotiveText.ACTION)
                val side = dp(CoPlayTokens.Space.gap + CoPlayTokens.Material.side)
                setPaddingRelative(side, dp(CoPlayTokens.Space.tilePaddingV + CoPlayTokens.Material.top),
                    side, dp(CoPlayTokens.Space.tilePaddingV + CoPlayTokens.Material.bottom))
                setOnClickListener { dismiss(disconnect) }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                gravity = Gravity.END
                topMargin = dp(Tokens.AUTOMOTIVE_GAP_DP)
            })
        }
        panel.addView(ScrollView(context).apply {
            overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
            descendantFocusability = FOCUS_AFTER_DESCENDANTS
            isFocusable = false
            addView(actions, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(Tokens.AUTOMOTIVE_INSET_DP) })
        addView(panel, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))

        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            if (safe != safeInsets) {
                safeInsets = safe
                requestLayout()
            }
            insets
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ViewCompat.requestApplyInsets(this)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val safeWidth = (MeasureSpec.getSize(widthMeasureSpec) - safeInsets.left - safeInsets.right).coerceAtLeast(0)
        val safeHeight = (MeasureSpec.getSize(heightMeasureSpec) - safeInsets.top - safeInsets.bottom).coerceAtLeast(0)
        val margin = if (safeWidth >= dp(Tokens.QUICK_WIDE_WINDOW_DP)) edge else compactEdge
        val verticalMargin = if (safeHeight >= dp(Tokens.QUICK_TALL_WINDOW_DP)) edge else compactEdge
        val left = safeInsets.left + margin
        val top = safeInsets.top + verticalMargin
        val right = safeInsets.right + margin
        val bottom = safeInsets.bottom + verticalMargin
        if (paddingLeft != left || paddingTop != top || paddingRight != right || paddingBottom != bottom) {
            setPadding(left, top, right, bottom)
        }
        panel.layoutParams.width = (safeWidth - 2 * margin).coerceIn(1, dp(Tokens.QUICK_MAX_WIDTH_DP))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun dismiss(action: (() -> Unit)? = null) {
        if (consumedAction) return
        consumedAction = true
        close()
        action?.invoke()
    }

    private fun text(value: Int, role: AutomotiveText, color: Int) = TextView(context).apply {
        text = context.getText(value)
        applyAutomotiveText(role)
        setTextColor(color)
    }

    private fun tile(action: Action) = LinearLayout(context).apply {
        id = action.id
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(Tokens.QUICK_TILE_MIN_HEIGHT_DP)
        setPaddingRelative(panelPadding, compactEdge, panelPadding, compactEdge)
        isFocusable = true
        val tint = colors.accent
        val radius = CoPlayTokens.Radius.tile
        val face = CoPlaySurfaceViews.panelTileDrawable(context, colors, radius)
        background = RippleDrawable(
            ColorStateList.valueOf(colors.ripple),
            CoPlayArtwork.material(context, colors, face, radius),
            CoPlaySurfaceViews.surfaceDrawable(context, colors.primaryText, radiusDp = radius),
        )
        foreground = CoPlaySurfaceViews.focusRingDrawable(context, colors, radius)
        val edge = dp(Tokens.HIT_TARGET_DP)
        addView(ImageView(context).apply {
            setImageResource(action.icon)
            imageTintList = ColorStateList.valueOf(tint)
            val inset = (edge - dp(Tokens.ACTION_ICON_DP)) / 2
            setPadding(inset, inset, inset, inset)
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = CoPlaySurfaceViews.surfaceDrawable(context, colors.accentSoft, null, CoPlayTokens.Radius.pill)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(edge, edge))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(action.title, AutomotiveText.ACTION, colors.primaryText).apply {
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            action.status?.let { status ->
                addView(text(status, AutomotiveText.STATUS, tint).apply {
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                })
            }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(Tokens.AUTOMOTIVE_GAP_DP) })
        val title = context.getString(action.title)
        contentDescription = action.status?.let { "$title. ${context.getString(it)}" } ?: title
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        }
        setOnClickListener { action.invoke() }
    }

    private fun dp(value: Int) = Tokens.dp(context, value)

    private class QuickActionGrid(context: Context) : ViewGroup(context) {
        private val gap = Tokens.dp(context, Tokens.AUTOMOTIVE_GAP_DP)
        private var columns = 2

        override fun generateDefaultLayoutParams() = LayoutParams(MATCH_PARENT, WRAP_CONTENT)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val scale = resources.configuration.fontScale.coerceAtLeast(1f)
            val two = Tokens.dp(context, Tokens.QUICK_TWO_COLUMNS_DP)
            columns = if (width >= (two * scale).roundToInt()) 2 else 1
            var height = 0
            for (start in 0 until childCount step columns) {
                val end = minOf(start + columns, childCount)
                var rowHeight = 0
                for (i in start until end) {
                    getChildAt(i).measure(
                        MeasureSpec.makeMeasureSpec(tileWidth(width, i - start), MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                    )
                    rowHeight = maxOf(rowHeight, getChildAt(i).measuredHeight)
                }
                for (i in start until end) {
                    val child = getChildAt(i)
                    if (child.measuredHeight < rowHeight) child.measure(
                        MeasureSpec.makeMeasureSpec(child.measuredWidth, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(rowHeight, MeasureSpec.EXACTLY),
                    )
                }
                height += rowHeight + if (start == 0) 0 else gap
            }
            setMeasuredDimension(width, resolveSize(height, heightMeasureSpec))
        }

        private fun tileWidth(width: Int, column: Int): Int {
            val usable = (width - gap * (columns - 1)).coerceAtLeast(0)
            return usable * (column + 1) / columns - usable * column / columns
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            var y = 0
            for (start in 0 until childCount step columns) {
                var x = 0
                val end = minOf(start + columns, childCount)
                for (i in start until end) {
                    val child = getChildAt(i)
                    val left = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - x - child.measuredWidth else x
                    child.layout(left, y, left + child.measuredWidth, y + child.measuredHeight)
                    x += child.measuredWidth + gap
                }
                y += getChildAt(start).measuredHeight + gap
            }
        }
    }

    private companion object {
        const val MATCH_PARENT = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP_CONTENT = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
