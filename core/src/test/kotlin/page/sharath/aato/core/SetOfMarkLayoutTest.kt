package page.sharath.aato.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import page.sharath.aato.core.SetOfMarkLayout.Anchor
import page.sharath.aato.core.SetOfMarkLayout.LayoutResult
import page.sharath.aato.core.SetOfMarkLayout.RectFBox

class SetOfMarkLayoutTest {
    private val origW = 1080
    private val origH = 2400
    private val bmpW = 540
    private val bmpH = 1200
    private val lineH = (bmpW * 0.022f).coerceIn(11f, 16f) // 11.88f
    private val charW = lineH * 0.6f // ~7.128f (Android Typeface.MONOSPACE advance)

    /**
     * Exact pre-fix legacy behavior from AatoAccessibilityService.drawSetOfMark():
     * - Top-left inside only (`TL_IN`)
     * - No small-control priority
     * - Hard cap at 45 badges
     */
    private fun legacyTopLeftPlan(
        elements: List<SurfaceDriver.ElementInfo>,
        origWidth: Int = origW,
        origHeight: Int = origH,
        bitmapWidth: Int = bmpW,
        bitmapHeight: Int = bmpH,
        charWidthPx: Float = charW,
        lineHeightPx: Float = lineH,
        legacyCap: Int = 45,
    ): LayoutResult {
        val sx = bitmapWidth.toFloat() / origWidth.toFloat()
        val sy = bitmapHeight.toFloat() / origHeight.toFloat()
        val placed = mutableListOf<SetOfMarkLayout.PlacedBadge>()
        val skipped = mutableListOf<String>()
        var totalEligible = 0
        for (e in elements) {
            if (!e.clickable && !e.editable && !e.checkable) continue
            val l = (e.bounds.left * sx).coerceIn(1f, (bitmapWidth - 5f).coerceAtLeast(1f))
            val t = (e.bounds.top * sy).coerceIn(1f, (bitmapHeight - 5f).coerceAtLeast(1f))
            val r = (e.bounds.right * sx).coerceIn((l + 4f).coerceAtMost(bitmapWidth - 1f), bitmapWidth - 1f)
            val b = (e.bounds.bottom * sy).coerceIn((t + 4f).coerceAtMost(bitmapHeight - 1f), bitmapHeight - 1f)
            if ((r - l) > bitmapWidth * 0.96f && (b - t) > bitmapHeight * 0.78f) continue
            totalEligible++
            if (placed.size >= legacyCap) {
                skipped.add(e.ref)
                continue
            }
            val tw = e.ref.length * charWidthPx
            val tagRect = RectFBox(
                left = l,
                top = t,
                right = (l + tw + 8f).coerceAtMost(bitmapWidth - 1f),
                bottom = (t + lineHeightPx + 6f).coerceAtMost(bitmapHeight - 1f),
            )
            if (placed.any { it.tagRect.intersects(tagRect) }) {
                skipped.add(e.ref)
                continue
            }
            placed.add(SetOfMarkLayout.PlacedBadge(e.ref, RectFBox(l, t, r, b), tagRect, Anchor.TL_IN))
        }
        return LayoutResult(placed, skipped, totalEligible)
    }

    private fun button(
        index: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        label: String = "Btn $index",
        clickable: Boolean = true,
        editable: Boolean = false,
        checkable: Boolean = false,
    ): SurfaceDriver.ElementInfo = SurfaceDriver.ElementInfo(
        ref = "@e$index",
        className = "android.widget.Button",
        text = label,
        bounds = SurfaceDriver.Bounds(left, top, right, bottom),
        clickable = clickable,
        editable = editable,
        checkable = checkable,
    )

