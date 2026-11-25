package run.jianyun.coplay.orchestration

import run.jianyun.coplay.transport.Iap2WiredControlClient.StartAgain
import org.junit.Assert.assertEquals
import org.junit.Test

class WiredStartAgainTest {
    private val second = 1_000_000_000L

    private fun decide(now: Long, opened: Long?, active: Boolean = false, tried: Boolean = false, sent: Long = 0) =
        WiredStartAgain.decide(now, sent, opened, active, tried)

    @Test fun nothingHappensWhileTheIphoneKeepsTheLinkClosed() {
        assertEquals(StartAgain.WAIT, decide(now = 40 * second, opened = null))
    }

    @Test fun anIphoneThatStaysSilentOnTheOpenedLinkIsAskedAgain() {
        assertEquals(StartAgain.WAIT, decide(now = 21 * second, opened = 20 * second))
        assertEquals(StartAgain.SEND, decide(now = 22 * second, opened = 20 * second))
    }

    @Test fun anIphoneThatConnectsAfterTheLinkOpensIsLeftAlone() {
        assertEquals(StartAgain.DONE, decide(now = 22 * second, opened = 20 * second, tried = true))
    }

    @Test fun aLinkOpenBeforeTheRequestIsNotAskedAgain() {
        assertEquals(StartAgain.DONE, decide(now = 10 * second, opened = 3 * second, sent = 5 * second))
    }

    @Test fun anActiveSessionEndsTheQuestion() {
        assertEquals(StartAgain.DONE, decide(now = 22 * second, opened = 20 * second, active = true))
        assertEquals(StartAgain.DONE, decide(now = 5 * second, opened = null, active = true))
    }
}
