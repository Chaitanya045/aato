package page.sharath.aato.core

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/**
 * Pure-JVM structural UI settle engine replacing fixed 320ms sleeps.
 *
 * Hashes visible UI structure (package, window layers, widget classes, viewIds, quantized bounds,
 * and normalized text excluding wall-clock digits) with SHA-256 and waits until consecutive
 * snapshots stabilize within an action-specific budget.
 */
object StructuralUiSettle {
    private val CLOCK_TIME_REGEX = Regex("\\b\\d{1,2}:\\d{2}(?::\\d{2})?(?:\\s?[AP]M)?\\b", RegexOption.IGNORE_CASE)
    private val RELATIVE_TIME_REGEX = Regex("\\b(?:\\d+\\s*(?:s|sec|secs|second|seconds|m|min|mins|minute|minutes|h|hr|hrs|hour|hours)\\s*ago|just now)\\b", RegexOption.IGNORE_CASE)
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    data class SettleBudget(
        val minWaitMs: Long,
        val quietWindowMs: Long,
        val maxWaitMs: Long,
        val pollIntervalMs: Long = 85L,
        val staleUnchangedWaitMs: Long = 420L,
    )

    data class SettleResult(
        val settled: Boolean,
        val elapsedMs: Long,
        val samples: Int,
        val finalDigest: String,
        val changedFromBefore: Boolean,
    )

    data class DigestObservation(
        val digest: String,
        val packageName: String = "",
        val interactiveCount: Int = 0,
        val meaningfulCount: Int = 0,
        val hasLoadingIndicator: Boolean = false,
        val hasSplashOverlay: Boolean = false,
    ) {
        /** True when the screen shows only a splash overlay or a full-screen spinner with zero interactive elements. */
        val isLoadingOnly: Boolean
            get() = hasSplashOverlay || (hasLoadingIndicator && interactiveCount == 0)

        /** True when the target window has mounted no interactive or readable content yet (blank/logo splash). */
        val isSplashOrBlank: Boolean
            get() = hasSplashOverlay || (meaningfulCount == 0 && interactiveCount == 0)

        /** True once the screen presents usable content past splash/spinner states. */
        val isReadyForInteraction: Boolean
            get() = !hasSplashOverlay && (interactiveCount > 0 || (meaningfulCount >= 2 && !hasLoadingIndicator))
    }

    data class LaunchBudget(
        val targetAppearTimeoutMs: Long = 3_500L,
        val totalTimeoutMs: Long = 6_000L,
        val pollIntervalMs: Long = 75L,
        val postReadyQuietMs: Long = 180L,
        val postReadyMaxMs: Long = 900L,
    )

    data class LaunchResult(
        val targetReached: Boolean,
        val ready: Boolean,
        val settled: Boolean,
        val elapsedMs: Long,
        val samples: Int,
        val finalPackage: String,
        val stage: String,
    )

    data class DigestNode(
        val windowType: String,
        val windowLayer: Int,
        val className: String,
        val viewId: String,
        val text: String,
        val contentDesc: String,
        val stateDesc: String,
        val normLeft: Int,
        val normTop: Int,
        val normRight: Int,
        val normBottom: Int,
        val clickable: Boolean,
        val editable: Boolean,
        val scrollable: Boolean,
        val checkable: Boolean,
        val checked: Boolean,
        val enabled: Boolean,
    )

    fun budgetForAction(actionKind: String): SettleBudget = when (actionKind.lowercase(Locale.ROOT)) {
        "open", "openurl", "intent", "settings" -> SettleBudget(
            minWaitMs = 160L,
            quietWindowMs = 180L,
            maxWaitMs = 1_800L,
            pollIntervalMs = 75L,
            staleUnchangedWaitMs = 480L,
        )
        "tap", "click", "longpress", "tap_text", "key" -> SettleBudget(
            minWaitMs = 90L,
            quietWindowMs = 170L,
            maxWaitMs = 1_800L,
            pollIntervalMs = 70L,
            staleUnchangedWaitMs = 380L,
        )
        "scroll", "swipe", "scroll_to" -> SettleBudget(
            minWaitMs = 110L,
            quietWindowMs = 160L,
            maxWaitMs = 1_100L,
            pollIntervalMs = 70L,
            staleUnchangedWaitMs = 320L,
        )
        "type" -> SettleBudget(
            minWaitMs = 70L,
            quietWindowMs = 130L,
            maxWaitMs = 900L,
            pollIntervalMs = 65L,
            staleUnchangedWaitMs = 260L,
        )
        else -> SettleBudget(
            minWaitMs = 100L,
            quietWindowMs = 170L,
            maxWaitMs = 1_200L,
            pollIntervalMs = 70L,
            staleUnchangedWaitMs = 360L,
        )
    }

