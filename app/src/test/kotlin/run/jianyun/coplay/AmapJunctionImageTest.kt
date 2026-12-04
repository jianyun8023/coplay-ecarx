package run.jianyun.coplay

import java.nio.ByteBuffer
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmapJunctionImageTest {
    @Test fun findsTheColoredImageWhenTheNavigationCardMoves() {
        for ((left, top) in listOf(40 to 48, 10 to 84)) {
            val pixels = frame(left, top, yellowRoute = true)
            val bounds = AmapJunctionImage.find(pixels, WIDTH, HEIGHT, STRIDE)
            assertNotNull(bounds)
            requireNotNull(bounds)
            assertTrue(bounds.x in left..left + 3)
            assertTrue(bounds.y in top..top + 3)
            assertTrue(bounds.width in 168..176)
            assertTrue(bounds.height in 104..112)
        }
    }

    @Test fun leavesTheDisplayClearWithoutAnImageAndRouteLine() {
        assertNull(AmapJunctionImage.find(ByteBuffer.allocate(STRIDE * HEIGHT), WIDTH, HEIGHT, STRIDE))
        assertNull(AmapJunctionImage.find(frame(40, 48, yellowRoute = false), WIDTH, HEIGHT, STRIDE))
    }

    private fun frame(left: Int, top: Int, yellowRoute: Boolean): ByteBuffer {
        val pixels = ByteBuffer.allocate(STRIDE * HEIGHT)
        for (y in top until top + 112) {
            for (x in left until left + 176) {
                val index = y * STRIDE + x * 4
                val route = yellowRoute && x in left + 83..left + 93 && y >= top + 32
                pixels.put(index, if (route) 250.toByte() else 75.toByte())
                pixels.put(index + 1, if (route) 196.toByte() else 151.toByte())
                pixels.put(index + 2, if (route) 6.toByte() else 124.toByte())
            }
        }
        return pixels
    }

    private companion object {
        const val WIDTH = 640
        const val HEIGHT = 360
        const val STRIDE = WIDTH * 4 + 64
    }
}