    private fun assertValidLayout(result: LayoutResult, bitmapWidth: Int = bmpW, bitmapHeight: Int = bmpH) {
        assertEquals(
            "placed + skipped must equal totalEligible",
            result.totalEligible,
            result.placed.size + result.skippedRefs.size,
        )
        val minX = 1f
        val minY = 1f
        val maxX = bitmapWidth - 1f
        val maxY = bitmapHeight - 1f
        for (badge in result.placed) {
            val r = badge.tagRect
            assertTrue("${badge.ref} tagRect.left=${r.left} < $minX", r.left >= minX)
            assertTrue("${badge.ref} tagRect.top=${r.top} < $minY", r.top >= minY)
            assertTrue("${badge.ref} tagRect.right=${r.right} > $maxX", r.right <= maxX)
            assertTrue("${badge.ref} tagRect.bottom=${r.bottom} > $maxY", r.bottom <= maxY)
            assertTrue("${badge.ref} tagRect must have positive width", r.width > 0f)
            assertTrue("${badge.ref} tagRect must have positive height", r.height > 0f)
        }
        for (i in result.placed.indices) {
            for (j in i + 1 until result.placed.size) {
                val a = result.placed[i]
                val b = result.placed[j]
                assertFalse(
                    "Overlapping tagRects: ${a.ref} (${a.tagRect}) intersects ${b.ref} (${b.tagRect})",
                    a.tagRect.intersects(b.tagRect),
                )
            }
        }
    }

    /**
     * Dense icon toolbar: 16 compact adjacent icon buttons (60px x 76px orig -> 30px x 38px bitmap)
     * across a single horizontal toolbar row (starting at @e10 so 4-char tags are ~36.5px wide > 30px button width).
     */
    private fun buildDenseToolbarElements(): List<SurfaceDriver.ElementInfo> {
        val list = mutableListOf<SurfaceDriver.ElementInfo>()
        val startX = 60
        val topY = 200
        val btnW = 60 // 30px in 540px bitmap (< 36.5px pill width for @e10..@e25)
        val btnH = 76 // 38px in 540px bitmap (> 2 * 17.88px pill height)
        for (i in 0 until 16) {
            val l = startX + i * btnW
            list.add(button(10 + i, l, topY, l + btnW, topY + btnH, "Tool ${i + 1}"))
        }
        return list
    }

    /**
     * Tight 7x6 calendar grid (42 cells): each cell 64px x 76px orig (32px x 38px bitmap).
     * 4-char tags (@e10..@e51) are ~36.5px wide, overflowing adjacent cells on TL_IN.
     */
    private fun buildCalendarGridElements(): List<SurfaceDriver.ElementInfo> {
        val list = mutableListOf<SurfaceDriver.ElementInfo>()
        val startX = 120
        val startY = 400
        val cellW = 64 // 32px in bitmap
        val cellH = 76 // 38px in bitmap
        var idx = 10
        for (row in 0 until 6) {
            for (col in 0 until 7) {
                val l = startX + col * cellW
                val t = startY + row * cellH
                list.add(button(idx, l, t, l + cellW, t + cellH, "${row * 7 + col + 1}"))
                idx++
            }
        }
        return list
    }

    /**
     * Dense 60-chip / toolbar + calendar + chip screen hitting BOTH tight collisions AND old 45-badge cap.
     * - 10 compact toolbar buttons (58px x 76px orig)
     * - 42 compact 7x6 calendar cells (64px x 76px orig)
     * - 8 compact filter chips (64px x 76px orig)
     */
    private fun buildSixtyChipScreenElements(): List<SurfaceDriver.ElementInfo> {
        val list = mutableListOf<SurfaceDriver.ElementInfo>()
        var idx = 10
        // 10 dense toolbar buttons
        for (i in 0 until 10) {
            val l = 60 + i * 58
            list.add(button(idx++, l, 180, l + 58, 256, "T${i + 1}"))
        }
        // 7x6 = 42 compact calendar cells
        for (row in 0 until 6) {
            for (col in 0 until 7) {
                val l = 120 + col * 64
                val t = 340 + row * 76
                list.add(button(idx++, l, t, l + 64, t + 76, "D${row * 7 + col + 1}"))
            }
        }
        // 8 compact filter chips
        for (i in 0 until 8) {
            val l = 80 + i * 64
            list.add(button(idx++, l, 900, l + 64, 976, "C${i + 1}"))
        }
        return list
    }

