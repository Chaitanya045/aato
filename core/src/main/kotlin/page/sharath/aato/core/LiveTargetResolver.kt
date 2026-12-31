package page.sharath.aato.core

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Pure-JVM live target snapping for slightly off-target coordinate taps and drifted `@eN` refs.
 *
 * Strictly excludes pure scrollable-only containers (e.g. RecyclerView/ScrollView) and full-screen
 * backdrops so off-target clicks snap onto real nearby buttons, switches, or text fields.
 */
object LiveTargetResolver {
    const val DEFAULT_MAX_SNAP_DISTANCE_NORM = 85.0
    private const val LAYER_BIAS_NORM = 20.0
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val COMBINED_LABEL_REGEX = Regex("^(.+?)\\s*\\(([^()]+)\\)$")
    private val INTERIOR_GRID_5X5 = doubleArrayOf(0.12, 0.31, 0.50, 0.69, 0.88)
    private val INTERIOR_GRID_7X7 = doubleArrayOf(0.06, 0.20, 0.35, 0.50, 0.65, 0.80, 0.94)

    enum class SnapStrategy {
        EXACT_HIT,
        NEAREST_INTERACTIVE,
        STABLE_UID,
        VIEW_ID_AND_LABEL,
        EXACT_LABEL,
    }

    data class SnappedTarget(
        val element: SurfaceDriver.ElementInfo,
        val strategy: SnapStrategy,
        val pixelCenterX: Int,
        val pixelCenterY: Int,
        val distanceNorm: Double,
    )

    data class SafeTapPoint(
        val pixelX: Int,
        val pixelY: Int,
        val occludedCenter: Boolean,
        val avoidedCount: Int,
    )

    sealed class TapRefResolution {
        data class Resolved(
            val pixelX: Int,
            val pixelY: Int,
            val bounds: SurfaceDriver.Bounds,
            val safeTapPoint: SafeTapPoint,
            val recoveredStrategy: SnapStrategy? = null,
            val usedCachedNode: Boolean = false,
            val usedDirectBoundsFallback: Boolean = false,
        ) : TapRefResolution()

        data class Missing(
            val reason: String,
        ) : TapRefResolution()
    }

    /**
     * Verifies whether a refreshed node's live text/contentDesc still matches [expectedLabel].
     * Handles case-insensitive normalization, trimmed/collapsed whitespace, and combined
     * `"text (desc)"` labels produced by [SurfaceDriver.ElementInfo.toCompactLine].
     */
    fun isNodeLabelStillValid(
        expectedLabel: String,
        liveText: String,
        liveContentDesc: String,
    ): Boolean {
        val expected = normalizeLabel(expectedLabel)
        if (expected.isEmpty()) return true
        val liveT = normalizeLabel(liveText)
        val liveD = normalizeLabel(liveContentDesc)
        if (liveT.isEmpty() && liveD.isEmpty()) return false

        if (liveT.equals(expected, ignoreCase = true) || liveD.equals(expected, ignoreCase = true)) {
            return true
        }
        if (liveT.isNotEmpty() && liveD.isNotEmpty()) {
            val combined = "$liveT ($liveD)"
            if (combined.equals(expected, ignoreCase = true)) return true
        }
        val combinedMatch = COMBINED_LABEL_REGEX.matchEntire(expected)
        if (combinedMatch != null) {
            val expText = combinedMatch.groupValues[1].trim()
            val expDesc = combinedMatch.groupValues[2].trim()
            if (expText.isNotEmpty() && expDesc.isNotEmpty() &&
                liveT.equals(expText, ignoreCase = true) &&
                liveD.equals(expDesc, ignoreCase = true)
            ) {
                return true
            }
        }
        // Account for ScreenTreePruner's 140-char truncation on long collapsed card labels.
        if (expected.length >= 135 && liveT.length >= expected.length && liveT.startsWith(expected, ignoreCase = true)) {
            return true
        }
        return false
    }

