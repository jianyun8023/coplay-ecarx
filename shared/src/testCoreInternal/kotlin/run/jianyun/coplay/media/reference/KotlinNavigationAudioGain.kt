package run.jianyun.coplay.media.reference

import kotlin.math.pow
import kotlin.math.roundToInt

object KotlinNavigationAudioGain {
    const val MIN_DB = -20
    const val MAX_DB = 0

    fun clamp(db: Int): Int = db.coerceIn(MIN_DB, MAX_DB)

    fun linear(db: Int): Float = 10.0.pow(clamp(db) / 20.0).toFloat()

    fun scalePcm16(data: ByteArray, offset: Int, length: Int, db: Int) {
        val gain = linear(db)
        if (gain >= 1f) return
        val end = offset + (length and 1.inv())
        var i = offset
        while (i < end) {
            val sample = (data[i + 1].toInt() shl 8) or (data[i].toInt() and 0xff)
            val scaled = (sample * gain).roundToInt()
            data[i] = scaled.toByte()
            data[i + 1] = (scaled shr 8).toByte()
            i += 2
        }
    }
}
