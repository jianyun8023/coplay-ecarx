package run.jianyun.coplay

import android.graphics.Bitmap
import java.nio.ByteBuffer

internal object AmapJunctionImage {
    data class Bounds(val x: Int, val y: Int, val width: Int, val height: Int)

    fun find(rgba: ByteBuffer, width: Int, height: Int, stride: Int): Bounds? {
        if (width < 320 || height < 180 || stride < width * 4 ||
            rgba.remaining().toLong() < (height - 1L) * stride + width * 4L) return null

        val step = maxOf(2, width / 480)
        val searchRight = width / 2
        for (y in height / 11 until height * 2 / 5 step step) {
            var start = -1
            for (x in 0 until searchRight step step) {
                if (isGreen(rgba, y * stride + 4 * x)) {
                    if (start < 0) start = x
                    continue
                }
                if (start < 0) continue
                val left = start
                start = -1
                val span = x - left
                if (span !in width / 7..width / 3) continue
                val topEdge = y - step
                if (isGreen(rgba, topEdge * stride + 4 * (left + span / 4)) ||
                    isGreen(rgba, topEdge * stride + 4 * (left + span * 3 / 4))) continue

                val imageHeight = span * 16 / 25
                val bottom = y + imageHeight
                if (bottom >= height || !isGreen(rgba, (y + step) * stride + 4 * (left + span / 2))) continue
                val lowerRow = (bottom - step * 2) * stride
                if (!isGreen(rgba, lowerRow + 4 * (left + span / 8)) &&
                    !isGreen(rgba, lowerRow + 4 * (left + span * 7 / 8))) continue

                var routePixels = 0
                for (routeY in y + imageHeight / 6 until bottom step step) {
                    for (routeX in left + step until x - step step step) {
                        val index = routeY * stride + 4 * routeX
                        val red = rgba.get(index).toInt() and 0xff
                        val green = rgba.get(index + 1).toInt() and 0xff
                        val blue = rgba.get(index + 2).toInt() and 0xff
                        if (red >= 175 && green >= 110 && red - blue >= 95 && green - blue >= 65) {
                            routePixels++
                        }
                    }
                }
                if (routePixels >= span / step) return Bounds(left + step, y + step, span - 2 * step, imageHeight - 2 * step)
            }
        }
        return null
    }

    fun bitmap(rgba: ByteBuffer, stride: Int, bounds: Bounds): Bitmap {
        val width = minOf(bounds.width, 330)
        val height = bounds.height * width / bounds.width
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val row = (bounds.y + y * bounds.height / height) * stride
            for (x in 0 until width) {
                val index = row + 4 * (bounds.x + x * bounds.width / width)
                val red = rgba.get(index).toInt() and 0xff
                val green = rgba.get(index + 1).toInt() and 0xff
                val blue = rgba.get(index + 2).toInt() and 0xff
                pixels[y * width + x] = (0xff shl 24) or (red shl 16) or (green shl 8) or blue
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun isGreen(rgba: ByteBuffer, index: Int): Boolean {
        val red = rgba.get(index).toInt() and 0xff
        val green = rgba.get(index + 1).toInt() and 0xff
        val blue = rgba.get(index + 2).toInt() and 0xff
        return green >= 85 && green - red in 30..120 && green - blue in 15..65 && blue - red >= 10
    }
}