    /**
     * Computes a safe physical pixel tap point inside [target], avoiding higher-layer blocking
     * elements (dialogs/sticky bars) and strictly smaller overlapping same-layer interactive
     * controls (FABs/badges/inner buttons) that cover `(centerX, centerY)`.
     *
     * Fast path: returns center immediately when unoccluded. When occluded, samples an inset
     * interior grid (5x5, then 7x7 fallback) and chooses the uncovered point closest to center,
     * falling back to center only if 100% covered.
     */
    fun findSafeTapPoint(
        target: SurfaceDriver.ElementInfo,
        allElements: List<SurfaceDriver.ElementInfo>,
        screenWidth: Int,
        screenHeight: Int,
    ): SafeTapPoint {
        val sw = screenWidth.coerceAtLeast(1)
        val sh = screenHeight.coerceAtLeast(1)
        val safeMaxX = (sw - 2).coerceAtLeast(2)
        val safeMaxY = (sh - 2).coerceAtLeast(2)

        val left = target.bounds.left.coerceIn(0, sw)
        val top = target.bounds.top.coerceIn(0, sh)
        val right = target.bounds.right.coerceIn(0, sw)
        val bottom = target.bounds.bottom.coerceIn(0, sh)
        val centerX = ((left + right) / 2).coerceIn(2, safeMaxX)
        val centerY = ((top + bottom) / 2).coerceIn(2, safeMaxY)

        if (right <= left || bottom <= top || allElements.isEmpty()) {
            return SafeTapPoint(pixelX = centerX, pixelY = centerY, occludedCenter = false, avoidedCount = 0)
        }

        val targetW = right - left
        val targetH = bottom - top
        val targetArea = targetW.toLong() * targetH.toLong()

        var occluders: ArrayList<SurfaceDriver.Bounds>? = null
        for (el in allElements) {
            if (el === target) continue
            if (el.windowType == "ACCESSIBILITY_OVERLAY" || el.windowType == "SPLIT_SCREEN_DIVIDER") continue
            val ol = el.bounds.left.coerceIn(0, sw)
            val ot = el.bounds.top.coerceIn(0, sh)
            val orr = el.bounds.right.coerceIn(0, sw)
            val ob = el.bounds.bottom.coerceIn(0, sh)
            if (orr <= ol || ob <= ot) continue
            if (orr <= left || ol >= right || ob <= top || ot >= bottom) continue
            if (el.windowLayer == target.windowLayer && isSameElement(target, el)) continue
            if (target.stableUid.isNotEmpty() && el.stableUid == target.stableUid && boundsNearlySame(target.bounds, el.bounds)) continue

            val isHigherLayer = el.windowLayer > target.windowLayer
            val isSmallerInteractive = el.windowLayer == target.windowLayer &&
                (el.clickable || el.editable || el.checkable) &&
                ((orr - ol).toLong() * (ob - ot).toLong()) < targetArea

            if (isHigherLayer || isSmallerInteractive) {
                if (occluders == null) occluders = ArrayList(4)
                occluders.add(SurfaceDriver.Bounds(ol, ot, orr, ob))
            }
        }

        if (occluders == null) {
            return SafeTapPoint(pixelX = centerX, pixelY = centerY, occludedCenter = false, avoidedCount = 0)
        }

        var centerOccluders = 0
        for (i in 0 until occluders.size) {
            if (pointInBounds(occluders[i], centerX, centerY)) {
                centerOccluders++
            }
        }
        if (centerOccluders == 0) {
            return SafeTapPoint(pixelX = centerX, pixelY = centerY, occludedCenter = false, avoidedCount = 0)
        }

        val minX = (left + 1).coerceAtMost(right - 1).coerceIn(2, safeMaxX)
        val maxX = (right - 1).coerceAtLeast(left + 1).coerceIn(2, safeMaxX)
        val minY = (top + 1).coerceAtMost(bottom - 1).coerceIn(2, safeMaxY)
        val maxY = (bottom - 1).coerceAtLeast(top + 1).coerceIn(2, safeMaxY)
        val pad = minOf(6, targetW / 10, targetH / 10)

        fun pickFromGrid(grid: DoubleArray): SafeTapPoint? {
            var bestPaddedDistSq = Long.MAX_VALUE
            var bestPaddedX = centerX
            var bestPaddedY = centerY
            var bestExactDistSq = Long.MAX_VALUE
            var bestExactX = centerX
            var bestExactY = centerY

            for (fx in grid) {
                val px = (left + (targetW * fx).toInt()).coerceIn(minX, maxX)
                val dx = (px - centerX).toLong()
                val dxSq = dx * dx
                for (fy in grid) {
                    val py = (top + (targetH * fy).toInt()).coerceIn(minY, maxY)
                    var hitExact = false
                    var hitPadded = false
                    for (i in 0 until occluders.size) {
                        val o = occluders[i]
                        if (pointInBounds(o, px, py)) {
                            hitExact = true
                            hitPadded = true
                            break
                        }
                        if (pad > 0 && !hitPadded && pointInBoundsPadded(o, px, py, pad)) {
                            hitPadded = true
                        }
                    }
                    if (!hitExact) {
                        val dy = (py - centerY).toLong()
                        val distSq = dxSq + dy * dy
                        if (distSq < bestExactDistSq) {
                            bestExactDistSq = distSq
                            bestExactX = px
                            bestExactY = py
                        }
                        if (!hitPadded && distSq < bestPaddedDistSq) {
                            bestPaddedDistSq = distSq
                            bestPaddedX = px
                            bestPaddedY = py
                        }
                    }
                }
            }
            return when {
                bestPaddedDistSq != Long.MAX_VALUE -> SafeTapPoint(
                    pixelX = bestPaddedX,
                    pixelY = bestPaddedY,
                    occludedCenter = true,
                    avoidedCount = centerOccluders,
                )
                bestExactDistSq != Long.MAX_VALUE -> SafeTapPoint(
                    pixelX = bestExactX,
                    pixelY = bestExactY,
                    occludedCenter = true,
                    avoidedCount = centerOccluders,
                )
                else -> null
            }
        }

        return pickFromGrid(INTERIOR_GRID_5X5)
            ?: pickFromGrid(INTERIOR_GRID_7X7)
            ?: SafeTapPoint(pixelX = centerX, pixelY = centerY, occludedCenter = true, avoidedCount = 0)
    }

