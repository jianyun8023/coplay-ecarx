package run.jianyun.coplay.transport

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

/** Real host JNI calls: each rejected input is followed by a successful call in the same JVM. */
class LockdownJniInputTest {
    @Test fun emptyShortExtraAndUnknownTreeMetadataThrowWithoutAborting() {
        for (meta in listOf(
            intArrayOf(), intArrayOf(0), intArrayOf(3), intArrayOf(99, 0),
            intArrayOf(3, 2), intArrayOf(1, 0, 0), intArrayOf(2, 1),
        )) {
            contract("value metadata") { NativeLockdown.encodeTree(arrayOf(meta, null)) }
            assertTreeWorks()
        }
    }

    @Test fun malformedTreeAndDictionaryShapesThrowWithoutAborting() {
        for (tree in listOf(
            emptyArray(), arrayOf<Any?>(intArrayOf(1, 0)),
            arrayOf<Any?>(intArrayOf(1, 0), "value", null),
        )) {
            contract("2 fields") { NativeLockdown.encodeTree(tree) }
            assertTreeWorks()
        }
        contract("key/value pairs") {
            NativeLockdown.encodeTree(arrayOf(intArrayOf(0, 0), arrayOf("missing-value")))
        }
        assertTreeWorks()
        for (tree in listOf(
            arrayOf<Any?>(null, "value"), arrayOf<Any?>(longArrayOf(1, 0), "value"),
            arrayOf<Any?>(intArrayOf(0, 0), null), arrayOf<Any?>(intArrayOf(1, 0), 3),
            arrayOf<Any?>(intArrayOf(0, 0), arrayOf(null, tree(intArrayOf(1, 0), "value"))),
        )) {
            contract("typed input") { NativeLockdown.encodeTree(tree) }
            assertTreeWorks()
        }
    }

    @Test fun emptyAndExtraTreeIntegerPayloadsThrowWithoutAborting() {
        for (payload in listOf(longArrayOf(), longArrayOf(1, 2))) {
            contract("integer payload") { NativeLockdown.encodeTree(tree(intArrayOf(2, 0), payload)) }
            assertTreeWorks()
        }
    }

    @Test fun emptyShortExtraAndUnknownVisitorMetadataThrowWithoutAborting() {
        for (meta in listOf(
            intArrayOf(), intArrayOf(0), intArrayOf(5), intArrayOf(99),
            intArrayOf(0, -1), intArrayOf(5, 2), intArrayOf(3, 0),
        )) {
            contract("visitor metadata") { NativeLockdown.encode(visitor(token(meta))) }
            assertVisitorWorks()
        }
        for (bad in listOf(emptyArray(), arrayOf<Any?>(intArrayOf(3)), arrayOfNulls<Any>(5))) {
            contract("4 fields") { NativeLockdown.encode(visitor(bad)) }
            assertVisitorWorks()
        }
        for (meta in listOf(null, longArrayOf(3))) {
            contract("typed input") { NativeLockdown.encode(visitor(arrayOf(meta, "text", null, null))) }
            assertVisitorWorks()
        }
    }

    @Test fun emptyAndExtraVisitorIntegerPayloadsThrowWithoutAborting() {
        for (payload in listOf(longArrayOf(), longArrayOf(1, 2))) {
            contract("integer payload") {
                NativeLockdown.encode(visitor(token(intArrayOf(4), integer = payload)))
            }
            assertVisitorWorks()
        }
    }

    @Test fun dictionaryRequiresWellShapedKeyAndEndTokens() {
        for (bad in listOf(
            token(intArrayOf()), token(intArrayOf(99)), token(intArrayOf(1, 0), "key"),
            token(intArrayOf(2, 0)),
        )) {
            contract("visitor metadata") { NativeLockdown.encode(visitor(token(intArrayOf(0, 1)), bad)) }
            assertVisitorWorks()
        }
        for (bad in listOf(token(intArrayOf(2)), token(intArrayOf(3), "not-a-key"))) {
            contract("expected a key") { NativeLockdown.encode(visitor(token(intArrayOf(0, 1)), bad)) }
            assertVisitorWorks()
        }
        contract("expected an end token") {
            NativeLockdown.encode(visitor(token(intArrayOf(0, 0)), token(intArrayOf(1), "extra-key")))
        }
        assertVisitorWorks()
        for (bad in listOf(token(intArrayOf(1), "key"), token(intArrayOf(2)))) {
            contract("expected a value") { NativeLockdown.encode(visitor(bad)) }
            assertVisitorWorks()
        }
    }

