package run.jianyun.coplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeMediaLoadFailureTest {
    @Test fun theOriginalLoadFailureReachesTheEntryAndProductionCallersUnchanged() {
        NativeMedia.requireAvailable()
        assertTrue(NativeMedia.available)
        assertEquals(64, AirPlayCrypto.sha512(byteArrayOf(1)).size)

        val delegate = NativeMedia.javaClass.getDeclaredField("load\$delegate")
            .apply { isAccessible = true }.get(NativeMedia)
        val valueField = delegate.javaClass.declaredFields
            .first { it.name == "_value" || it.name == "value" }
            .apply { isAccessible = true }
        val original = valueField.get(delegate)
        val known = UnsatisfiedLinkError("known native load failure for tests")
        val identity = AirPlayIdentity.generate()
        try {
            valueField.set(delegate, Result.failure<Unit>(known))
            assertFalse(NativeMedia.available)
            assertSame(known, NativeMedia.loadError)
            assertSame(known, runCatching { NativeMedia.requireAvailable() }.exceptionOrNull())
            assertSame(known, runCatching { AirPlayCrypto.prepare() }.exceptionOrNull())
            assertSame(known, runCatching { PairSetup(identity, PairingStore()).handle(ByteArray(0)) }.exceptionOrNull())
        } finally {
            @Suppress("UNCHECKED_CAST")
            valueField.set(delegate, original)
        }
        assertTrue(NativeMedia.available)
        assertEquals(64, AirPlayCrypto.sha512(byteArrayOf(2)).size)
    }
}