    /**
     * End-to-end pure-JVM decision logic for `tapRef()`:
     * 1. When a cached node refreshed & is visible on screen, verifies its live text/contentDesc
     *    still matches [expectedLabel] before trusting it (catching recycled/shifted rows).
     * 2. When the cached node is gone, off-screen, or label-mismatched, attempts [resolveDriftedRef];
     *    if recovery returns `null`, fails closed with [TapRefResolution.Missing].
     * 3. Retains direct-bounds fallback ONLY when [hasCachedNode] is `false` (synthetic/legacy).
     * 4. Always computes an occlusion-aware tap coordinate via [findSafeTapPoint].
     */
    fun resolveTapRef(
        ref: String,
        expectedLabel: String,
        expectedUid: String,
        expectedViewId: String,
        expectedBounds: SurfaceDriver.Bounds,
        hasCachedNode: Boolean,
        cachedNodeVisible: Boolean,
        cachedNodeBounds: SurfaceDriver.Bounds?,
        cachedNodeLiveText: String,
        cachedNodeLiveContentDesc: String,
        cachedNodeWindowLayer: Int,
        liveElements: List<SurfaceDriver.ElementInfo>,
        screenWidth: Int,
        screenHeight: Int,
    ): TapRefResolution {
        val sw = screenWidth.coerceAtLeast(1)
        val sh = screenHeight.coerceAtLeast(1)

        if (hasCachedNode) {
            val clippedCached = if (cachedNodeVisible && cachedNodeBounds != null) {
                clipVisibleBounds(cachedNodeBounds, sw, sh)
            } else {
                null
            }
            if (clippedCached != null &&
                isNodeLabelStillValid(expectedLabel, cachedNodeLiveText, cachedNodeLiveContentDesc)
            ) {
                val resolvedLayer = if (cachedNodeWindowLayer >= 0) {
                    cachedNodeWindowLayer
                } else {
                    inferWindowLayer(expectedUid, clippedCached, liveElements)
                }
                val targetEl = SurfaceDriver.ElementInfo(
                    ref = ref,
                    className = "",
                    text = cachedNodeLiveText.ifEmpty { expectedLabel },
                    contentDesc = cachedNodeLiveContentDesc,
                    viewId = expectedViewId,
                    bounds = clippedCached,
                    clickable = true,
                    windowLayer = resolvedLayer,
                    stableUid = expectedUid,
                )
                val safePoint = findSafeTapPoint(targetEl, liveElements, sw, sh)
                return TapRefResolution.Resolved(
                    pixelX = safePoint.pixelX,
                    pixelY = safePoint.pixelY,
                    bounds = clippedCached,
                    safeTapPoint = safePoint,
                    recoveredStrategy = null,
                    usedCachedNode = true,
                )
            }

            // Cached node is gone, off-screen, or recycled to a different label: try drifted recovery.
            val recovered = resolveDriftedRef(
                expectedUid = expectedUid,
                expectedViewId = expectedViewId,
                expectedLabel = expectedLabel,
                liveElements = liveElements,
                screenWidth = sw,
                screenHeight = sh,
                expectedBounds = expectedBounds,
            )
            if (recovered != null) {
                val safePoint = findSafeTapPoint(recovered.element, liveElements, sw, sh)
                return TapRefResolution.Resolved(
                    pixelX = safePoint.pixelX,
                    pixelY = safePoint.pixelY,
                    bounds = recovered.element.bounds,
                    safeTapPoint = safePoint,
                    recoveredStrategy = recovered.strategy,
                    usedCachedNode = false,
                )
            }

            // Fail closed: never tap stale historical coordinates when a previously cached node vanished/mismatched.
            return TapRefResolution.Missing("Error: ref $ref \"$expectedLabel\" is no longer on screen (run phone snap)")
        }

        // Legacy/synthetic path (node was never cached): try drifted recovery first, then direct bounds.
        if (liveElements.isNotEmpty() && (expectedUid.isNotBlank() || expectedViewId.isNotBlank() || expectedLabel.isNotBlank())) {
            val recovered = resolveDriftedRef(
                expectedUid = expectedUid,
                expectedViewId = expectedViewId,
                expectedLabel = expectedLabel,
                liveElements = liveElements,
                screenWidth = sw,
                screenHeight = sh,
                expectedBounds = expectedBounds,
            )
            if (recovered != null) {
                val safePoint = findSafeTapPoint(recovered.element, liveElements, sw, sh)
                return TapRefResolution.Resolved(
                    pixelX = safePoint.pixelX,
                    pixelY = safePoint.pixelY,
                    bounds = recovered.element.bounds,
                    safeTapPoint = safePoint,
                    recoveredStrategy = recovered.strategy,
                    usedCachedNode = false,
                )
            }
        }

        val fallbackBounds = clipVisibleBounds(expectedBounds, sw, sh) ?: expectedBounds
        val fallbackLayer = if (cachedNodeWindowLayer >= 0) {
            cachedNodeWindowLayer
        } else {
            inferWindowLayer(expectedUid, fallbackBounds, liveElements)
        }
        val syntheticTarget = SurfaceDriver.ElementInfo(
            ref = ref,
            className = "",
            text = expectedLabel,
            viewId = expectedViewId,
            bounds = fallbackBounds,
            clickable = true,
            windowLayer = fallbackLayer,
            stableUid = expectedUid,
        )
        val safePoint = findSafeTapPoint(syntheticTarget, liveElements, sw, sh)
        return TapRefResolution.Resolved(
            pixelX = safePoint.pixelX,
            pixelY = safePoint.pixelY,
            bounds = fallbackBounds,
            safeTapPoint = safePoint,
            usedDirectBoundsFallback = true,
        )
    }

