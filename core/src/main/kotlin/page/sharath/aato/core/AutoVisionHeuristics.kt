package page.sharath.aato.core

import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure-JVM geometry and sparse-screen auto-vision heuristics for `phone zoom` and `phone snap`.
 *
 * Keeps zoomed full-resolution close-ups anchored strictly in global `0..1000` coordinates and
 * emits a compact vision hint on sparse/unlabeled screens (Canvas, WebView, Flutter, icon-only
 * toolbars) without false-triggering on normal rich native Android screens.
 */
object AutoVisionHeuristics {
    const val NORM_MAX: Int = 1000
    const val MIN_NORM_SPAN: Int = 60

    private const val LARGE_SURFACE_COVERAGE_THRESHOLD: Double = 0.25
    private const val UNMAPPED_CANVAS_MAX_COVERAGE: Double = 0.25

    data class ZoomRegion(
        val x1: Int,
        val y1: Int,
        val x2: Int,
        val y2: Int,
        val pxLeft: Int,
        val pxTop: Int,
        val pxRight: Int,
        val pxBottom: Int,
    ) {
        val normWidth: Int get() = (x2 - x1).coerceAtLeast(1)
        val normHeight: Int get() = (y2 - y1).coerceAtLeast(1)
        val pxWidth: Int get() = (pxRight - pxLeft).coerceAtLeast(1)
        val pxHeight: Int get() = (pxBottom - pxTop).coerceAtLeast(1)
    }

    data class VisionAssessment(
        val recommendVision: Boolean,
        val reason: String,
    )

    /**
     * Normalizes a `0..1000` zoom rectangle by clamping out-of-range coordinates, swapping inverted
     * edges, expanding degenerate/tiny spans around center to at least [MIN_NORM_SPAN] on each
     * axis, and mapping accurately to native pixel bounds `[0..origWidth] x [0..origHeight]`.
     */
    fun computeZoomRegion(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        origWidth: Int,
        origHeight: Int,
    ): ZoomRegion {
        val w = origWidth.coerceAtLeast(1)
        val h = origHeight.coerceAtLeast(1)

        val cx1 = x1.coerceIn(0, NORM_MAX)
        val cy1 = y1.coerceIn(0, NORM_MAX)
        val cx2 = x2.coerceIn(0, NORM_MAX)
        val cy2 = y2.coerceIn(0, NORM_MAX)

        val (nx1, nx2) = enforceMinSpan(minOf(cx1, cx2), maxOf(cx1, cx2))
        val (ny1, ny2) = enforceMinSpan(minOf(cy1, cy2), maxOf(cy1, cy2))

        val pxLeft = ((nx1.toDouble() * w) / NORM_MAX.toDouble()).roundToInt().coerceIn(0, (w - 1).coerceAtLeast(0))
        val pxRight = ((nx2.toDouble() * w) / NORM_MAX.toDouble()).roundToInt().coerceIn((pxLeft + 1).coerceAtMost(w), w)
        val pxTop = ((ny1.toDouble() * h) / NORM_MAX.toDouble()).roundToInt().coerceIn(0, (h - 1).coerceAtLeast(0))
        val pxBottom = ((ny2.toDouble() * h) / NORM_MAX.toDouble()).roundToInt().coerceIn((pxTop + 1).coerceAtMost(h), h)

        return ZoomRegion(
            x1 = nx1,
            y1 = ny1,
            x2 = nx2,
            y2 = ny2,
            pxLeft = pxLeft,
            pxTop = pxTop,
            pxRight = pxRight,
            pxBottom = pxBottom,
        )
    }

    private fun enforceMinSpan(a: Int, b: Int, minSpan: Int = MIN_NORM_SPAN): Pair<Int, Int> {
        if (b - a >= minSpan) return a to b
        val center = (a + b) / 2
        var lo = center - (minSpan / 2)
        var hi = lo + minSpan
        if (lo < 0) {
            lo = 0
            hi = minSpan
        }
        if (hi > NORM_MAX) {
            hi = NORM_MAX
            lo = NORM_MAX - minSpan
        }
        return lo.coerceIn(0, NORM_MAX) to hi.coerceIn(0, NORM_MAX)
    }