    @Test
    fun denseToolbarDramaticallyImprovesCoverageWithZeroOverlap() {
        val elements = buildDenseToolbarElements()
        val before = legacyTopLeftPlan(elements)
        val after = SetOfMarkLayout.plan(elements, origW, origH, bmpW, bmpH, charW, lineH)

        assertValidLayout(after)
        val beforePct = before.placed.size * 100.0 / before.totalEligible
        val afterPct = after.placed.size * 100.0 / after.totalEligible
        println(
            "BENCH dense_toolbar: BEFORE=${before.placed.size}/${before.totalEligible} " +
                "(${String.format("%.1f", beforePct)}%, skipped=${before.skippedRefs.size}) -> " +
                "AFTER=${after.placed.size}/${after.totalEligible} " +
                "(${String.format("%.1f", afterPct)}%, skipped=${after.skippedRefs.size})",
        )

        assertTrue("Legacy should drop dense toolbar buttons", before.skippedRefs.isNotEmpty())
        assertEquals("Multi-corner layout should place all 16 dense toolbar buttons", 16, after.placed.size)
        assertTrue("After coverage ($afterPct%) must beat Before ($beforePct%)", after.placed.size > before.placed.size)
        assertTrue(
            "Non-TL_IN anchors should be used to resolve collisions",
            after.placed.any { it.anchor != Anchor.TL_IN },
        )
    }

    @Test
    fun calendarGrid7x6PlacesAll42TightCellsWithoutOverlap() {
        val elements = buildCalendarGridElements()
        val before = legacyTopLeftPlan(elements)
        val after = SetOfMarkLayout.plan(elements, origW, origH, bmpW, bmpH, charW, lineH)

        assertValidLayout(after)
        val beforePct = before.placed.size * 100.0 / before.totalEligible
        val afterPct = after.placed.size * 100.0 / after.totalEligible
        println(
            "BENCH calendar_7x6: BEFORE=${before.placed.size}/${before.totalEligible} " +
                "(${String.format("%.1f", beforePct)}%, skipped=${before.skippedRefs.size}) -> " +
                "AFTER=${after.placed.size}/${after.totalEligible} " +
                "(${String.format("%.1f", afterPct)}%, skipped=${after.skippedRefs.size})",
        )

        assertTrue("Legacy should drop >= 15 tight calendar cells", before.skippedRefs.size >= 15)
        assertEquals("Multi-corner layout should place all 42 tight calendar cells", 42, after.placed.size)
        assertEquals(0, after.skippedRefs.size)
    }

    @Test
    fun sixtyChipScreenBreaks45CapAndAchievesFullCoverage() {
        val elements = buildSixtyChipScreenElements()
        val before = legacyTopLeftPlan(elements)
        val after = SetOfMarkLayout.plan(elements, origW, origH, bmpW, bmpH, charW, lineH)

        assertValidLayout(after)
        val beforePct = before.placed.size * 100.0 / before.totalEligible
        val afterPct = after.placed.size * 100.0 / after.totalEligible
        println(
            "BENCH sixty_chip_screen: BEFORE=${before.placed.size}/${before.totalEligible} " +
                "(${String.format("%.1f", beforePct)}%, skipped=${before.skippedRefs.size}) -> " +
                "AFTER=${after.placed.size}/${after.totalEligible} " +
                "(${String.format("%.1f", afterPct)}%, skipped=${after.skippedRefs.size})",
        )

        assertTrue("Legacy must be capped well below 60", before.placed.size <= 45)
        assertEquals("Multi-corner layout with cap 80 should place all 60 controls", 60, after.placed.size)
        assertEquals(0, after.skippedRefs.size)
        assertTrue(after.placed.size > before.placed.size)
    }

