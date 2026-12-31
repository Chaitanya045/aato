package page.sharath.aato.core

/**
 * Pure-JVM layout engine for Set-of-Mark `@eN` badge placement on screenshots.
 *
 * Replaces single-corner (`TL_IN`, cap 45) placement with:
 * - Small-control-first prioritization (tiny icon buttons never lose their tag to wrapping cards)
 * - Deterministic 7-anchor fallback (`TL_IN`, `TR_IN`, `BL_IN`, `BR_IN`, `TL_OUT_TOP`, `BL_OUT_BOT`, `CENTER`)
 * - Strict viewport clamping inside `[1, bitmapWidth - 1] x [1, bitmapHeight - 1]`
 * - Zero-overlap collision checks across up to [DEFAULT_MAX_BADGES] (80) badges.
 */
object SetOfMarkLayout {
    const val DEFAULT_MAX_BADGES = 80
    private const val PILL_HORIZONTAL_PAD_PX = 8f
    private const val PILL_VERTICAL_PAD_PX = 6f
    private const val OUTSIDE_ANCHOR_GAP_PX = 1f
    private const val BACKDROP_MAX_WIDTH_RATIO = 0.96f
    private const val BACKDROP_MAX_HEIGHT_RATIO = 0.78f
    private const val MIN_BOX_SPAN_PX = 4f

    enum class Anchor {
        TL_IN,
        TR_IN,
        BL_IN,
        BR_IN,
        TL_OUT_TOP,
        BL_OUT_BOT,
        CENTER,
    }

    data class RectFBox(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val width: Float get() = (right - left).coerceAtLeast(0f)
        val height: Float get() = (bottom - top).coerceAtLeast(0f)

        fun intersects(other: RectFBox): Boolean =
            left < other.right && other.left < right && top < other.bottom && other.top < bottom
    }

    data class PlacedBadge(
        val ref: String,
        val box: RectFBox,
        val tagRect: RectFBox,
        val anchor: Anchor,
    )

    data class LayoutResult(
        val placed: List<PlacedBadge>,
        val skippedRefs: List<String>,
        val totalEligible: Int,
    )

    private class EligibleItem(
        val ref: String,
        val box: RectFBox,
        val origArea: Long,
        val originalIndex: Int,
    )

    private val ANCHOR_ORDER = arrayOf(
        Anchor.TL_IN,
        Anchor.TR_IN,
        Anchor.BL_IN,
        Anchor.BR_IN,
        Anchor.TL_OUT_TOP,
        Anchor.BL_OUT_BOT,
        Anchor.CENTER,
    )

