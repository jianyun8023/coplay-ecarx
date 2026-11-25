package run.jianyun.coplay.transport

import run.jianyun.coplay.orchestration.CarPlayStatus
import run.jianyun.coplay.orchestration.ConnectionRecovery

import run.jianyun.coplay.network.WirelessStartupException
import run.jianyun.coplay.network.WirelessStartupFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothRadioCheckTest {
    @Test fun aRadioThatIsOnLetsTheAttemptGoOn() {
        assertNull(BluetoothRadioCheck.blocker(adapterPresent = true, enabled = true, pausedByCoPlay = false))
    }

    @Test fun aRadioThatIsOffStopsTheAttemptBeforeTheHotspot() {
        assertEquals(
            BluetoothRadioCheck.RADIO_OFF,
            BluetoothRadioCheck.blocker(adapterPresent = true, enabled = false, pausedByCoPlay = false),
        )
    }

    @Test fun aRadioThatCoPlayPausedDoesNotStopTheAttempt() {
        assertNull(BluetoothRadioCheck.blocker(adapterPresent = true, enabled = false, pausedByCoPlay = true))
    }

    @Test fun aHeadUnitWithoutAnAdapterStopsTheAttemptWhateverElseIsKnown() {
        for (paused in listOf(false, true)) {
            assertEquals(
                BluetoothRadioCheck.NO_ADAPTER,
                BluetoothRadioCheck.blocker(adapterPresent = false, enabled = false, pausedByCoPlay = paused),
            )
        }
    }

    @Test fun aMissingAdapterStopsTheAttemptsWithItsCause() {
        val failure = BluetoothRadioCheck.failure(BluetoothRadioCheck.NO_ADAPTER)
        assertTrue(failure is WirelessStartupException)
        assertEquals(WirelessStartupFailure.BLUETOOTH_UNUSABLE, (failure as WirelessStartupException).reason)
        assertEquals(ConnectionRecovery.STARTUP_STOP,
            CarPlayStatus.Failed(failure.message.orEmpty(), startupFailure = failure.reason).recovery.action)
        assertEquals(BluetoothRadioCheck.NO_ADAPTER, failure.message)
        assertTrue(BluetoothRadioCheck.NO_ADAPTER.startsWith("Bluetooth adapter is unavailable"))
        assertTrue(BluetoothRadioCheck.NO_ADAPTER.contains(BluetoothLinkCheck.NO_SOCKETS_MARK))
    }

    @Test fun aRadioThatIsOffCarriesItsFailureKind() {
        val failure = BluetoothRadioCheck.failure(BluetoothRadioCheck.RADIO_OFF)
        assertFalse(failure is WirelessStartupException)
        assertEquals(TransportFailureKind.BLUETOOTH_OFF, TransportFailureKind.from(failure))
        assertEquals(BluetoothRadioCheck.RADIO_OFF, failure.message)
    }

    @Test fun theRequestCarriesTheWordsTheHostScreenLooksFor() {
        assertTrue(BluetoothRadioCheck.RADIO_OFF.contains(BluetoothRadioCheck.RADIO_OFF_MARK))
    }

    @Test fun blockerForStateHandlesAllAdapterStatesAndPauseSemantics() {
        assertEquals(
            BluetoothRadioCheck.RADIO_OFF,
            BluetoothRadioCheck.blockerForState(
                adapterPresent = true,
                state = android.bluetooth.BluetoothAdapter.STATE_OFF,
                pausedByCoPlay = false,
            ),
        )

        assertEquals(
            BluetoothRadioCheck.RADIO_OFF,
            BluetoothRadioCheck.blockerForState(
                adapterPresent = true,
                state = android.bluetooth.BluetoothAdapter.STATE_TURNING_OFF,
                pausedByCoPlay = false,
            ),
        )

        assertNull(
            BluetoothRadioCheck.blockerForState(
                adapterPresent = true,
                state = android.bluetooth.BluetoothAdapter.STATE_OFF,
                pausedByCoPlay = true,
            ),
        )
        assertNull(
            BluetoothRadioCheck.blockerForState(
                adapterPresent = true,
                state = android.bluetooth.BluetoothAdapter.STATE_TURNING_OFF,
                pausedByCoPlay = true,
            ),
        )

        assertNull(
            BluetoothRadioCheck.blockerForState(
                adapterPresent = true,
                state = android.bluetooth.BluetoothAdapter.STATE_TURNING_ON,
                pausedByCoPlay = false,
            ),
        )

        assertNull(
            BluetoothRadioCheck.blockerForState(
                adapterPresent = true,
                state = android.bluetooth.BluetoothAdapter.STATE_ON,
                pausedByCoPlay = false,
            ),
        )

        assertEquals(
            BluetoothRadioCheck.NO_ADAPTER,
            BluetoothRadioCheck.blockerForState(
                adapterPresent = false,
                state = null,
                pausedByCoPlay = false,
            ),
        )
        assertEquals(
            BluetoothRadioCheck.NO_ADAPTER,
            BluetoothRadioCheck.blockerForState(
                adapterPresent = false,
                state = null,
                pausedByCoPlay = true,
            ),
        )
    }
}