    @Test fun invalidChannelLengthsAndOperationsThrowWithoutChangingState() {
        for (bad in listOf(longArrayOf(), longArrayOf(4096), longArrayOf(4096, 0, 0))) {
            for (operation in 0..2) {
                val before = bad.copyOf()
                contract("2 words") { NativeLockdown.channelState(bad, operation) }
                assertArrayEquals(before, bad)
                assertChannelWorks()
            }
        }
        for (operation in listOf(-1, 3, Int.MIN_VALUE, Int.MAX_VALUE)) {
            val state = NativeLockdown.channelCreate(4096, 5000)
            contract("channel operation") { NativeLockdown.channelState(state, operation) }
            assertArrayEquals(longArrayOf(4096, 0), state)
            assertEquals(4096L, NativeLockdown.channelState(state, 0))
        }
    }

    @Test fun invalidServiceShapesAndStagesThrowWithoutAdvancingState() {
        for (bad in listOf(emptyArray(), arrayOf<Any?>(longArrayOf(0)), arrayOfNulls<Any>(6))) {
            contract("5 fields") { NativeLockdown.serviceStep(bad, null) }
            assertServiceWorks()
        }
        for (bad in listOf(longArrayOf(), longArrayOf(0, 0))) {
            val state = service().also { it[0] = bad }
            contract("1 word") { NativeLockdown.serviceStep(state, null) }
            assertArrayEquals(bad, state[0] as LongArray)
            assertServiceWorks()
        }
        for (stage in listOf(-1L, 6L, 7L, Long.MIN_VALUE, Long.MAX_VALUE)) {
            val state = service().also { it[0] = longArrayOf(stage) }
            contract("service stage") { NativeLockdown.serviceStep(state, null) }
            assertArrayEquals(longArrayOf(stage), state[0] as LongArray)
            assertServiceWorks()
        }
    }

    @Test fun steppingAgainAfterDoneThrowsAndANewServiceStillCompletes() {
        val state = assertServiceWorks()
        contract("cannot step after Done") { NativeLockdown.serviceStep(state, null) }
        assertArrayEquals(longArrayOf(6), state[0] as LongArray)
        assertServiceWorks()
    }

    @Test fun malformedServiceResponseTreeDoesNotAdvanceTheStage() {
        val state = service()
        NativeLockdown.serviceStep(state, null)
        NativeLockdown.serviceStep(state, null)
        contract("value metadata") { NativeLockdown.serviceStep(state, tree(intArrayOf(), null)) }
        assertArrayEquals(longArrayOf(2), state[0] as LongArray)
        assertEquals(
            LockdownServiceAction.SwitchToTls(5000),
            LockdownJniEffects.serviceAction(NativeLockdown.serviceStep(state, sessionResponse())),
        )
    }

    @Test fun pendingVisitorThrowableKeepsIdentityAtEveryDictionaryPosition() {
        val tokens = listOf(
            token(intArrayOf(0, 1)), token(intArrayOf(1), "key"),
            token(intArrayOf(3), "value"), token(intArrayOf(2)),
        )
        for (throwAt in tokens.indices) {
            val failure = IOException("visitor callback $throwAt")
            var index = 0
            val source = Visitor {
                if (index == throwAt) throw failure
                tokens[index++]
            }
            assertSame(failure, assertThrows(IOException::class.java) { NativeLockdown.encode(source) })
            assertVisitorWorks()
        }
    }

    @Test fun jniArrayAccessExceptionIsPreservedSeparatelyFromCopiedVectorValidation() {
        // This existing entry fails inside GetObjectArrayElement, before any Rust Vec exists.
        assertThrows(ArrayIndexOutOfBoundsException::class.java) {
            NativeLockdown.pairWait(emptyArray(), false, 0)
        }
        val state = NativeLockdown.pairCreate("test", "host", "buid", 5000, 0)
        assertEquals(0, NativeLockdown.pairWait(state, false, 0))
    }

    @Test fun protocolFailuresKeepTheExistingErrorPath() {
        val overLimit = NativeLockdown.encode(visitor(token(intArrayOf(0, 1025))))
        val limitError = assertThrows(IphoneUsbException.Protocol::class.java) { NativeLockdown.codec(overLimit) }
        assertTrue(limitError.message!!.contains("1024 entries"))
        assertVisitorWorks()

        val state = service().also { it[0] = longArrayOf(4) }
        val action = LockdownJniEffects.serviceAction(
            NativeLockdown.serviceStep(state, tree(intArrayOf(0, 0), arrayOf("Port", tree(intArrayOf(2, 0), longArrayOf(0))))),
        )
        assertTrue(action is LockdownServiceAction.Error)
        assertTrue((action as LockdownServiceAction.Error).text.contains("invalid Port"))
        assertServiceWorks()
    }