    /**
     * Resolves a normalized `0..1000` coordinate tap against live elements.
     * Returns `null` when no actionable control lies within [maxSnapDistanceNorm], allowing
     * raw canvas/game coordinate taps to pass through unchanged.
     */
    fun snapCoordinate(
        normX: Int,
        normY: Int,
        elements: List<SurfaceDriver.ElementInfo>,
        screenWidth: Int,
        screenHeight: Int,
        maxSnapDistanceNorm: Double = DEFAULT_MAX_SNAP_DISTANCE_NORM,
    ): SnappedTarget? {
        if (normX !in 0..1000 || normY !in 0..1000 || elements.isEmpty()) return null
        val sw = screenWidth.coerceAtLeast(1)
        val sh = screenHeight.coerceAtLeast(1)

        val actionable = elements.filter { el ->
            val isTapActionable = el.clickable || el.editable || el.checkable
            if (!isTapActionable) return@filter false
            // Never snap to a full-screen container backdrop.
            val giantBackdrop = el.bounds.width > sw * 0.90 && el.bounds.height > sh * 0.80
            !giantBackdrop && el.bounds.width >= 4 && el.bounds.height >= 4
        }
        if (actionable.isEmpty()) return null

        val maxLayer = actionable.maxOf { it.windowLayer }

        data class Scored(
            val el: SurfaceDriver.ElementInfo,
            val edgeDist: Double,
            val centerDist: Double,
            val areaNorm: Double,
            val rankScore: Double,
        )

        fun scorePool(pool: List<SurfaceDriver.ElementInfo>): List<Scored> = pool.mapNotNull { el ->
            val l = (el.bounds.left * 1000.0) / sw
            val t = (el.bounds.top * 1000.0) / sh
            val r = (el.bounds.right * 1000.0) / sw
            val b = (el.bounds.bottom * 1000.0) / sh
            val edgeDist = pointToRectDistance(normX.toDouble(), normY.toDouble(), l, t, r, b)
            if (edgeDist > maxSnapDistanceNorm) return@mapNotNull null

            val cx = (l + r) / 2.0
            val cy = (t + b) / 2.0
            val centerDist = hypot(normX.toDouble() - cx, normY.toDouble() - cy)
            val areaNorm = ((r - l) * (b - t)).coerceAtLeast(1.0)
            val layerPenalty = (maxLayer - el.windowLayer).coerceAtLeast(0) * LAYER_BIAS_NORM
            Scored(
                el = el,
                edgeDist = edgeDist,
                centerDist = centerDist,
                areaNorm = areaNorm,
                rankScore = edgeDist + layerPenalty,
            )
        }

        // Check exact hits across ALL actionable controls (including disabled ones) first so a direct tap
        // on a disabled button never snaps sideways onto an adjacent enabled sibling button.
        val allExactHits = scorePool(actionable).filter { it.edgeDist == 0.0 }
        if (allExactHits.isNotEmpty()) {
            val winner = allExactHits.minWith(
                compareByDescending<Scored> { it.el.windowLayer }
                    .thenBy { it.areaNorm }
                    .thenBy { it.centerDist },
            )
            return SnappedTarget(
                element = winner.el,
                strategy = SnapStrategy.EXACT_HIT,
                pixelCenterX = winner.el.bounds.centerX.coerceIn(2, (sw - 2).coerceAtLeast(2)),
                pixelCenterY = winner.el.bounds.centerY.coerceIn(2, (sh - 2).coerceAtLeast(2)),
                distanceNorm = 0.0,
            )
        }

        // For genuinely off-target taps, prefer enabled controls within snap radius.
        val preferredPool = actionable.filter { it.enabled }.ifEmpty { actionable }
        val scored = scorePool(preferredPool)
        if (scored.isEmpty()) return null

        val winner = scored.minWith(
            compareBy<Scored> { it.rankScore }
                .thenBy { it.centerDist }
                .thenBy { it.areaNorm },
        )

        return SnappedTarget(
            element = winner.el,
            strategy = SnapStrategy.NEAREST_INTERACTIVE,
            pixelCenterX = winner.el.bounds.centerX.coerceIn(2, (sw - 2).coerceAtLeast(2)),
            pixelCenterY = winner.el.bounds.centerY.coerceIn(2, (sh - 2).coerceAtLeast(2)),
            distanceNorm = winner.edgeDist,
        )
    }

