package run.jianyun.coplay.media

import org.junit.Assert.*
import org.junit.Test

class DecoderInputPumpTest {
    @Test fun fullOutputMustBeDrainedWhileRetryingTheSameInput() {
        var heldOutputs = 2
        var dequeues = 0
        val submitted = mutableListOf<Int>()
        for (frame in 1..3) {
            val index = DecoderInputPump.acquire(
                running = { true },
                drain = { if (heldOutputs > 0) heldOutputs-- },
                dequeue = { dequeues++; if (heldOutputs > 0) -1 else 0 },
            )
            assertEquals(0, index)
            submitted.add(frame)
            heldOutputs = 2
        }
        assertEquals(listOf(1, 2, 3), submitted)
        assertEquals(6, dequeues)
    }

    @Test fun stalledDecoderHasFiniteWaitAndShutdownCancelsImmediately() {
        var time = 0L
        var attempts = 0
        assertEquals(-1, DecoderInputPump.acquire(
            running = { true }, drain = {}, dequeue = { attempts++; -1 },
            nanoTime = { time.also { time += 10 } }, timeoutNs = 30,
        ))
        assertEquals(3, attempts)
        assertEquals(-1, DecoderInputPump.acquire(running = { false }, drain = { fail() }, dequeue = { fail(); 0 }))
    }

    @Test fun aWaitShorterThanOneDrainStillDrainsAndRetriesOnce() {
        var time = 0L
        var drains = 0
        var dequeues = 0
        assertEquals(-1, DecoderInputPump.acquire(
            running = { true }, drain = { drains++; time += 260 }, dequeue = { dequeues++; -1 },
            nanoTime = { time }, timeoutNs = 100,
        ))
        assertEquals(1, drains)
        assertEquals(1, dequeues)
        time = 0
        assertEquals(4, DecoderInputPump.acquire(
            running = { true }, drain = { time += 260 }, dequeue = { 4 },
            nanoTime = { time }, timeoutNs = 100,
        ))
    }
}