    @Test
    fun smallIconButtonsInsideLargeWrappingCardArePrioritizedFirst() {
        // Large clickable card appears BEFORE its tiny nested icon buttons in DFS tree order.
        val outerCard = button(1, 40, 300, 1040, 620, "Product Card")
        val topLeftIcon = button(2, 40, 300, 100, 360, "Badge Icon")
        val topRightIcon = button(3, 980, 300, 1040, 360, "Favorite")

        // Even with maxBadges = 2, the two tiny icon buttons must beat the outer wrapping card!
        val tightCap = SetOfMarkLayout.plan(
            elements = listOf(outerCard, topLeftIcon, topRightIcon),
            origWidth = origW,
            origHeight = origH,
            bitmapWidth = bmpW,
            bitmapHeight = bmpH,
            charWidthPx = charW,
            lineHeightPx = lineH,
            maxBadges = 2,
        )
        assertValidLayout(tightCap)
        assertEquals(setOf("@e2", "@e3"), tightCap.placed.map { it.ref }.toSet())
        assertEquals(listOf("@e1"), tightCap.skippedRefs)

        // With normal cap, all 3 place cleanly: tiny top-left icon keeps TL_IN, outer card moves to another corner!
        val full = SetOfMarkLayout.plan(
            elements = listOf(outerCard, topLeftIcon, topRightIcon),
            origWidth = origW,
            origHeight = origH,
            bitmapWidth = bmpW,
            bitmapHeight = bmpH,
            charWidthPx = charW,
            lineHeightPx = lineH,
        )
        assertValidLayout(full)
        assertEquals(3, full.placed.size)
        val iconBadge = full.placed.first { it.ref == "@e2" }
        val cardBadge = full.placed.first { it.ref == "@e1" }
        assertEquals("Small top-left icon should win TL_IN", Anchor.TL_IN, iconBadge.anchor)
        assertTrue("Outer card should yield TL_IN to small nested icon", cardBadge.anchor != Anchor.TL_IN)
    }

    @Test
    fun deterministicSevenAnchorFallbackOrderAndStrictEdgeClamping() {
        // Place a medium card at (200, 400)-(600, 640) orig -> (100, 200)-(300, 320) bitmap.
        // Pre-occupy its anchors one by one using smaller buttons (prioritized first) to prove
        // exact deterministic fallback order: TL_IN -> TR_IN -> BL_IN -> BR_IN -> TL_OUT_TOP -> BL_OUT_BOT -> CENTER.
        val targetCard = button(99, 200, 400, 600, 640, "Card")

        fun planWithBlockers(blockers: List<SurfaceDriver.ElementInfo>): Anchor {
            val res = SetOfMarkLayout.plan(
                elements = blockers + targetCard,
                origWidth = origW,
                origHeight = origH,
                bitmapWidth = bmpW,
                bitmapHeight = bmpH,
                charWidthPx = charW,
                lineHeightPx = lineH,
            )
            assertValidLayout(res)
            return res.placed.first { it.ref == "@e99" }.anchor
        }

        // Small blocker buttons (20x20 orig -> 10x10 bitmap) positioned right at each corner of targetCard
        val bTl = button(10, 200, 400, 220, 420) // occupies TL_IN of targetCard
        val bTr = button(11, 520, 400, 540, 420) // occupies TR_IN of targetCard (pill right near 300)
        val bBl = button(12, 200, 600, 220, 620) // occupies BL_IN of targetCard
        val bBr = button(13, 520, 600, 540, 620) // occupies BR_IN of targetCard
        val bTopOut = button(14, 200, 360, 220, 380) // occupies TL_OUT_TOP of targetCard
        val bBotOut = button(15, 200, 642, 220, 662) // occupies BL_OUT_BOT of targetCard

        assertEquals(Anchor.TL_IN, planWithBlockers(emptyList()))
        assertEquals(Anchor.TR_IN, planWithBlockers(listOf(bTl)))
        assertEquals(Anchor.BL_IN, planWithBlockers(listOf(bTl, bTr)))
        assertEquals(Anchor.BR_IN, planWithBlockers(listOf(bTl, bTr, bBl)))
        assertEquals(Anchor.TL_OUT_TOP, planWithBlockers(listOf(bTl, bTr, bBl, bBr)))
        assertEquals(Anchor.BL_OUT_BOT, planWithBlockers(listOf(bTl, bTr, bBl, bBr, bTopOut)))
        assertEquals(Anchor.CENTER, planWithBlockers(listOf(bTl, bTr, bBl, bBr, bTopOut, bBotOut)))

        // Screen-edge clamping: buttons flush against all 4 borders must stay strictly in [1, W-1] x [1, H-1]
        val edgeButtons = listOf(
            button(1, 0, 0, 40, 40, "TopLeft"),
            button(2, 1050, 0, 1080, 40, "TopRight"),
            button(3, 0, 2360, 40, 2400, "BottomLeft"),
            button(4, 1050, 2360, 1080, 2400, "BottomRight"),
        )
        val edgeRes = SetOfMarkLayout.plan(edgeButtons, origW, origH, bmpW, bmpH, charW, lineH)
        assertValidLayout(edgeRes)
        assertEquals(4, edgeRes.placed.size)
    }