    /**
     * Recovers a drifted `@eN` ref against live elements using stable structural identity
     * (`stableUid` -> `viewId + label` -> unique exact `label`).
     * Requires unique matches (or tight proximity to [expectedBounds]) so repeated list buttons
     * like Row 4 "Delete" can never hijack Row 1 "Delete".
     */
    fun resolveDriftedRef(
        expectedUid: String,
        expectedViewId: String,
        expectedLabel: String,
        liveElements: List<SurfaceDriver.ElementInfo>,
        screenWidth: Int,
        screenHeight: Int,
        expectedBounds: SurfaceDriver.Bounds? = null,
    ): SnappedTarget? {
        if (liveElements.isEmpty()) return null
        val sw = screenWidth.coerceAtLeast(1)
        val sh = screenHeight.coerceAtLeast(1)
        val cleanId = expectedViewId.substringAfterLast('/').trim()
        val cleanLabel = expectedLabel.trim()
        if (cleanId.isEmpty() && cleanLabel.isEmpty()) return null

        val ordered = liveElements.sortedWith(
            compareByDescending<SurfaceDriver.ElementInfo> { it.windowLayer }
                .thenByDescending { it.clickable || it.editable || it.checkable }
                .thenByDescending { it.enabled },
        )

        fun pickUnambiguous(candidates: List<SurfaceDriver.ElementInfo>, strategy: SnapStrategy): SnappedTarget? {
            if (candidates.isEmpty()) return null
            val chosen = when {
                candidates.size == 1 -> candidates.first()
                expectedBounds != null -> {
                    val expNx = (expectedBounds.centerX * 1000.0) / sw
                    val expNy = (expectedBounds.centerY * 1000.0) / sh
                    val byDist = candidates.map { el ->
                        val nx = (el.bounds.centerX * 1000.0) / sw
                        val ny = (el.bounds.centerY * 1000.0) / sh
                        el to hypot(nx - expNx, ny - expNy)
                    }.sortedBy { it.second }
                    val best = byDist.first()
                    val second = byDist.getOrNull(1)
                    // Accept ambiguous match only if strictly within tight 100-norm drift radius and clearly closer than runner-up.
                    if (best.second <= 100.0 && (second == null || second.second - best.second >= 40.0)) {
                        best.first
                    } else {
                        null
                    }
                }
                else -> null
            } ?: return null
            return SnappedTarget(
                element = chosen,
                strategy = strategy,
                pixelCenterX = chosen.bounds.centerX.coerceIn(2, (sw - 2).coerceAtLeast(2)),
                pixelCenterY = chosen.bounds.centerY.coerceIn(2, (sh - 2).coerceAtLeast(2)),
                distanceNorm = 0.0,
            )
        }

        if (expectedUid.isNotBlank()) {
            val uidMatches = ordered.filter { el ->
                el.stableUid == expectedUid &&
                    (cleanLabel.isEmpty() || matchesLabel(el, cleanLabel))
            }
            pickUnambiguous(uidMatches, SnapStrategy.STABLE_UID)?.let { return it }
        }

        if (cleanId.isNotEmpty() && cleanLabel.isNotEmpty()) {
            val idAndLabel = ordered.filter { el ->
                el.viewId.substringAfterLast('/').equals(cleanId, ignoreCase = true) &&
                    matchesLabel(el, cleanLabel)
            }
            pickUnambiguous(idAndLabel, SnapStrategy.VIEW_ID_AND_LABEL)?.let { return it }
        }

        if (cleanLabel.isNotEmpty()) {
            pickUnambiguous(ordered.filter { matchesLabel(it, cleanLabel) }, SnapStrategy.EXACT_LABEL)?.let { return it }
        }

        return null
    }

