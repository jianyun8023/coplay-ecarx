package run.jianyun.coplay.compat

import java.util.Base64
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class Base64CompatTest {
    private val random = Random(7)

    @Test fun encodeAndDecodeMatchJavaBase64() {
        for (length in listOf(0, 1, 2, 3, 4, 5, 255, 256, 257, 299)) {
            val bytes = if (length == 256) ByteArray(256) { it.toByte() } else random.nextBytes(length)
            val encoded = Base64.getEncoder().encodeToString(bytes)

            assertEquals("encode $length", encoded, Base64Compat.encode(bytes))
            assertArrayEquals("decode $length", bytes, Base64Compat.decode(encoded))
            assertArrayEquals("unpadded $length", bytes, Base64Compat.decode(encoded.trimEnd('=')))
        }
    }

    @Test fun mimeLineWrappingAndDecodingMatchJavaAtLineBoundaries() {
        val encoder = Base64.getMimeEncoder(64, byteArrayOf('\n'.code.toByte()))
        for (length in listOf(0, 1, 2, 3, 47, 48, 49, 56, 57, 58, 96, 114, 599)) {
            val bytes = random.nextBytes(length)
            assertEquals("wrap $length", encoder.encodeToString(bytes), Base64Compat.encodeLines(bytes, 64, "\n"))
            val pem = "\r\n" + Base64.getMimeEncoder().encodeToString(bytes) + "\n"
            val ascii = pem.toByteArray(Charsets.US_ASCII)
            assertArrayEquals("MIME $length", Base64.getMimeDecoder().decode(ascii), Base64Compat.decodeMime(ascii))
        }
    }

    @Test fun invalidInputIsRejectedLikeJava() {
        for (invalid in listOf("A", "AB=", "A===", "AB==C", "AB C", "ABC*", "=AAA", "ABCDE")) {
            assertThrows(IllegalArgumentException::class.java) { Base64.getDecoder().decode(invalid) }
            assertThrows(invalid, IllegalArgumentException::class.java) { Base64Compat.decode(invalid) }
        }
    }
}