    @Test
    fun filtersNonActionableAndFullScreenBackdropsAndEnforcesCap80() {
        val elements = mutableListOf<SurfaceDriver.ElementInfo>()
        // Non-actionable static text (ignored)
        elements.add(button(1, 40, 40, 400, 100, "Title", clickable = false))
        // Full-screen clickable backdrop (>96% width and >78% height -> ignored)
        elements.add(button(2, 0, 0, 1080, 2200, "Backdrop", clickable = true))
        // Editable + checkable controls (included even if clickable=false)
        elements.add(button(3, 40, 120, 200, 180, "Email", clickable = false, editable = true))
        elements.add(button(4, 240, 120, 320, 180, "Remember", clickable = false, checkable = true))
        // 85 compact clickable grid buttons (total eligible = 87 -> cap 80 leaves 7 skipped)
        var idx = 10
        for (row in 0 until 17) {
            for (col in 0 until 5) {
                val l = 40 + col * 200
                val t = 240 + row * 120
                elements.add(button(idx++, l, t, l + 180, t + 100, "G$idx"))
            }
        }

        val res = SetOfMarkLayout.plan(elements, origW, origH, bmpW, bmpH, charW, lineH)
        assertValidLayout(res)
        assertEquals(87, res.totalEligible)
        assertEquals(80, res.placed.size)
        assertEquals(7, res.skippedRefs.size)
        assertFalse(res.placed.any { it.ref == "@e1" || it.ref == "@e2" })
        assertTrue(res.placed.any { it.ref == "@e3" })
        assertTrue(res.placed.any { it.ref == "@e4" })
    }

    @Test
    fun handlesInvalidDimensionsZeroAreaOffscreenAndZeroMaxBadgesGracefully() {
        val validBtn = button(1, 100, 100, 200, 160)
        val zeroArea = button(2, 100, 100, 100, 160)
        val offscreen = button(3, 1200, 100, 1300, 160)

        assertEquals(0, SetOfMarkLayout.plan(emptyList(), origW, origH, bmpW, bmpH, charW, lineH).totalEligible)
        assertEquals(0, SetOfMarkLayout.plan(listOf(validBtn), 0, origH, bmpW, bmpH, charW, lineH).totalEligible)
        assertEquals(0, SetOfMarkLayout.plan(listOf(validBtn), origW, origH, 2, bmpH, charW, lineH).totalEligible)

        val filtered = SetOfMarkLayout.plan(listOf(validBtn, zeroArea, offscreen), origW, origH, bmpW, bmpH, charW, lineH)
        assertValidLayout(filtered)
        assertEquals(1, filtered.totalEligible)
        assertEquals(listOf("@e1"), filtered.placed.map { it.ref })

        val zeroCap = SetOfMarkLayout.plan(listOf(validBtn), origW, origH, bmpW, bmpH, charW, lineH, maxBadges = 0)
        assertValidLayout(zeroCap)
        assertEquals(1, zeroCap.totalEligible)
        assertEquals(0, zeroCap.placed.size)
        assertEquals(listOf("@e1"), zeroCap.skippedRefs)
    }

    @Test
    fun subMillisecondLayoutLatencyOnDenseScreen() {
        val elements = buildSixtyChipScreenElements()
        // Warm up JIT
        repeat(50) {
            SetOfMarkLayout.plan(elements, origW, origH, bmpW, bmpH, charW, lineH)
        }
        val iterations = 200
        val startNs = System.nanoTime()
        var totalPlaced = 0
        repeat(iterations) {
            totalPlaced += SetOfMarkLayout.plan(elements, origW, origH, bmpW, bmpH, charW, lineH).placed.size
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        val avgMs = elapsedMs / iterations
        println("BENCH latency_60_dense: avg=${String.format("%.4f", avgMs)}ms over $iterations runs (placed=${totalPlaced / iterations})")
        assertEquals(60 * iterations, totalPlaced)
        assertTrue("Expected sub-millisecond average layout latency, got ${avgMs}ms", avgMs < 1.0)
    }
}