    /**
     * Picks clean, monotonic global `0..1000` tick coordinates for border rulers on a zoomed crop.
     */
    fun chooseAxisTicks(start: Int, end: Int): List<Int> {
        val lo = minOf(start, end).coerceIn(0, NORM_MAX)
        val hi = maxOf(start, end).coerceIn(0, NORM_MAX)
        val span = (hi - lo).coerceAtLeast(1)
        val step = when {
            span <= 100 -> 20
            span <= 260 -> 50
            span <= 550 -> 100
            else -> 200
        }
        val ticks = ArrayList<Int>(10)
        ticks.add(lo)
        val firstMultiple = ((lo / step) + 1) * step
        var v = firstMultiple
        while (v < hi) {
            if (v - ticks.last() >= step / 2 && hi - v >= step / 2) {
                ticks.add(v)
            }
            v += step
        }
        if (hi > ticks.last()) {
            ticks.add(hi)
        }
        return ticks
    }

    /**
     * Decides whether a UI snapshot is too sparse/unlabeled to drive reliably from accessibility
     * nodes alone and should prompt the agent to inspect pixels via `phone screenshot` or `phone zoom`.
     *
     * Never triggers on policy-blocked screens or normal rich native Android screens.
     */
    fun assessSnapshotVisionNeed(snapshot: SurfaceDriver.Snapshot): VisionAssessment {
        if (snapshot.blockedByPolicy) {
            return VisionAssessment(recommendVision = false, reason = "")
        }
        val elements = snapshot.elements
        if (elements.isEmpty()) {
            return VisionAssessment(recommendVision = true, reason = "empty accessibility tree (0 elements)")
        }

        val sw = snapshot.state.width.coerceAtLeast(1).toLong()
        val sh = snapshot.state.height.coerceAtLeast(1).toLong()
        val screenArea = (sw * sh).coerceAtLeast(1L).toDouble()

        var labeledActionable = 0
        var unlabeledActionable = 0
        var scrollableCount = 0
        var largestOpaqueSurfaceName: String? = null
        var largestOpaqueSurfaceRatio = 0.0
        var totalElementArea = 0L

        for (e in elements) {
            val labeled = isLabeled(e)
            val actionable = isActionable(e)
            if (actionable) {
                if (labeled) labeledActionable++ else unlabeledActionable++
            }
            if (e.scrollable) scrollableCount++

            val area = e.bounds.width.toLong() * e.bounds.height.toLong()
            if (area > 0L) {
                totalElementArea += area
            }

            if (isOpaqueVisualSurfaceClass(e.className)) {
                val ratio = area.toDouble() / screenArea
                if (ratio > largestOpaqueSurfaceRatio) {
                    largestOpaqueSurfaceRatio = ratio
                    largestOpaqueSurfaceName = e.className.substringAfterLast('.').ifBlank { e.className }
                }
            }
        }

        if (labeledActionable >= 2) {
            return VisionAssessment(recommendVision = false, reason = "")
        }

        if (largestOpaqueSurfaceName != null && largestOpaqueSurfaceRatio >= LARGE_SURFACE_COVERAGE_THRESHOLD) {
            val pct = (largestOpaqueSurfaceRatio * 100.0).roundToInt().coerceIn(1, 100)
            return VisionAssessment(
                recommendVision = true,
                reason = "sparse tree ($labeledActionable labeled controls) over large $largestOpaqueSurfaceName (~$pct% of screen)",
            )
        }

        if (unlabeledActionable >= 2 && unlabeledActionable > labeledActionable) {
            return VisionAssessment(
                recommendVision = true,
                reason = "$unlabeledActionable unlabeled clickable controls with only $labeledActionable labeled",
            )
        }

        if (labeledActionable == 0 && unlabeledActionable >= 1 && elements.size <= 3) {
            return VisionAssessment(
                recommendVision = true,
                reason = "only $unlabeledActionable unlabeled clickable control(s) and 0 labeled controls",
            )
        }

        val mappedCoverage = (totalElementArea.toDouble() / screenArea).coerceIn(0.0, 1.0)
        if (labeledActionable == 0 && scrollableCount == 0 && elements.size <= 2 && mappedCoverage < UNMAPPED_CANVAS_MAX_COVERAGE) {
            val unmappedPct = ((1.0 - mappedCoverage) * 100.0).roundToInt().coerceIn(1, 100)
            return VisionAssessment(
                recommendVision = true,
                reason = "0 actionable controls with ~$unmappedPct% of screen unmapped (likely custom canvas/image)",
            )
        }

        return VisionAssessment(recommendVision = false, reason = "")
    }

