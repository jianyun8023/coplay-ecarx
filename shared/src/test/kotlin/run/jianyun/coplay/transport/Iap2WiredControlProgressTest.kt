package run.jianyun.coplay.transport

import run.jianyun.coplay.iap2.session.Iap2Session
import run.jianyun.coplay.iap2.wire.Iap2Frame
import run.jianyun.coplay.mfi.Iap2MfiAuthenticationClient
import run.jianyun.coplay.mfi.MfiAuthenticator
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow

/** Executes the handshake and its retry owner, replacing only session frame I/O. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, shadows = [WiredProgressSessionShadow::class])
class Iap2WiredControlProgressTest {
    private val session = Shadow.newInstanceOf(Iap2Session::class.java)
    private val phone = Shadow.extract<WiredProgressSessionShadow>(session)
    private val events = mutableListOf<Iap2WiredControlProgress>()
    private var retryQueries = 0

    @Test fun successfulWritesDistinguishAvailabilityRepliesFromTheSingleOwnRetry() {
        phone.replies.add(Iap2Frame(0x4300, byteArrayOf()))
        val result = run()
        assertEquals(listOf(
            Iap2WiredControlProgress.IdentificationAccepted,
            Iap2WiredControlProgress.AuthenticationAccepted,
            Iap2WiredControlProgress.PowerSubscriptionsSent(2400),
            Iap2WiredControlProgress.StartSessionSent,
            Iap2WiredControlProgress.StartSessionSentAgain,
            Iap2WiredControlProgress.StartSessionSent,
        ), events)
        assertEquals(3, phone.sent.count { it.messageId == 0x4301 })
        assertEquals(1, retryQueries)
        assertEquals(3, result.carPlayStartSessionsSent)
        assertEquals(Iap2WiredControlStage.CARPLAY_START_SENT, result.stage)
        assertEquals(Iap2WiredControlTerminal.CHANNEL_CLOSED, result.terminal)
    }

    @Test fun failedFirstStartWritePublishesNoStartFact() {
        phone.failStartNumber = 1
        assertSame(phone.failure, assertThrows(IOException::class.java) { run() })
        assertEquals(3, events.size)
        assertEquals(Iap2WiredControlProgress.PowerSubscriptionsSent(2400), events.last())
        assertEquals(0, retryQueries)
    }

    @Test fun failedSecondStartWriteDoesNotPublishTheAgainFact() {
        phone.failStartNumber = 2
        assertSame(phone.failure, assertThrows(IOException::class.java) { run() })
        assertEquals(4, events.size)
        assertEquals(Iap2WiredControlProgress.StartSessionSent, events.last())
        assertEquals(1, retryQueries)
    }

    private fun run(): Iap2WiredControlResult {
        var observedStarts = 0
        return Iap2WiredControlClient(session, Iap2MfiAuthenticationClient(object : MfiAuthenticator {
            override fun protocolMajor() = 2
            override fun readCertificate(maximumOutputLength: Int) = byteArrayOf(1)
            override fun signChallenge(challenge: ByteArray): ByteArray = error("Phone accepts without a challenge")
        })).run(
            identification = Iap2IdentificationConfig("test", "test", "test", "test", "1", "1", 3),
            endpoint = Iap2WiredCarPlayEndpoint(listOf("fe80::2"), 7000, "abcd", "1.0"),
            availableCurrentMilliAmps = 2400,
            onProgress = { event ->
                if (event == Iap2WiredControlProgress.StartSessionSent ||
                    event == Iap2WiredControlProgress.StartSessionSentAgain) {
                    observedStarts++
                    assertEquals("A fact follows a successful write", observedStarts,
                        phone.sent.count { it.messageId == 0x4301 })
                }
                events += event
            },
            // Diagnostics are intentionally discarded, including identification/MFi/availability logs.
            onDiagnostic = {},
            startSessionAgain = { retryQueries++; Iap2WiredControlClient.StartAgain.SEND },
        )
    }
}

@Implements(Iap2Session::class, isInAndroidSdk = false)
class WiredProgressSessionShadow {
    val replies = ArrayDeque(listOf(0x1d00, 0x1d02, 0xaa05, 0x4300).map { Iap2Frame(it, byteArrayOf()) })
    val sent = mutableListOf<Iap2Frame>()
    val failure = IOException("scripted StartSession write failure")
    var failStartNumber: Int? = null

    @Implementation fun awaitReady(timeoutMillis: Long) = true
    @Implementation fun recv(timeoutMillis: Long): Iap2Frame? = replies.removeFirstOrNull()
    @Implementation fun isClosed() = replies.isEmpty()
    @Implementation fun send(frame: Iap2Frame, timeoutMillis: Long) {
        if (frame.messageId == 0x4301 && sent.count { it.messageId == 0x4301 } + 1 == failStartNumber) {
            throw failure
        }
        sent += frame
    }
}