    fun plan(
        elements: List<SurfaceDriver.ElementInfo>,
        origWidth: Int,
        origHeight: Int,
        bitmapWidth: Int,
        bitmapHeight: Int,
        charWidthPx: Float,
        lineHeightPx: Float,
        maxBadges: Int = DEFAULT_MAX_BADGES,
    ): LayoutResult {
        if (elements.isEmpty() || origWidth <= 0 || origHeight <= 0 || bitmapWidth <= 2 || bitmapHeight <= 2) {
            return LayoutResult(emptyList(), emptyList(), 0)
        }

        val minX = 1f
        val minY = 1f
        val maxX = bitmapWidth - 1f
        val maxY = bitmapHeight - 1f
        val maxLeft = (maxX - MIN_BOX_SPAN_PX).coerceAtLeast(minX)
        val maxTop = (maxY - MIN_BOX_SPAN_PX).coerceAtLeast(minY)
        val sx = bitmapWidth.toFloat() / origWidth.toFloat()
        val sy = bitmapHeight.toFloat() / origHeight.toFloat()
        val backdropMaxW = bitmapWidth * BACKDROP_MAX_WIDTH_RATIO
        val backdropMaxH = bitmapHeight * BACKDROP_MAX_HEIGHT_RATIO

        val eligible = ArrayList<EligibleItem>(elements.size)
        for (index in elements.indices) {
            val e = elements[index]
            if (!e.clickable && !e.editable && !e.checkable) continue
            val bounds = e.bounds
            if (bounds.width <= 0 || bounds.height <= 0) continue
            if (bounds.right <= 0 || bounds.bottom <= 0 || bounds.left >= origWidth || bounds.top >= origHeight) continue

            val l = (bounds.left * sx).coerceIn(minX, maxLeft)
            val t = (bounds.top * sy).coerceIn(minY, maxTop)
            val r = (bounds.right * sx).coerceIn((l + MIN_BOX_SPAN_PX).coerceAtMost(maxX), maxX)
            val b = (bounds.bottom * sy).coerceIn((t + MIN_BOX_SPAN_PX).coerceAtMost(maxY), maxY)
            if ((r - l) > backdropMaxW && (b - t) > backdropMaxH) continue

            val origArea = bounds.width.toLong() * bounds.height.toLong()
            eligible.add(
                EligibleItem(
                    ref = e.ref,
                    box = RectFBox(l, t, r, b),
                    origArea = origArea,
                    originalIndex = index,
                ),
            )
        }

        val totalEligible = eligible.size
        if (totalEligible == 0) {
            return LayoutResult(emptyList(), emptyList(), 0)
        }
        if (maxBadges <= 0) {
            val allSkipped = ArrayList<String>(totalEligible)
            for (i in eligible.indices) allSkipped.add(eligible[i].ref)
            return LayoutResult(emptyList(), allSkipped, totalEligible)
        }

        // Prioritize smaller/more-specific interactive controls before large wrapping cards
        // while preserving original reading order among equal-sized controls.
        eligible.sortWith { a, b ->
            val cmp = a.origArea.compareTo(b.origArea)
            if (cmp != 0) cmp else a.originalIndex.compareTo(b.originalIndex)
        }

        val safeCharW = charWidthPx.coerceAtLeast(1f)
        val safeLineH = lineHeightPx.coerceAtLeast(1f)
        val maxSpanX = (maxX - minX).coerceAtLeast(1f)
        val maxSpanY = (maxY - minY).coerceAtLeast(1f)
        val pillH = (safeLineH + PILL_VERTICAL_PAD_PX).coerceAtMost(maxSpanY)

        val placed = ArrayList<PlacedBadge>(minOf(totalEligible, maxBadges))
        val skipped = ArrayList<String>()

        for (i in eligible.indices) {
            val item = eligible[i]
            if (placed.size >= maxBadges) {
                skipped.add(item.ref)
                continue
            }

            val pillW = (item.ref.length * safeCharW + PILL_HORIZONTAL_PAD_PX).coerceAtMost(maxSpanX)
            val maxCandLeft = maxX - pillW
            val maxCandTop = maxY - pillH
            val box = item.box

            var chosenRect: RectFBox? = null
            var chosenAnchor: Anchor? = null

            for (aIdx in ANCHOR_ORDER.indices) {
                val anchor = ANCHOR_ORDER[aIdx]
                val rawLeft: Float
                val rawTop: Float
                when (anchor) {
                    Anchor.TL_IN -> {
                        rawLeft = box.left
                        rawTop = box.top
                    }
                    Anchor.TR_IN -> {
                        rawLeft = box.right - pillW
                        rawTop = box.top
                    }
                    Anchor.BL_IN -> {
                        rawLeft = box.left
                        rawTop = box.bottom - pillH
                    }
                    Anchor.BR_IN -> {
                        rawLeft = box.right - pillW
                        rawTop = box.bottom - pillH
                    }
                    Anchor.TL_OUT_TOP -> {
                        rawLeft = box.left
                        rawTop = box.top - pillH - OUTSIDE_ANCHOR_GAP_PX
                    }
                    Anchor.BL_OUT_BOT -> {
                        rawLeft = box.left
                        rawTop = box.bottom + OUTSIDE_ANCHOR_GAP_PX
                    }
                    Anchor.CENTER -> {
                        rawLeft = (box.left + box.right - pillW) * 0.5f
                        rawTop = (box.top + box.bottom - pillH) * 0.5f
                    }
                }

                val cl = rawLeft.coerceIn(minX, maxCandLeft)
                val ct = rawTop.coerceIn(minY, maxCandTop)
                val cr = cl + pillW
                val cb = ct + pillH

                if (!intersectsAny(placed, cl, ct, cr, cb)) {
                    chosenRect = RectFBox(cl, ct, cr, cb)
                    chosenAnchor = anchor
                    break
                }
            }

            if (chosenRect != null && chosenAnchor != null) {
                placed.add(PlacedBadge(item.ref, box, chosenRect, chosenAnchor))
            } else {
                skipped.add(item.ref)
            }
        }

        return LayoutResult(placed = placed, skippedRefs = skipped, totalEligible = totalEligible)
    }

    private fun intersectsAny(
        placed: ArrayList<PlacedBadge>,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
    ): Boolean {
        for (i in 0 until placed.size) {
            val r = placed[i].tagRect
            if (left < r.right && r.left < right && top < r.bottom && r.top < bottom) {
                return true
            }
        }
        return false
    }
}