    private fun normalizeLabel(raw: String): String =
        raw.trim().replace(WHITESPACE_REGEX, " ")

    private fun clipVisibleBounds(b: SurfaceDriver.Bounds, sw: Int, sh: Int): SurfaceDriver.Bounds? {
        val l = b.left.coerceIn(0, sw)
        val t = b.top.coerceIn(0, sh)
        val r = b.right.coerceIn(0, sw)
        val bt = b.bottom.coerceIn(0, sh)
        return if (r - l >= 4 && bt - t >= 4) SurfaceDriver.Bounds(l, t, r, bt) else null
    }

    private fun inferWindowLayer(
        expectedUid: String,
        targetBounds: SurfaceDriver.Bounds,
        liveElements: List<SurfaceDriver.ElementInfo>,
    ): Int {
        if (liveElements.isEmpty()) return 0
        if (expectedUid.isNotBlank()) {
            liveElements.firstOrNull { it.stableUid == expectedUid && boundsNearlySame(it.bounds, targetBounds) }
                ?.let { return it.windowLayer }
        }
        liveElements.firstOrNull { boundsNearlySame(it.bounds, targetBounds) }?.let { return it.windowLayer }
        var minLayer = Int.MAX_VALUE
        for (el in liveElements) {
            if (el.windowType == "APPLICATION" &&
                el.bounds.right > targetBounds.left &&
                el.bounds.left < targetBounds.right &&
                el.bounds.bottom > targetBounds.top &&
                el.bounds.top < targetBounds.bottom &&
                el.windowLayer < minLayer
            ) {
                minLayer = el.windowLayer
            }
        }
        return if (minLayer != Int.MAX_VALUE) minLayer else 0
    }