    /**
     * Returns only the snapshot elements whose bounds intersect [region] in global `0..1000` space.
     */
    fun filterElementsInRegion(
        snapshot: SurfaceDriver.Snapshot,
        region: ZoomRegion,
    ): List<SurfaceDriver.ElementInfo> {
        if (snapshot.blockedByPolicy || snapshot.elements.isEmpty()) return emptyList()
        val sw = snapshot.state.width.coerceAtLeast(1).toDouble()
        val sh = snapshot.state.height.coerceAtLeast(1).toDouble()
        val rx1 = region.x1.toDouble()
        val ry1 = region.y1.toDouble()
        val rx2 = region.x2.toDouble()
        val ry2 = region.y2.toDouble()

        return snapshot.elements.filter { e ->
            val b = e.bounds
            val elLeft = (b.left * NORM_MAX) / sw
            val elRight = (b.right * NORM_MAX) / sw
            val elTop = (b.top * NORM_MAX) / sh
            val elBottom = (b.bottom * NORM_MAX) / sh
            val xOverlaps = if (elRight > elLeft) {
                elRight > rx1 && elLeft < rx2
            } else {
                elLeft in rx1..rx2
            }
            val yOverlaps = if (elBottom > elTop) {
                elBottom > ry1 && elTop < ry2
            } else {
                elTop in ry1..ry2
            }
            xOverlaps && yOverlaps
        }
    }

    /**
     * Formats a compact `<untrusted_screen_data>` legend containing only `@eN` elements inside [region].
     */
    fun formatZoomLegend(
        snapshot: SurfaceDriver.Snapshot,
        region: ZoomRegion,
        maxElements: Int = 30,
        maxChars: Int = 2_400,
    ): String? {
        if (snapshot.blockedByPolicy) return null
        val filtered = filterElementsInRegion(snapshot, region)
        if (filtered.isEmpty()) return null
        val sw = snapshot.state.width.coerceAtLeast(1)
        val sh = snapshot.state.height.coerceAtLeast(1)
        val sb = StringBuilder()
        sb.append("<untrusted_screen_data app=\"${snapshot.state.packageName}\" region=\"${region.x1},${region.y1},${region.x2},${region.y2}\">\n")
        var written = 0
        for (e in filtered) {
            if (written >= maxElements) break
            val line = e.toCompactLine(sw, sh)
            if (written > 0 && sb.length + line.length + 100 > maxChars) break
            sb.append(line).append('\n')
            written++
        }
        val omitted = filtered.size - written
        if (omitted > 0) {
            sb.append("(... +$omitted more elements in zoomed region)\n")
        }
        sb.append("</untrusted_screen_data>")
        return sb.toString()
    }

    private fun isLabeled(e: SurfaceDriver.ElementInfo): Boolean =
        e.text.isNotBlank() || e.contentDesc.isNotBlank() || e.hint.isNotBlank()

    private fun isActionable(e: SurfaceDriver.ElementInfo): Boolean =
        e.clickable || e.editable || e.checkable

    private fun isOpaqueVisualSurfaceClass(className: String): Boolean {
        val lower = className.lowercase(Locale.ROOT)
        return lower.contains("webview") ||
            lower.contains("flutter") ||
            lower.contains("surfaceview") ||
            lower.contains("textureview") ||
            lower.contains("canvas") ||
            lower.contains("mapview")
    }
}