    fun normalizeVolatileText(raw: String): String {
        if (raw.isBlank()) return ""
        return raw
            .replace(CLOCK_TIME_REGEX, "<TIME>")
            .replace(RELATIVE_TIME_REGEX, "<RELTIME>")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
            .lowercase(Locale.ROOT)
    }

    fun computeSnapshotDigest(snapshot: SurfaceDriver.Snapshot): String {
        val sw = snapshot.state.width.coerceAtLeast(1)
        val sh = snapshot.state.height.coerceAtLeast(1)
        val nodes = snapshot.elements.map { e ->
            DigestNode(
                windowType = e.windowType,
                windowLayer = e.windowLayer,
                className = e.className,
                viewId = e.viewId,
                text = e.text,
                contentDesc = e.contentDesc,
                stateDesc = e.stateDesc,
                normLeft = (e.bounds.left * 1000) / sw,
                normTop = (e.bounds.top * 1000) / sh,
                normRight = (e.bounds.right * 1000) / sw,
                normBottom = (e.bounds.bottom * 1000) / sh,
                clickable = e.clickable,
                editable = e.editable,
                scrollable = e.scrollable,
                checkable = e.checkable,
                checked = e.checked,
                enabled = e.enabled,
            )
        }
        return computeNodesDigest(snapshot.state.packageName, nodes)
    }