    private fun isSameElement(a: SurfaceDriver.ElementInfo, b: SurfaceDriver.ElementInfo): Boolean {
        if (a.bounds == b.bounds) return true
        if (a.ref.isNotEmpty() && a.ref == b.ref && boundsNearlySame(a.bounds, b.bounds)) return true
        if (a.stableUid.isNotEmpty() && a.stableUid == b.stableUid && boundsNearlySame(a.bounds, b.bounds)) return true
        return false
    }

    private fun boundsNearlySame(a: SurfaceDriver.Bounds, b: SurfaceDriver.Bounds): Boolean =
        abs(a.left - b.left) <= 4 &&
            abs(a.top - b.top) <= 4 &&
            abs(a.right - b.right) <= 4 &&
            abs(a.bottom - b.bottom) <= 4

    private fun pointInBounds(b: SurfaceDriver.Bounds, x: Int, y: Int): Boolean =
        x in b.left..b.right && y in b.top..b.bottom

    private fun pointInBoundsPadded(b: SurfaceDriver.Bounds, x: Int, y: Int, pad: Int): Boolean =
        x in (b.left - pad)..(b.right + pad) && y in (b.top - pad)..(b.bottom + pad)

    private fun matchesLabel(el: SurfaceDriver.ElementInfo, query: String): Boolean =
        isNodeLabelStillValid(query, el.text, el.contentDesc) ||
            el.text.split(" · ").any { normalizeLabel(it).equals(normalizeLabel(query), ignoreCase = true) }

    private fun pointToRectDistance(px: Double, py: Double, l: Double, t: Double, r: Double, b: Double): Double {
        val dx = when {
            px < l -> l - px
            px > r -> px - r
            else -> 0.0
        }
        val dy = when {
            py < t -> t - py
            py > b -> py - b
            else -> 0.0
        }
        return hypot(dx, dy)
    }
}
