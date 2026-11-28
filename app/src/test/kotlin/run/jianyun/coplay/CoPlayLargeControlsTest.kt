package run.jianyun.coplay

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import run.jianyun.coplay.settings.SettingsTheme
import run.jianyun.coplay.settings.SettingsWidgets
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.overlay.QuickControlSheet

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 33], qualifiers = "w1920dp-h1080dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class CoPlayLargeControlsTest {
    @Test fun wideQuickControlsRemainReadableAtBothHeadUnitHeights() {
        for (locale in listOf(Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE, Locale.TRADITIONAL_CHINESE)) {
            for (fontScale in listOf(1f, 1.3f)) {
                val ctx = context(locale, fontScale)
                for (night in listOf(false, true)) {
                    val palette = CoPlayPalette.of(night)
                    val sheet = sheet(ctx, palette)
                    for (height in listOf(1080, 944)) {
                        layout(sheet, 1920, height)
                        val panel = sheet.getChildAt(0)
                        assertEquals(1000, panel.width)
                        assertTrue(panel.bottom <= height)
                        val tiles = tileIds.map { sheet.findViewById<View>(it) }
                        assertEquals(4, (tiles.first().parent as ViewGroup).childCount)
                        assertEquals(tiles[0].top, tiles[1].top)
                        assertEquals(tiles[2].top, tiles[3].top)
                        assertTrue(tiles[2].top - tiles[0].bottom >= 16)
                        assertTrue(tiles[1].left - tiles[0].right >= 16)
                        for (tile in tiles) {
                            assertTrue(tile.width >= 64)
                            assertTrue(tile.height >= 144)
                            assertTrue(tile.isFocusable)
                            assertEquals(Button::class.java.name, tile.createAccessibilityNodeInfo().className)
                            val title = textViews(tile).first()
                            assertEquals(sp(ctx, 28f), title.textSize, 0.1f)
                            assertFits(title)
                        }
                        assertEquals(ctx.getString(if (night) R.string.quick_control_subtitle_night else R.string.quick_control_subtitle_day),
                            textViews(tiles[0]).last().text.toString())
                        val close = sheet.findViewById<ImageButton>(R.id.quickCloseButton)
                        assertTrue(close.width >= 64 && close.height >= 64)
                        assertTrue(close.drawable != null)
                        assertEquals(ctx.getString(R.string.close), close.contentDescription)
                        val disconnect = sheet.findViewById<Button>(R.id.quickTile5)
                        assertTrue(relativeTo(sheet, disconnect).top - relativeTo(sheet, tiles.last()).bottom >= 16)
                        assertTrue("Exit button ${disconnect.width}×${disconnect.height}, tile width ${tiles.last().width}",
                            disconnect.width < tiles.last().width && disconnect.height >= 64)
                        assertTrue(disconnect.paddingStart >= 24 && disconnect.paddingEnd >= 24)
                        assertTrue(disconnect.paddingTop >= 12 && disconnect.paddingBottom >= 12)
                        assertFits(disconnect)
                    }
                }
            }
        }
    }

    @Test fun quickSheetShowsVideoThroughItsSurfacesAndKeepsTextReadable() {
        val ctx = context(Locale.ENGLISH, 1f)
        for (night in listOf(false, true)) {
            val sheet = sheet(ctx, CoPlayPalette.of(night))
            layout(sheet, 1920, 944)
            val bitmap = Bitmap.createBitmap(sheet.width, sheet.height, Bitmap.Config.ARGB_8888)
            try {
                sheet.draw(Canvas(bitmap))
                val subtitle = textViews(sheet).single { it.text == ctx.getText(R.string.wireless_carplay) }
                val header = relativeTo(sheet, subtitle)
                val tile = sheet.findViewById<View>(R.id.quickTile0)
                val card = relativeTo(sheet, tile)
                val panelPixel = bitmap.getPixel(header.right - 8, header.centerY())
                val tilePixel = bitmap.getPixel(card.right - 32, card.centerY())
                val scrimAlpha = Color.alpha(bitmap.getPixel(0, 0))
                assertTrue(scrimAlpha in 1 until Color.alpha(panelPixel))
                assertTrue(Color.alpha(panelPixel) in 1 until Color.alpha(tilePixel))
                assertTrue(Color.alpha(tilePixel) < 255)

                val video = if (night) Color.WHITE else Color.BLACK
                val status = textViews(tile).last()
                for ((label, pixel) in listOf(subtitle to panelPixel, status to tilePixel)) {
                    val contrast = ColorUtils.calculateContrast(label.currentTextColor, ColorUtils.compositeColors(pixel, video))
                    assertTrue("${label.text}: contrast $contrast (night=$night)", contrast >= 4.5)
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    @Test fun compactQuickControlsUseActualInsetsAndScrollWithoutMovingClose() {
        val sheet = sheet(context(Locale.ENGLISH, 1.3f), CoPlayPalette.DARK)
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 44, 50))
            .setVisible(WindowInsetsCompat.Type.navigationBars(), true)
            .build()
        ViewCompat.dispatchApplyWindowInsets(sheet, insets)
        layout(sheet, 760, 450)
        val panel = sheet.getChildAt(0)
        assertTrue(panel.right <= 760 - 44)
        assertTrue(panel.bottom <= 450 - 50)
        val close = sheet.findViewById<View>(R.id.quickCloseButton)
        val closeBounds = relativeTo(sheet, close)
        val scroll = views(sheet).filterIsInstance<ScrollView>().single()
        val first = sheet.findViewById<View>(R.id.quickTile0)
        assertEquals(first.top, sheet.findViewById<View>(R.id.quickTile2).top)
        assertTrue(sheet.findViewById<View>(R.id.quickTile3).top > first.top)
        val last = sheet.findViewById<View>(R.id.quickTile5)
        assertTrue(last.bottom > scroll.height)
        scroll.scrollTo(0, last.bottom)
        assertEquals(closeBounds, relativeTo(sheet, close))
        assertTrue(last.bottom - scroll.scrollY <= scroll.height)
        assertFits(textViews(last).single())
    }

    @Test fun quickControlsDispatchOnlyTheirOwnActionOnceAndCloseOnlyDismisses() {
        val ctx = context(Locale.ENGLISH, 1f)
        withHost { host ->
            for (id in tileIds.drop(1) + R.id.quickTile5) {
                val events = mutableListOf<String>()
                val sheet = sheet(ctx, CoPlayPalette.DARK, onClose = { events += "close" }) { events += "$it" }
                host.setContentView(sheet)
                layout(sheet, 1920, 944)
                val one = relativeTo(sheet, sheet.findViewById(tileIds[0]))
                val two = relativeTo(sheet, sheet.findViewById(tileIds[1]))
                touch(sheet, (one.right + two.left) / 2f, one.centerY().toFloat())
                assertTrue("grid gap must not dismiss or activate", events.isEmpty())
                val tile = relativeTo(sheet, sheet.findViewById(id))
                touch(sheet, tile.exactCenterX(), tile.exactCenterY(), cancel = true)
                assertTrue(events.isEmpty())
                touch(sheet, tile.exactCenterX(), tile.exactCenterY())
                sheet.findViewById<View>(id).performClick()
                assertEquals(listOf("close", "$id"), events)
            }
            val closeEvents = mutableListOf<String>()
            val overlay = sheet(ctx, CoPlayPalette.LIGHT, onClose = { closeEvents += "close" }) { closeEvents += "$it" }
            host.setContentView(overlay)
            layout(overlay, 1920, 944)
            overlay.findViewById<View>(R.id.quickCloseButton).performClick()
            assertEquals(listOf("close"), closeEvents)
        }
    }

    @Test fun nightTileOffersAutoDayAndNightAndOnlyAppliesTheTappedMode() {
        val ctx = context(Locale.ENGLISH, 1f)
        val modes = listOf(CarPlayNightMode.SCHEDULE, CarPlayNightMode.DAY, CarPlayNightMode.NIGHT)
        for (current in modes) for (pick in modes.indices) {
            val applied = mutableListOf<CarPlayNightMode>()
            var closed = 0
            val sheet = sheet(ctx, CoPlayPalette.DARK, nightMode = current, onNightMode = applied::add, onClose = { closed++ })
            val tile = sheet.findViewById<View>(R.id.quickTile0)
            if (current.isAutomatic) assertTrue(tile.contentDescription.contains(ctx.getString(R.string.quick_control_auto_night)))
            tile.performClick()
            assertEquals(0, closed)
            assertTrue(applied.isEmpty())
            val buttons = views(sheet).filterIsInstance<CoPlayButton>().toList()
            assertEquals(3, buttons.size)
            assertTrue(buttons[modes.indexOf(current)].isSelected)
            buttons[pick].performClick()
            buttons[pick].performClick()
            assertEquals(1, closed)
            assertEquals(listOf(modes[pick]), applied)
        }
        val cancelled = sheet(ctx, CoPlayPalette.DARK, onNightMode = { error("Closing must not change the mode") })
        cancelled.findViewById<View>(R.id.quickTile0).performClick()
        cancelled.findViewById<View>(R.id.quickCloseButton).performClick()
    }

    @Test fun settingsSwitchIsOneAccessibleTargetAndWrapsAtLargeFont() {
        val ctx = context(Locale.ENGLISH, 1.45f)
        val changed = mutableListOf<Boolean>()
        val result = SettingsWidgets.createSwitchRow(
            ctx,
            "Keep the car's wireless connection available",
            "Keep using the head unit's hotspot while a supported device is connected.",
            checked = false,
            theme = SettingsTheme.card(CoPlayPalette.DARK),
            onChanged = { changed += it },
        )
        val row = result.rowView as LinearLayout
        SettingsWidgets.applyAutomotiveSwitchRow(row, CoPlayPalette.DARK)
        withHost { host ->
            host.setContentView(FrameLayout(host).apply { addView(row) })
            wrap(row, 460)
            assertTrue(row.height > 88)
            assertTrue(row.isFocusable)
            assertFalse(result.switch.isFocusable)
            val switch = result.switch
            assertTrue(switch.left > row.width / 2)
            textViews(row).filter { it !== switch }.forEach(::assertFits)
            val info = row.createAccessibilityNodeInfo()
            assertTrue(info.isCheckable)
            assertFalse(info.isChecked)
            assertTrue(info.contentDescription.startsWith("Keep the car's wireless connection available"))
            touch(row, (switch.left + switch.right) / 2f, row.height / 2f)
            assertEquals(listOf(true), changed)
            assertTrue(row.createAccessibilityNodeInfo().isChecked)
            touch(row, 32f, row.height / 2f)
            assertEquals(listOf(true, false), changed)
            switch.isEnabled = false
            touch(row, 32f, row.height / 2f)
            assertEquals(listOf(true, false), changed)
            assertFalse(row.createAccessibilityNodeInfo().isEnabled)
        }
    }

    @Test fun largeChoicesKeepOneControlAndWrapWhenSideBySideWouldClip() {
        val ctx = context(Locale.TRADITIONAL_CHINESE, 1.45f)
        val palette = CoPlayPalette.LIGHT
        val choice = SettingButton(ctx, palette.secondaryText, palette.accent, primary = false).apply {
            text = "CarPlay 連線時自動開啟車機熱點 · 每次連線時主動詢問，等待駕駛確認之後才進行操作"
            applyAutomotiveStyle(palette)
        }
        wrap(choice, 1200)
        assertTrue(choice.height >= 88)
        val wideHeight = choice.height
        wrap(choice, 350)
        assertTrue(choice.height > wideHeight)
        assertTrue(choice.text.toString().contains("駕駛確認"))
        val labels = listOf("自動", "始終使用車機熱點作為無線連線來源", "保持目前模式")
        val selections = mutableListOf<Int>()
        val track = CoPlaySurfaceViews.createSegmentedTrack(ctx, palette, labels, selectedIndex = 0,
            automotive = true, onSelected = { selections += it })
        wrap(track, 1920)
        assertEquals(LinearLayout.HORIZONTAL, track.orientation)
        wrap(track, 350)
        assertEquals(LinearLayout.VERTICAL, track.orientation)
        val options = textViews(track)
        options.forEach {
            assertTrue(it.minimumHeight >= 64)
            assertFits(it)
        }
        options[1].performClick()
        assertEquals(listOf(1), selections)
        assertTrue(options[1].isSelected)
        assertFalse(options[0].isSelected)
    }

    @Test fun automotiveNormalTextFocusAndDangerUseStrongContrast() {
        for (palette in listOf(CoPlayPalette.DARK, CoPlayPalette.LIGHT)) {
            assertTrue(ColorUtils.calculateContrast(palette.automotiveSecondaryText, palette.surface) >= 4.5)
            assertTrue(ColorUtils.calculateContrast(palette.automotiveDanger, palette.automotiveDangerSurface) >= 4.5)
            assertTrue(ColorUtils.calculateContrast(palette.automotiveOutline, palette.button) >= 3.0)
            assertTrue(ColorUtils.calculateContrast(palette.focusRing, palette.button) >= 3.0)
        }
    }

    @Test fun coPlayButtonDrawsFocusOutlineOnlyWhileFocused() {
        withHost { host ->
            val button = CoPlayButton(host).apply {
                isFocusableInTouchMode = true
                style(CoPlayButtonKind.SEGMENT_IDLE, CoPlayPalette.DARK, overlay = false)
            }
            val next = Button(host).apply { isFocusableInTouchMode = true }
            host.setContentView(LinearLayout(host).apply {
                addView(button, 160, 64)
                addView(next, 160, 64)
            })
            layout(host.findViewById(android.R.id.content), 400, 120)
            val outline = button.foreground
            outline.setBounds(0, 0, button.width, button.height)
            val bitmap = Bitmap.createBitmap(button.width, button.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)

            assertTrue(button.requestFocus())
            outline.draw(canvas)
            assertEquals(CoPlayPalette.DARK.focusRing, bitmap.getPixel(80, 1))
            assertEquals(Color.TRANSPARENT, bitmap.getPixel(80, 32))

            assertTrue(next.requestFocus())
            bitmap.eraseColor(Color.TRANSPARENT)
            outline.draw(canvas)
            assertEquals(Color.TRANSPARENT, bitmap.getPixel(80, 1))
        }
    }

    private fun withHost(block: (Activity) -> Unit) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            block(controller.get())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun sheet(
        context: Context, palette: CoPlayPalette,
        nightMode: CarPlayNightMode = if (palette.systemBarIconsAreDark) CarPlayNightMode.DAY else CarPlayNightMode.NIGHT,
        onNightMode: (CarPlayNightMode) -> Unit = {},
        onClose: () -> Unit = {},
        onAction: (Int) -> Unit = {},
    ) = QuickControlSheet(context, palette,
        nightMode = nightMode, automaticMode = CarPlayNightMode.SCHEDULE, selectNightMode = onNightMode,
        settings = { onAction(R.id.quickTile2) },
        openHome = { onAction(R.id.quickTile3) }, launcher = { onAction(R.id.quickTile4) },
        disconnect = { onAction(R.id.quickTile5) },
        nightActive = !palette.systemBarIconsAreDark, close = onClose)

    private fun context(locale: Locale, scale: Float): Context {
        val app = RuntimeEnvironment.getApplication()
        return app.createConfigurationContext(Configuration(app.resources.configuration).apply {
            setLocale(locale)
            fontScale = scale
        })
    }

    private fun relativeTo(root: ViewGroup, child: View): Rect = Rect(0, 0, child.width, child.height).also {
        root.offsetDescendantRectToMyCoords(child, it)
    }

    private fun touch(view: View, x: Float, y: Float, cancel: Boolean = false) {
        for (action in listOf(MotionEvent.ACTION_DOWN, if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP)) {
            MotionEvent.obtain(0, 0, action, x, y, 0).also {
                view.dispatchTouchEvent(it)
                it.recycle()
            }
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun assertFits(text: TextView) {
        val layout = checkNotNull(text.layout)
        assertEquals(text.text.length, layout.getLineEnd(layout.lineCount - 1))
        assertTrue((0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 })
        assertTrue("${text.text} needs ${layout.height} px, has ${text.height}",
            layout.height <= text.height - text.compoundPaddingTop - text.compoundPaddingBottom)
    }

    private fun layout(view: View, width: Int, height: Int) {
        view.measure(exact(width), exact(height))
        view.layout(0, 0, width, height)
    }

    private fun wrap(view: View, width: Int) {
        view.measure(exact(width), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, width, view.measuredHeight)
    }

    private fun exact(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)

    private fun sp(context: Context, value: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, context.resources.displayMetrics)

    private fun textViews(view: View) = views(view).filterIsInstance<TextView>().toList()

    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(views(view.getChildAt(index)))
    }

    private val tileIds = listOf(R.id.quickTile0, R.id.quickTile2, R.id.quickTile3, R.id.quickTile4)
}
