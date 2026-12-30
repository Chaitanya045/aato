package page.sharath.aato.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class OverlayInputHoldGateTest {

    @Test
    fun `proceeds immediately when hold is not active`() {
        val gate = OverlayInputHoldGate()
        val waitingEvents = CopyOnWriteArrayList<Boolean>()

        val outcome = gate.awaitRelease(
            isCancelled = { false },
            onWaitingChanged = { waitingEvents.add(it) },
        )

        assertEquals(OverlayInputHoldGate.Outcome.PROCEED, outcome)
        assertTrue(waitingEvents.isEmpty())
        assertFalse(gate.isWaiting)
    }

    @Test
    fun `blocks until overlay input hold is released then proceeds`() {
        val gate = OverlayInputHoldGate()
        gate.setHoldActive(true)

        val enteredWait = CountDownLatch(1)
        val done = CountDownLatch(1)
        val outcomeRef = AtomicReference<OverlayInputHoldGate.Outcome?>()
        val waitingEvents = CopyOnWriteArrayList<Boolean>()

        val worker = Thread {
            val res = gate.awaitRelease(
                isCancelled = { false },
                onWaitingChanged = { waiting ->
                    waitingEvents.add(waiting)
                    if (waiting) enteredWait.countDown()
                },
                pollMs = 20L,
            )
            outcomeRef.set(res)
            done.countDown()
        }
        worker.start()

        assertTrue("worker should enter wait state", enteredWait.await(1, TimeUnit.SECONDS))
        assertTrue(gate.isWaiting)
        assertFalse("worker must stay paused while hold is active", done.await(60, TimeUnit.MILLISECONDS))

        gate.setHoldActive(false)
        assertTrue("worker should wake up promptly on release", done.await(1, TimeUnit.SECONDS))
        assertEquals(OverlayInputHoldGate.Outcome.PROCEED, outcomeRef.get())
        assertFalse(gate.isWaiting)
        assertEquals(listOf(true, false), waitingEvents)
    }

    @Test
    fun `wakes with SKIPPED_BY_STEER when user submits a steering message while waiting`() {
        val gate = OverlayInputHoldGate()
        gate.setHoldActive(true)

        val enteredWait = CountDownLatch(1)
        val done = CountDownLatch(1)
        val outcomeRef = AtomicReference<OverlayInputHoldGate.Outcome?>()

        val worker = Thread {
            val res = gate.awaitRelease(
                isCancelled = { false },
                onWaitingChanged = { if (it) enteredWait.countDown() },
                pollMs = 20L,
            )
            outcomeRef.set(res)
            done.countDown()
        }
        worker.start()

        assertTrue(enteredWait.await(1, TimeUnit.SECONDS))
        gate.notifySteered()
        gate.setHoldActive(false)

        assertTrue(done.await(1, TimeUnit.SECONDS))
        assertEquals(OverlayInputHoldGate.Outcome.SKIPPED_BY_STEER, outcomeRef.get())
        assertFalse(gate.isWaiting)
    }

    @Test
    fun `steer fired when no worker is waiting does not skip future actions`() {
        val gate = OverlayInputHoldGate()
        gate.setHoldActive(true)
        gate.notifySteered()
        gate.setHoldActive(false)

        assertEquals(OverlayInputHoldGate.Outcome.PROCEED, gate.awaitRelease())
    }

    @Test
    fun `wakes with CANCELLED when run is stopped while waiting`() {
        val gate = OverlayInputHoldGate()
        gate.setHoldActive(true)
        val cancelled = AtomicBoolean(false)

        val enteredWait = CountDownLatch(1)
        val done = CountDownLatch(1)
        val outcomeRef = AtomicReference<OverlayInputHoldGate.Outcome?>()

        val worker = Thread {
            val res = gate.awaitRelease(
                isCancelled = { cancelled.get() },
                onWaitingChanged = { if (it) enteredWait.countDown() },
                pollMs = 20L,
            )
            outcomeRef.set(res)
            done.countDown()
        }
        worker.start()

        assertTrue(enteredWait.await(1, TimeUnit.SECONDS))
        cancelled.set(true)
        gate.wakeAll()

        assertTrue(done.await(1, TimeUnit.SECONDS))
        assertEquals(OverlayInputHoldGate.Outcome.CANCELLED, outcomeRef.get())
        assertFalse(gate.isWaiting)
    }
}
