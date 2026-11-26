package run.jianyun.coplay

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.os.Looper
import androidx.appcompat.widget.SwitchCompat
import java.io.ByteArrayOutputStream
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CarPlayBlackCornerOverlayTest {
    private val context get() = RuntimeEnvironment.getApplication()

    private fun draw(mode: Int, bounds: RectF, width: Int = 200, height: Int = 100): Bitmap {
        val overlay = CarPlayBlackCornerOverlay(context).apply {
            cornerMode = mode
            setContentBounds(bounds)
            layout(0, 0, width, height)
        }
        assertFalse(overlay.isClickable)
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
            Canvas(bitmap).apply {
                drawColor(Color.MAGENTA)
                overlay.draw(this)
            }
        }
    }

    @Test fun blackCornersCoverWallpaperButNotCarPlayContentOrLetterbox() {
        val image = draw(24, RectF(20f, 10f, 180f, 90f))
        try {
            assertEquals(Color.MAGENTA, image.getPixel(0, 0))
            assertEquals(Color.BLACK, image.getPixel(20, 10))
            assertEquals(Color.BLACK, image.getPixel(179, 10))
            assertEquals(Color.BLACK, image.getPixel(20, 89))
            assertEquals(Color.BLACK, image.getPixel(179, 89))
            assertEquals(Color.MAGENTA, image.getPixel(100, 50))
            assertEquals(Color.MAGENTA, image.getPixel(100, 10))
        } finally {
            image.recycle()
        }
    }

    @Test fun disabledMaskNeverCoversPicture() {
        val image = draw(0, RectF(0f, 0f, 200f, 100f))
        try {
            for (x in listOf(0, 50, 199)) for (y in listOf(0, 50, 99)) {
                assertEquals(Color.MAGENTA, image.getPixel(x, y))
            }
        } finally {
            image.recycle()
        }
    }

    @Test fun radiusClampedForSmallPortraitOrSplitVideoAreas() {
        val image = draw(48, RectF(-40f, 0f, 40f, 20f), width = 80, height = 150)
        try {
            assertEquals(Color.MAGENTA, image.getPixel(70, 10))
            assertEquals(Color.MAGENTA, image.getPixel(0, 10))
            assertEquals(Color.BLACK, image.getPixel(39, 0))
        } finally {
            image.recycle()
        }
    }

    @Test fun op3carMaskTracksTheVideoWidthAndCoversAllFourCorners() {
        for (scale in listOf(1, 2)) {
            val width = 960 * scale
            val height = 484 * scale
            val image = draw(CarPlayBlackCornerOverlay.OP3CAR_MASK, RectF(20f, 10f, 20f + width, 10f + height),
                width + 40, height + 20)
            try {
                for (x in listOf(20, 19 + width)) for (y in listOf(10, 9 + height)) {
                    assertEquals(Color.BLACK, image.getPixel(x, y))
                }
                assertEquals(Color.BLACK, image.getPixel(20 + 5 * scale, 10 + 5 * scale))
                assertEquals(Color.MAGENTA, image.getPixel(20 + 10 * scale, 10 + 10 * scale))
                assertEquals(Color.MAGENTA, image.getPixel(20 + width / 2, 10))
                assertEquals(Color.MAGENTA, image.getPixel(19, 10))
            } finally {
                image.recycle()
            }
        }
    }

    @Test fun displaySwitchPersistsAndUpdatesTheExistingHostOverlay() {
        val host = Robolectric.buildActivity(CarPlayHostActivity::class.java).create()
        val settings = Robolectric.buildActivity(CoPlayActivity::class.java,
            Intent(context, CoPlayActivity::class.java).putExtra("page", "settings")).setup()
        try {
            val activity = settings.get()
            val overlay = activity.descendants(host.get().window.decorView).filterIsInstance<CarPlayBlackCornerOverlay>().single()
            activity.descendants(activity.window.decorView).single {
                it.contentDescription == activity.getString(R.string.settings_open_category, activity.getString(R.string.settings_display))
            }.performClick()
            val toggle = activity.descendants(activity.window.decorView).filterIsInstance<SwitchCompat>().single {
                it.contentDescription == activity.getString(R.string.settings_carplay_corner_mask)
            }
            assertTrue(toggle.isChecked)
            assertEquals(CarPlayBlackCornerOverlay.OP3CAR_MASK, overlay.cornerMode)
            toggle.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, AirPlayPersistence.loadBlackCornerRadiusDp(context))
            assertEquals(0, overlay.cornerMode)
            toggle.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(CarPlayBlackCornerOverlay.OP3CAR_MASK, AirPlayPersistence.loadBlackCornerRadiusDp(context))
            assertEquals(CarPlayBlackCornerOverlay.OP3CAR_MASK, overlay.cornerMode)
        } finally {
            settings.pause().stop().destroy()
            host.destroy()
        }
    }

    @Test fun persistenceDefaultsToOp3carAndRejectsUnknownRadius() {
        assertEquals(CarPlayBlackCornerOverlay.OP3CAR_MASK, AirPlayPersistence.loadBlackCornerRadiusDp(context))
        AirPlayPersistence.saveBlackCornerRadiusDp(context, 36)
        assertEquals(36, AirPlayPersistence.loadBlackCornerRadiusDp(context))
        context.getSharedPreferences("coplay_settings", 0).edit()
            .putInt("black_corner_radius_dp", 9999).apply()
        assertEquals(0, AirPlayPersistence.loadBlackCornerRadiusDp(context))
        AirPlayPersistence.saveBlackCornerRadiusDp(context, CarPlayBlackCornerOverlay.IPHONE_MASK)
        assertEquals(CarPlayBlackCornerOverlay.IPHONE_MASK,
            AirPlayPersistence.loadBlackCornerRadiusDp(context))
    }

    private fun syntheticMask(square: Boolean = true, colored: Boolean = false): ByteArray {
        val n = 8
        val source = Bitmap.createBitmap(n, if (square) n else 6, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until source.height) for (x in 0 until source.width) {
                val coverage = if (x == 0 && y == 0) 0
                    else if (x == 1 && y == 0) 128 else 255
                source.setPixel(x, y, if (colored) Color.rgb(coverage, 0, 0)
                    else Color.rgb(coverage, coverage, coverage))
            }
            return ByteArrayOutputStream().use { output ->
                source.compress(Bitmap.CompressFormat.PNG, 100, output)
                output.toByteArray()
            }
        } finally {
            source.recycle()
        }
    }

    @Test fun exactIphoneCoverageOverridesManualRadiusAndMirrorsToFourCorners() {
        val mask = IphoneCornerMask.decode(syntheticMask(), displayWidth = 400)!!
        assertEquals(8, mask.size)
        val overlay = CarPlayBlackCornerOverlay(context).apply {
            cornerMode = CarPlayBlackCornerOverlay.IPHONE_MASK
            setContentBounds(RectF(0f, 0f, 200f, 100f))
            layout(0, 0, 200, 100)
            setIphoneMask(mask)
        }
        val image = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
        try {
            Canvas(image).apply { drawColor(Color.MAGENTA); overlay.draw(this) }
            for ((x, y) in listOf(0 to 0, 199 to 0, 0 to 99, 199 to 99)) {
                assertTrue(Color.blue(image.getPixel(x, y)) < 200)
            }
            assertEquals(Color.MAGENTA, image.getPixel(12, 0))
            assertEquals(Color.MAGENTA, image.getPixel(100, 50))
            overlay.setIphoneMask(null)
            assertTrue(mask.blackPixels.isRecycled)
        } finally {
            image.recycle()
        }
    }

    @Test fun invalidIphoneMaskDataIsSafelyRejected() {
        assertEquals(null, IphoneCornerMask.decode(byteArrayOf(0, 1, 2), 1280))
        assertEquals(null, IphoneCornerMask.decode(syntheticMask(square = false), 1280))
        assertEquals(null, IphoneCornerMask.decode(syntheticMask(colored = true), 1280))
        assertEquals(null, IphoneCornerMask.decode(syntheticMask(), 0))
        assertEquals(null, IphoneCornerMask.decode(ByteArray(IphoneCornerMask.MAX_PNG_BYTES + 1), 1280))
    }
}
