package run.jianyun.coplay.hud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import run.jianyun.coplay.hud.JunctionImageRecognizer.Update
import java.nio.ByteBuffer

class JunctionImageRecognizerDeviceTest {
    @Test fun writesOpaqueRgbaAndReusesAnUnchangedCrop() {
        val frame = ByteBuffer.allocateDirect(STRIDE * (HEIGHT - 1) + WIDTH * 4)
        frame.fill(0, 0, WIDTH, HEIGHT, 0x283642)
        frame.fill(136, 18, 180, 158, 0)
        frame.fill(150, 52, 152, 55, 0x99b9c3)
        frame.fill(150, 107, 152, 48, 0x39404b)
        frame.fill(202, 121, 48, 34, 0x3977d5)
        frame.fill(150, 155, 152, 14, 0x030c20)
        frame.fill(150, 169, 152, 7, 0x104b96)

        JunctionImageRecognizer().use { capture ->
            assertSame(Update.Hide, capture.sample(frame, WIDTH, HEIGHT, STRIDE, 1, 1))
            assertSame(Update.Keep, capture.sample(frame, WIDTH, HEIGHT, STRIDE, 1, 2))
            val shown = capture.sample(frame, WIDTH, HEIGHT, STRIDE, 2, 3) as Update.Show
            assertEquals(3 + VISIBLE_NANOS, shown.visibleUntilNanos)
            val first = shown.bitmap
            assertEquals(152, first.width)
            assertEquals(103, first.height)
            assertEquals(0xFF99B9C3.toInt(), first.getPixel(0, 0))
            assertEquals(0xFF3977D5.toInt(), first.getPixel(70, 80))
            val extended = capture.sample(frame, WIDTH, HEIGHT, STRIDE, 3, 4) as Update.Extend
            assertEquals(4 + VISIBLE_NANOS, extended.visibleUntilNanos)

            frame.fill(150, 52, 1, 1, 0x89a9b3)
            val next = (capture.sample(frame, WIDTH, HEIGHT, STRIDE, 4, 5) as Update.Show).bitmap
            assertNotSame(first, next)
            assertEquals(0xFF89A9B3.toInt(), next.getPixel(0, 0))
            assertEquals(0xFF99B9C3.toInt(), first.getPixel(0, 0))
            assertSame(Update.Hide, capture.sample(null, WIDTH, HEIGHT, 0, 5, 6))
        }
    }

    private fun ByteBuffer.fill(x: Int, y: Int, width: Int, height: Int, rgb: Int) {
        for (row in y until y + height) for (col in x until x + width) {
            val pixel = row * STRIDE + col * 4
            put(pixel, (rgb ushr 16).toByte())
            put(pixel + 1, (rgb ushr 8).toByte())
            put(pixel + 2, rgb.toByte())
            put(pixel + 3, 0xFF.toByte())
        }
    }

    private companion object {
        const val WIDTH = 640
        const val HEIGHT = 360
        const val STRIDE = WIDTH * 4 + 64
        const val VISIBLE_NANOS = 800_000_000L
    }
}