    private fun contract(message: String, block: () -> Unit) {
        val error = assertThrows(IllegalArgumentException::class.java, block)
        assertTrue(error.message, error.message!!.startsWith("Lockdown JNI contract:"))
        assertTrue(error.message, error.message!!.contains(message))
    }

    private fun tree(meta: IntArray, value: Any?): Array<Any?> = arrayOf(meta, value)

    private fun token(meta: IntArray, text: String? = null, integer: LongArray? = null): Array<Any?> =
        arrayOf(meta, text, null, integer)

    private fun visitor(vararg tokens: Array<Any?>): Visitor {
        var index = 0
        return Visitor { tokens[index++] }
    }

    private class Visitor(private val nextToken: () -> Array<Any?>) {
        fun next(): Array<Any?> = nextToken()
    }

    private fun assertTreeWorks() {
        val value = tree(intArrayOf(0, 0), arrayOf(
            "text", tree(intArrayOf(1, 0), "ok"),
            "integer", tree(intArrayOf(2, 0), longArrayOf(Long.MIN_VALUE)),
            "boolean", tree(intArrayOf(3, 1), null),
            "data", tree(intArrayOf(4, 0), byteArrayOf(1)),
            "nested", tree(intArrayOf(0, 0), emptyArray<Any?>()),
        ))
        val xml = NativeLockdown.codec(NativeLockdown.encodeTree(value)) as String
        assertTrue(xml.contains("<integer>${Long.MIN_VALUE}</integer>"))
        assertTrue(xml.contains("<key>nested</key><dict></dict>"))
    }

    private fun assertVisitorWorks() {
        val value = LockdownPlistValue.Dictionary(linkedMapOf(
            "integer" to LockdownPlistValue.Integer(42),
            "nested" to LockdownPlistValue.Dictionary(linkedMapOf(
                "boolean" to LockdownPlistValue.Boolean(false),
                "text" to LockdownPlistValue.Text("ok"),
                "data" to LockdownPlistValue.Data(byteArrayOf(1)),
            )),
        ))
        val xml = NativeLockdown.codec(NativeLockdown.encode(LockdownXmlInput(value))) as String
        assertTrue(xml.contains("<integer>42</integer>"))
        assertTrue(xml.contains("<false/>"))
        assertTrue(xml.contains("<string>ok</string>"))
    }

    private fun assertChannelWorks() {
        val state = NativeLockdown.channelCreate(4096, 5000)
        assertEquals(4096L, NativeLockdown.channelState(state, 0))
        assertEquals(1L, NativeLockdown.channelState(state, 1))
        assertEquals(0L, NativeLockdown.channelState(state, 0))
        assertEquals(0L, NativeLockdown.channelState(state, 1))
        assertEquals(1L, NativeLockdown.channelState(state, 2))
        val detached = NativeLockdown.channelCreate(4096, 5000)
        assertEquals(0L, NativeLockdown.channelState(detached, 2))
        assertEquals(0L, NativeLockdown.channelState(detached, 0))
        assertEquals(0L, NativeLockdown.channelState(detached, 1))
        assertEquals(2L, NativeLockdown.channelState(detached, 2))
    }

    private fun service() = NativeLockdown.serviceCreate("test", "host", "buid", "service")

    private fun sessionResponse() = tree(
        intArrayOf(0, 0), arrayOf("EnableSessionSSL", tree(intArrayOf(3, 1), null)),
    )

    private fun assertServiceWorks(): Array<Any?> {
        val state = service()
        assertEquals(LockdownServiceAction.ConnectLockdown(62078, 5000),
            LockdownJniEffects.serviceAction(NativeLockdown.serviceStep(state, null)))
        assertTrue(LockdownJniEffects.serviceAction(NativeLockdown.serviceStep(state, null)) is LockdownServiceAction.Request)
        assertEquals(LockdownServiceAction.SwitchToTls(5000),
            LockdownJniEffects.serviceAction(NativeLockdown.serviceStep(state, sessionResponse())))
        assertTrue(LockdownJniEffects.serviceAction(NativeLockdown.serviceStep(state, null)) is LockdownServiceAction.Request)
        val response = tree(intArrayOf(0, 0), arrayOf("Port", tree(intArrayOf(2, 0), longArrayOf(1234))))
        assertEquals(LockdownServiceAction.ConnectService(1234, 5000, false),
            LockdownJniEffects.serviceAction(NativeLockdown.serviceStep(state, response)))
        assertEquals(LockdownServiceAction.Done,
            LockdownJniEffects.serviceAction(NativeLockdown.serviceStep(state, null)))
        return state
    }
}