    fun computeNodesDigest(packageName: String, nodes: List<DigestNode>): String {
        val sorted = nodes.sortedWith(
            compareByDescending<DigestNode> { it.windowLayer }
                .thenBy { it.normTop / 8 }
                .thenBy { it.normLeft / 8 }
                .thenBy { it.viewId }
                .thenBy { it.className },
        )
        val md = MessageDigest.getInstance("SHA-256")
        md.update(packageName.lowercase(Locale.ROOT).toByteArray(StandardCharsets.UTF_8))
        md.update('\n'.code.toByte())
        for (n in sorted) {
            val shortCls = n.className.substringAfterLast('.')
            val shortId = n.viewId.substringAfterLast('/')
            val isClockWidget = shortCls == "Chronometer" || shortCls == "TextClock"
            val isMeterWidget = shortCls.endsWith("ProgressBar") || shortCls.endsWith("SeekBar")
            val t = if (isClockWidget) "" else normalizeVolatileText(n.text)
            val d = if (isClockWidget) "" else normalizeVolatileText(n.contentDesc)
            // Ignore live determinate ProgressBar/SeekBar stateDescription churn (e.g. "42%" ticking every 100ms)
            // and Chronometer/TextClock tick text while keeping regular TextView progress text intact.
            val s = if (isMeterWidget || isClockWidget) {
                ""
            } else {
                normalizeVolatileText(n.stateDesc)
            }
            val flags = (if (n.clickable) 1 else 0) or
                (if (n.editable) 2 else 0) or
                (if (n.scrollable) 4 else 0) or
                (if (n.checkable) 8 else 0) or
                (if (n.checked) 16 else 0) or
                (if (n.enabled) 32 else 0)
            val line = "${n.windowType}|${n.windowLayer}|$shortCls|$shortId|$t|$d|$s|${n.normLeft / 8},${n.normTop / 8},${n.normRight / 8},${n.normBottom / 8}|$flags\n"
            md.update(line.toByteArray(StandardCharsets.UTF_8))
        }
        val digest = md.digest()
        val hex = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            hex.append("0123456789abcdef"[v ushr 4])
            hex.append("0123456789abcdef"[v and 0x0F])
        }
        return hex.toString()
    }

    /**
     * Waits until the UI structure stabilizes (at least 2 identical structural digests AND
     * no structural or window-event change during [SettleBudget.quietWindowMs]), bounded by
     * [SettleBudget.maxWaitMs].
     */
    fun waitUntilSettled(
        budget: SettleBudget,
        beforeDigest: String? = null,
        isCancelled: () -> Boolean = { false },
        nowMs: () -> Long = { System.currentTimeMillis() },
        sleepMs: (Long) -> Unit = { Thread.sleep(it) },
        lastEventChangeMs: () -> Long = { 0L },
        observeDigest: () -> String,
    ): SettleResult = waitUntilSettledObserved(
        budget = budget,
        beforeDigest = beforeDigest,
        isCancelled = isCancelled,
        nowMs = nowMs,
        sleepMs = sleepMs,
        lastEventChangeMs = lastEventChangeMs,
        observe = { DigestObservation(digest = observeDigest()) },
    )

    /**
     * Loading- and splash-aware variant of [waitUntilSettled].
     *
     * When the screen currently shows only a loading spinner or splash overlay (`isLoadingOnly`),
     * it refuses to settle prematurely after `quietWindowMs` and keeps waiting up to
     * [SettleBudget.maxWaitMs] until real interactive content mounts.
     */
    fun waitUntilSettledObserved(
        budget: SettleBudget,
        beforeDigest: String? = null,
        isCancelled: () -> Boolean = { false },
        nowMs: () -> Long = { System.currentTimeMillis() },
        sleepMs: (Long) -> Unit = { Thread.sleep(it) },
        lastEventChangeMs: () -> Long = { 0L },
        observe: () -> DigestObservation,
    ): SettleResult {
        val startMs = nowMs()
        val poll = budget.pollIntervalMs.coerceIn(25L, 250L)
        val deadlineMs = startMs + budget.maxWaitMs.coerceAtLeast(budget.minWaitMs)

        // Chunked initial minimum wait so cancellation stays responsive.
        val minUntil = startMs + budget.minWaitMs.coerceAtLeast(0L)
        while (!isCancelled() && nowMs() < minUntil) {
            val rem = (minUntil - nowMs()).coerceAtMost(poll)
            if (rem > 0L) sleepMs(rem)
        }
        if (isCancelled()) {
            return SettleResult(
                settled = false,
                elapsedMs = (nowMs() - startMs).coerceAtLeast(0L),
                samples = 0,
                finalDigest = beforeDigest.orEmpty(),
                changedFromBefore = false,
            )
        }

        var prevObs = observe()
        var samples = 1
        var consecutiveMatches = if (prevObs.isLoadingOnly) 0 else 1
        val firstSampleMs = nowMs()
        val eventMs = lastEventChangeMs()
        val unchangedInitially = !beforeDigest.isNullOrEmpty() && prevObs.digest == beforeDigest
        var lastChangeMs = when {
            prevObs.isLoadingOnly -> firstSampleMs
            eventMs in startMs..firstSampleMs -> eventMs
            unchangedInitially -> startMs
            else -> firstSampleMs
        }

        while (!isCancelled() && nowMs() < deadlineMs) {
            val rem = (deadlineMs - nowMs()).coerceAtMost(poll)
            if (rem > 0L) sleepMs(rem)
            if (isCancelled()) break

            val current = observe()
            samples++
            val now = nowMs()
            if (current.isLoadingOnly) {
                prevObs = current
                consecutiveMatches = 0
                lastChangeMs = now
                continue
            }
            if (current.digest != prevObs.digest || prevObs.isLoadingOnly) {
                prevObs = current
                consecutiveMatches = 1
                lastChangeMs = now
            } else {
                prevObs = current
                consecutiveMatches++
                val effectiveChangeMs = maxOf(lastChangeMs, lastEventChangeMs())
                val quietElapsed = now - effectiveChangeMs
                val unchangedFromBefore = !beforeDigest.isNullOrEmpty() && prevObs.digest == beforeDigest
                val requiredQuiet = if (unchangedFromBefore) {
                    maxOf(budget.quietWindowMs, budget.staleUnchangedWaitMs)
                } else {
                    budget.quietWindowMs
                }
                if (consecutiveMatches >= 2 && quietElapsed >= requiredQuiet) {
                    return SettleResult(
                        settled = true,
                        elapsedMs = (now - startMs).coerceAtLeast(0L),
                        samples = samples,
                        finalDigest = prevObs.digest,
                        changedFromBefore = !beforeDigest.isNullOrEmpty() && prevObs.digest != beforeDigest,
                    )
                }
            }
        }

        return SettleResult(
            settled = false,
            elapsedMs = (nowMs() - startMs).coerceAtLeast(0L),
            samples = samples,
            finalDigest = prevObs.digest,
            changedFromBefore = !beforeDigest.isNullOrEmpty() && prevObs.digest != beforeDigest,
        )
    }

    /**
     * 3-stage Tier 1 cold app launch readiness state machine:
     *  - Stage 1: Wait until [targetPackage] owns the foreground application window.
     *  - Stage 2: Wait past blank/logo splash screens and full-screen loading spinners until
     *    interactive or multi-node readable content mounts.
     *  - Stage 3: Wait for a short structural quiet window so trampoline redirects or initial
     *    async layouts finish cleanly.
     */
    fun waitForAppLaunch(
        targetPackage: String,
        budget: LaunchBudget = LaunchBudget(),
        isCancelled: () -> Boolean = { false },
        nowMs: () -> Long = { System.currentTimeMillis() },
        sleepMs: (Long) -> Unit = { Thread.sleep(it) },
        lastEventChangeMs: () -> Long = { 0L },
        observe: () -> DigestObservation,
    ): LaunchResult {
        val startMs = nowMs()
        val poll = budget.pollIntervalMs.coerceIn(25L, 200L)
        val totalDeadline = startMs + budget.totalTimeoutMs.coerceAtLeast(500L)
        val appearDeadline = startMs + budget.targetAppearTimeoutMs.coerceIn(300L, budget.totalTimeoutMs)

        var samples = 0
        var targetReached = false
        var readyReachedAt = -1L
        var prevDigest = ""
        var consecutiveMatches = 0
        var lastChangeMs = startMs
        var lastPkg = ""

        while (!isCancelled() && nowMs() < totalDeadline) {
            val obs = observe()
            samples++
            val now = nowMs()
            lastPkg = obs.packageName

            val onTarget = obs.packageName.equals(targetPackage, ignoreCase = true)
            if (!onTarget) {
                readyReachedAt = -1L
                consecutiveMatches = 0
                prevDigest = ""
                if (!targetReached && now >= appearDeadline) {
                    return LaunchResult(
                        targetReached = false,
                        ready = false,
                        settled = false,
                        elapsedMs = (now - startMs).coerceAtLeast(0L),
                        samples = samples,
                        finalPackage = lastPkg,
                        stage = "target_timeout",
                    )
                }
            } else {
                targetReached = true
                if (!obs.isReadyForInteraction) {
                    // Still on splash screen, blank frame, or loading-only spinner
                    readyReachedAt = -1L
                    consecutiveMatches = 0
                    prevDigest = obs.digest
                    lastChangeMs = now
                } else {
                    if (readyReachedAt < 0L) {
                        readyReachedAt = now
                        prevDigest = obs.digest
                        consecutiveMatches = 1
                        val evMs = lastEventChangeMs()
                        lastChangeMs = if (evMs in startMs..now) evMs else now
                    } else {
                        if (obs.digest != prevDigest) {
                            prevDigest = obs.digest
                            consecutiveMatches = 1
                            lastChangeMs = now
                        } else {
                            consecutiveMatches++
                            val effectiveChangeMs = maxOf(lastChangeMs, lastEventChangeMs())
                            val quietElapsed = now - effectiveChangeMs
                            if (consecutiveMatches >= 2 && quietElapsed >= budget.postReadyQuietMs) {
                                return LaunchResult(
                                    targetReached = true,
                                    ready = true,
                                    settled = true,
                                    elapsedMs = (now - startMs).coerceAtLeast(0L),
                                    samples = samples,
                                    finalPackage = lastPkg,
                                    stage = "ready_settled",
                                )
                            }
                        }
                        if (now - readyReachedAt >= budget.postReadyMaxMs) {
                            return LaunchResult(
                                targetReached = true,
                                ready = true,
                                settled = false,
                                elapsedMs = (now - startMs).coerceAtLeast(0L),
                                samples = samples,
                                finalPackage = lastPkg,
                                stage = "ready_timeout",
                            )
                        }
                    }
                }
            }

            val rem = (totalDeadline - nowMs()).coerceAtMost(poll)
            if (rem > 0L) sleepMs(rem)
        }

        val elapsed = (nowMs() - startMs).coerceAtLeast(0L)
        if (isCancelled()) {
            return LaunchResult(targetReached, readyReachedAt >= 0L, false, elapsed, samples, lastPkg, "cancelled")
        }
        val stage = when {
            !targetReached -> "target_timeout"
            readyReachedAt < 0L -> "loading_timeout"
            else -> "ready_timeout"
        }
        return LaunchResult(
            targetReached = targetReached,
            ready = readyReachedAt >= 0L,
            settled = false,
            elapsedMs = elapsed,
            samples = samples,
            finalPackage = lastPkg,
            stage = stage,
        )
    }
}
