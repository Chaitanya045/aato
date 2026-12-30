package page.sharath.aato.core

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Cooperative synchronization gate that pauses background UI-gesture suspension while the user
 * is actively typing in or interacting with a floating overlay surface (Skydive inline input or
 * Floating Chat Drawer), so agent taps/swipes never tear down the overlay or dismiss the keyboard.
 */
class OverlayInputHoldGate {
    enum class Outcome {
        PROCEED,
        SKIPPED_BY_STEER,
        CANCELLED,
    }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var holdActive: Boolean = false
    private var waitingCount: Int = 0
    private var steerVersion: Long = 0L

    val isHoldActive: Boolean
        get() = lock.withLock { holdActive }

    val isWaiting: Boolean
        get() = lock.withLock { waitingCount > 0 }

    fun setHoldActive(active: Boolean) {
        lock.withLock {
            if (holdActive == active) return
            holdActive = active
            if (!active) {
                changed.signalAll()
            }
        }
    }

    /**
     * Signals that the user submitted a steering message while interacting with the overlay.
     * Any currently waiting gesture wakes up and receives [Outcome.SKIPPED_BY_STEER] so the
     * stale pre-steer tap/swipe is not dispatched after the user redirected the agent.
     */
    fun notifySteered() {
        lock.withLock {
            if (waitingCount > 0) {
                steerVersion++
                changed.signalAll()
            }
        }
    }

    /** Wakes any waiting worker immediately (e.g. when a run is stopped or the overlay is destroyed). */
    fun wakeAll() {
        lock.withLock {
            changed.signalAll()
        }
    }

    /**
     * Blocks the calling worker thread while [isHoldActive] is true, polling [isCancelled] every
     * [pollMs] ms so external cancellation flags wake promptly. Never call on the UI thread.
     */
    fun awaitRelease(
        isCancelled: () -> Boolean = { false },
        onWaitingChanged: ((Boolean) -> Unit)? = null,
        pollMs: Long = 120L,
    ): Outcome {
        if (isCancelled()) return Outcome.CANCELLED
        val startSteerVersion: Long
        var enteredWait = false
        lock.withLock {
            if (!holdActive) return Outcome.PROCEED
            startSteerVersion = steerVersion
            waitingCount++
            enteredWait = true
        }
        onWaitingChanged?.invoke(true)
        try {
            lock.withLock {
                while (true) {
                    if (isCancelled()) return Outcome.CANCELLED
                    if (steerVersion != startSteerVersion) return Outcome.SKIPPED_BY_STEER
                    if (!holdActive) return Outcome.PROCEED
                    try {
                        changed.await(pollMs.coerceAtLeast(10L), TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return Outcome.CANCELLED
                    }
                }
            }
        } finally {
            val stillWaiting = lock.withLock {
                if (enteredWait) {
                    waitingCount = (waitingCount - 1).coerceAtLeast(0)
                }
                waitingCount > 0
            }
            if (!stillWaiting) {
                onWaitingChanged?.invoke(false)
            }
        }
    }
}
