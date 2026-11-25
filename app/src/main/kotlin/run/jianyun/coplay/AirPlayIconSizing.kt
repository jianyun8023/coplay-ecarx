package run.jianyun.coplay

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream

internal object AirPlayIconSizing {
    const val MAX_PIXELS = 192

    fun fit(encoded: ByteArray): Pair<Int, ByteArray>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(encoded, 0, encoded.size, bounds)
        val size = bounds.outWidth
        if (size <= 0 || size != bounds.outHeight) return null
        if (size <= MAX_PIXELS) return size to encoded
        var sample = 1
        while (size / (sample * 2) >= MAX_PIXELS) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(encoded, 0, encoded.size,
            BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val scaled = Bitmap.createScaledBitmap(decoded, MAX_PIXELS, MAX_PIXELS, true)
        if (scaled !== decoded) decoded.recycle()
        val bytes = ByteArrayOutputStream().use { output ->
            if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, output)) null else output.toByteArray()
        }
        scaled.recycle()
        return bytes?.let { MAX_PIXELS to it }
    }
}
