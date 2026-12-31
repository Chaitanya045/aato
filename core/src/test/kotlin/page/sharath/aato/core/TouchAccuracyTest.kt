package page.sharath.aato.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchAccuracyTest {

    private val sw = 1080
    private val sh = 2400

    private fun contains(bounds: SurfaceDriver.Bounds, x: Int, y: Int): Boolean =
        x in bounds.left..bounds.right && y in bounds.top..bounds.bottom

    @Test
    fun bug1_isNodeLabelStillValidDetectsShiftedRecycledRowsAndNormalizesFormats() {
        // Recycled/shifted RecyclerView row must be rejected!
        assertFalse(
            "Shifted row label must be rejected",
            LiveTargetResolver.isNodeLabelStillValid(
                expectedLabel = "Row #1 · Approve Invoice #901",
                liveText = "New Alert #A · Dismiss Ad",
                liveContentDesc = "",
            ),
        )
        assertFalse(
            "Cleared live text+desc when expected label was non-empty must be rejected",
            LiveTargetResolver.isNodeLabelStillValid(
                expectedLabel = "Confirm Order #442",
                liveText = "",
                liveContentDesc = "",
            ),
        )
        assertFalse(
            "Combined label with shifted contentDesc must be rejected",
            LiveTargetResolver.isNodeLabelStillValid(
                expectedLabel = "Confirm (Order #442)",
                liveText = "Confirm",
                liveContentDesc = "Order #443",
            ),
        )

        // Valid matches: case-insensitive, trimmed/collapsed whitespace, contentDesc, combined "text (desc)", blank expected.
        assertTrue(
            LiveTargetResolver.isNodeLabelStillValid(
                expectedLabel = "  confirm   order #442 ",
                liveText = "Confirm Order\n#442",
                liveContentDesc = "",
            ),
        )
        assertTrue(
            LiveTargetResolver.isNodeLabelStillValid(
                expectedLabel = "Close dialog",
                liveText = "",
                liveContentDesc = "  CLOSE   DIALOG ",
            ),
        )
        assertTrue(
            "Combined 'text (desc)' from ElementInfo.toCompactLine must validate cleanly",
            LiveTargetResolver.isNodeLabelStillValid(
                expectedLabel = "Confirm Order #442 (Express Checkout)",
                liveText = "Confirm Order #442",
                liveContentDesc = "Express Checkout",
            ),
        )
        assertTrue(
            "Case-insensitive + whitespace normalized combined 'text (desc)' must validate",
            LiveTargetResolver.isNodeLabelStillValid(
                expectedLabel = "confirm order #442 ( express   checkout )",
                liveText = "Confirm Order #442",
                liveContentDesc = "Express Checkout",
            ),
        )
        assertTrue(
            "Unlabeled icon button (empty expectedLabel) should remain valid",
            LiveTargetResolver.isNodeLabelStillValid(
                expectedLabel = "",
                liveText = "",
                liveContentDesc = "",
            ),
        )
    }

    @Test
    fun bug1_resolveTapRefRecoversShiftedListRowInsteadOfTappingRecycledSlot() {
        val oldSlotBounds = SurfaceDriver.Bounds(40, 300, 1040, 440)
        val newTargetBounds = SurfaceDriver.Bounds(40, 620, 1040, 760)

        val liveNewTopRow = SurfaceDriver.ElementInfo(
            ref = "@e1",
            className = "android.widget.TextView",
            text = "New Alert #A · Dismiss Ad",
            bounds = oldSlotBounds,
            clickable = true,
            windowLayer = 10,
            stableUid = "u_new_alert_a",
        )
        val liveShiftedTarget = SurfaceDriver.ElementInfo(
            ref = "@e3",
            className = "android.widget.TextView",
            text = "Row #1 · Approve Invoice #901",
            bounds = newTargetBounds,
            clickable = true,
            windowLayer = 10,
            stableUid = "u_row_1_invoice_901",
        )

        // Cached AccessibilityNodeInfo at slot 0 STILL reports visible=true at oldSlotBounds,
        // but its live text changed because the RecyclerView/list rebound slot 0!
        val res = LiveTargetResolver.resolveTapRef(
            ref = "@e1",
            expectedLabel = "Row #1 · Approve Invoice #901",
            expectedUid = "u_row_1_invoice_901",
            expectedViewId = "",
            expectedBounds = oldSlotBounds,
            hasCachedNode = true,
            cachedNodeVisible = true,
            cachedNodeBounds = oldSlotBounds,
            cachedNodeLiveText = "New Alert #A · Dismiss Ad",
            cachedNodeLiveContentDesc = "",
            cachedNodeWindowLayer = 10,
            liveElements = listOf(liveNewTopRow, liveShiftedTarget),
            screenWidth = sw,
            screenHeight = sh,
        )

        assertTrue("Expected shifted row to be recovered, got $res", res is LiveTargetResolver.TapRefResolution.Resolved)
        val resolved = res as LiveTargetResolver.TapRefResolution.Resolved
        assertFalse("Must NOT trust recycled cachedNode", resolved.usedCachedNode)
        assertEquals(LiveTargetResolver.SnapStrategy.STABLE_UID, resolved.recoveredStrategy)
        assertEquals(newTargetBounds, resolved.bounds)
        assertTrue(
            "Tap point (${resolved.pixelX},${resolved.pixelY}) must land inside shifted row $newTargetBounds",
            contains(newTargetBounds, resolved.pixelX, resolved.pixelY),
        )
    }

    @Test
    fun bug2_resolveTapRefFailsClosedWhenVanishedAndOnlyFallsBackIfNeverCached() {
        val staleBounds = SurfaceDriver.Bounds(100, 1800, 980, 1940)
        val unrelatedButtonUnderneath = SurfaceDriver.ElementInfo(
            ref = "@e1",
            className = "android.widget.Button",
            text = "Delete Account",
            bounds = staleBounds,
            clickable = true,
            windowLayer = 10,
            stableUid = "u_delete_account",
        )

        // Case A: cachedNode vanished (refresh=false / not visible) AND drifted recovery returns null -> FAIL CLOSED!
        val vanishedRes = LiveTargetResolver.resolveTapRef(
            ref = "@e5",
            expectedLabel = "Confirm Order",
            expectedUid = "u_confirm_order",
            expectedViewId = "com.shop:id/btn_confirm",
            expectedBounds = staleBounds,
            hasCachedNode = true,
            cachedNodeVisible = false,
            cachedNodeBounds = null,
            cachedNodeLiveText = "",
            cachedNodeLiveContentDesc = "",
            cachedNodeWindowLayer = 10,
            liveElements = listOf(unrelatedButtonUnderneath),
            screenWidth = sw,
            screenHeight = sh,
        )
        assertTrue("Expected vanished cached ref to fail closed, got $vanishedRes", vanishedRes is LiveTargetResolver.TapRefResolution.Missing)
        assertEquals(
            "Error: ref @e5 \"Confirm Order\" is no longer on screen (run phone snap)",
            (vanishedRes as LiveTargetResolver.TapRefResolution.Missing).reason,
        )

        // Case B: cachedNode recycled to different label AND target completely gone from screen -> FAIL CLOSED!
        val recycledGoneRes = LiveTargetResolver.resolveTapRef(
            ref = "@e5",
            expectedLabel = "Confirm Order",
            expectedUid = "u_confirm_order",
            expectedViewId = "com.shop:id/btn_confirm",
            expectedBounds = staleBounds,
            hasCachedNode = true,
            cachedNodeVisible = true,
            cachedNodeBounds = staleBounds,
            cachedNodeLiveText = "Delete Account",
            cachedNodeLiveContentDesc = "",
            cachedNodeWindowLayer = 10,
            liveElements = listOf(unrelatedButtonUnderneath),
            screenWidth = sw,
            screenHeight = sh,
        )
        assertTrue("Expected recycled+vanished ref to fail closed, got $recycledGoneRes", recycledGoneRes is LiveTargetResolver.TapRefResolution.Missing)
        assertEquals(
            "Error: ref @e5 \"Confirm Order\" is no longer on screen (run phone snap)",
            (recycledGoneRes as LiveTargetResolver.TapRefResolution.Missing).reason,
        )

        // Case C: cachedNode refreshed as visible, but its bounds moved completely off-screen -> FAIL CLOSED!
        val offscreenRes = LiveTargetResolver.resolveTapRef(
            ref = "@e5",
            expectedLabel = "Confirm Order",
            expectedUid = "u_confirm_order",
            expectedViewId = "com.shop:id/btn_confirm",
            expectedBounds = staleBounds,
            hasCachedNode = true,
            cachedNodeVisible = true,
            cachedNodeBounds = SurfaceDriver.Bounds(100, -300, 980, -160),
            cachedNodeLiveText = "Confirm Order",
            cachedNodeLiveContentDesc = "",
            cachedNodeWindowLayer = 10,
            liveElements = listOf(unrelatedButtonUnderneath),
            screenWidth = sw,
            screenHeight = sh,
        )
        assertTrue("Off-screen cachedNode with no live recovery must fail closed", offscreenRes is LiveTargetResolver.TapRefResolution.Missing)
        assertEquals(
            "Error: ref @e5 \"Confirm Order\" is no longer on screen (run phone snap)",
            (offscreenRes as LiveTargetResolver.TapRefResolution.Missing).reason,
        )

        // Case D: cachedNode was NEVER cached (synthetic/legacy fallback) -> allow direct-bounds tap.
        val legacyRes = LiveTargetResolver.resolveTapRef(
            ref = "@e5",
            expectedLabel = "Legacy Node",
            expectedUid = "",
            expectedViewId = "",
            expectedBounds = staleBounds,
            hasCachedNode = false,
            cachedNodeVisible = false,
            cachedNodeBounds = null,
            cachedNodeLiveText = "",
            cachedNodeLiveContentDesc = "",
            cachedNodeWindowLayer = -1,
            liveElements = emptyList(),
            screenWidth = sw,
            screenHeight = sh,
        )
        assertTrue("Uncached synthetic/legacy ref should retain direct-bounds fallback, got $legacyRes", legacyRes is LiveTargetResolver.TapRefResolution.Resolved)
        val legacyResolved = legacyRes as LiveTargetResolver.TapRefResolution.Resolved
        assertTrue(legacyResolved.usedDirectBoundsFallback)
        assertEquals(staleBounds.centerX, legacyResolved.pixelX)
        assertEquals(staleBounds.centerY, legacyResolved.pixelY)
    }

    @Test
    fun bug3_findSafeTapPointAvoidsSmallerClickableFabAndHigherLayerDialog() {
        val cardBounds = SurfaceDriver.Bounds(40, 400, 1040, 900) // center = (540, 650)
        val card = SurfaceDriver.ElementInfo(
            ref = "@e1",
            className = "android.widget.LinearLayout",
            text = "Confirm Order #442",
            bounds = cardBounds,
            clickable = true,
            windowLayer = 10,
            stableUid = "u_card_442",
        )
        val centerFabBounds = SurfaceDriver.Bounds(420, 580, 660, 720) // covers (540, 650)!
        val centerFab = SurfaceDriver.ElementInfo(
            ref = "@e2",
            className = "android.widget.Button",
            text = "Cancel",
            bounds = centerFabBounds,
            clickable = true,
            windowLayer = 10,
            stableUid = "u_fab_cancel",
        )

        // 1. Same-layer strictly smaller clickable FAB over card center -> dodge FAB!
        val safeCardPoint = LiveTargetResolver.findSafeTapPoint(card, listOf(card, centerFab), sw, sh)
        assertTrue("Center should be detected as occluded by Cancel FAB", safeCardPoint.occludedCenter)
        assertEquals(1, safeCardPoint.avoidedCount)
        assertTrue(
            "Safe tap (${safeCardPoint.pixelX},${safeCardPoint.pixelY}) must stay inside card $cardBounds",
            contains(cardBounds, safeCardPoint.pixelX, safeCardPoint.pixelY),
        )
        assertFalse(
            "Safe tap (${safeCardPoint.pixelX},${safeCardPoint.pixelY}) must NOT land inside occluding FAB $centerFabBounds",
            contains(centerFabBounds, safeCardPoint.pixelX, safeCardPoint.pixelY),
        )

        // 2. Tapping the inner FAB itself -> larger parent card must NOT occlude its own child!
        val safeFabPoint = LiveTargetResolver.findSafeTapPoint(centerFab, listOf(card, centerFab), sw, sh)
        assertFalse("Parent card must not occlude smaller child FAB", safeFabPoint.occludedCenter)
        assertEquals(centerFabBounds.centerX, safeFabPoint.pixelX)
        assertEquals(centerFabBounds.centerY, safeFabPoint.pixelY)

        // 3. Higher-layer dialog/sticky bar covering bottom+center of card -> pick exposed upper strip!
        val dialogBounds = SurfaceDriver.Bounds(0, 600, 1080, 1200)
        val higherDialog = SurfaceDriver.ElementInfo(
            ref = "@e9",
            className = "android.widget.FrameLayout",
            text = "Promo Offer",
            bounds = dialogBounds,
            clickable = false, // even non-clickable higher-layer window blocks touches!
            windowLayer = 20,
            stableUid = "u_dialog_promo",
        )
        val safeAboveDialog = LiveTargetResolver.findSafeTapPoint(card, listOf(card, higherDialog), sw, sh)
        assertTrue("Center should be detected as occluded by higher-layer dialog", safeAboveDialog.occludedCenter)
        assertEquals(1, safeAboveDialog.avoidedCount)
        assertTrue(contains(cardBounds, safeAboveDialog.pixelX, safeAboveDialog.pixelY))
        assertFalse(
            "Safe tap (${safeAboveDialog.pixelX},${safeAboveDialog.pixelY}) must avoid higher-layer dialog $dialogBounds",
            contains(dialogBounds, safeAboveDialog.pixelX, safeAboveDialog.pixelY),
        )

        // 4. 100% covered target -> gracefully falls back to center with occludedCenter=true, avoidedCount=0.
        val fullModal = higherDialog.copy(bounds = SurfaceDriver.Bounds(0, 0, 1080, 2400))
        val fullCovered = LiveTargetResolver.findSafeTapPoint(card, listOf(card, fullModal), sw, sh)
        assertTrue(fullCovered.occludedCenter)
        assertEquals(0, fullCovered.avoidedCount)
        assertEquals(cardBounds.centerX, fullCovered.pixelX)
        assertEquals(cardBounds.centerY, fullCovered.pixelY)

        // 5. Non-clickable child label inside card must NOT count as occluder.
        val nonClickableTitle = SurfaceDriver.ElementInfo(
            ref = "@e3",
            className = "android.widget.TextView",
            text = "Confirm Order #442",
            bounds = SurfaceDriver.Bounds(440, 610, 640, 690),
            clickable = false,
            windowLayer = 10,
        )
        val unoccluded = LiveTargetResolver.findSafeTapPoint(card, listOf(card, nonClickableTitle), sw, sh)
        assertFalse("Non-clickable same-layer TextView must not count as occluder", unoccluded.occludedCenter)
        assertEquals(cardBounds.centerX, unoccluded.pixelX)
        assertEquals(cardBounds.centerY, unoccluded.pixelY)

        // 6. End-to-end resolveTapRef with unknown cachedNodeWindowLayer (-1) still infers layer and dodges FAB!
        val e2eOccluded = LiveTargetResolver.resolveTapRef(
            ref = "@e1",
            expectedLabel = "Confirm Order #442",
            expectedUid = "u_card_442",
            expectedViewId = "",
            expectedBounds = cardBounds,
            hasCachedNode = true,
            cachedNodeVisible = true,
            cachedNodeBounds = cardBounds,
            cachedNodeLiveText = "Confirm Order #442",
            cachedNodeLiveContentDesc = "",
            cachedNodeWindowLayer = -1,
            liveElements = listOf(card, centerFab),
            screenWidth = sw,
            screenHeight = sh,
        )
        assertTrue(e2eOccluded is LiveTargetResolver.TapRefResolution.Resolved)
        val e2eResolved = e2eOccluded as LiveTargetResolver.TapRefResolution.Resolved
        assertTrue(e2eResolved.usedCachedNode)
        assertTrue(e2eResolved.safeTapPoint.occludedCenter)
        assertTrue(contains(cardBounds, e2eResolved.pixelX, e2eResolved.pixelY))
        assertFalse(contains(centerFabBounds, e2eResolved.pixelX, e2eResolved.pixelY))
    }

    @Test
    fun benchmarkFindSafeTapPointLatencyAndOcclusionAvoidanceHitRate() {
        // Build 20 realistic 60-element screens where the target control's dead-center is covered
        // by varied real-world occluders (center FAB, inner button, sticky bottom bar, modal slice, dual badges).
        data class Scenario(
            val name: String,
            val target: SurfaceDriver.ElementInfo,
            val occluders: List<SurfaceDriver.ElementInfo>,
            val allElements: List<SurfaceDriver.ElementInfo>,
        )

        fun backgroundNoise(count: Int, skipBounds: SurfaceDriver.Bounds): List<SurfaceDriver.ElementInfo> {
            val list = ArrayList<SurfaceDriver.ElementInfo>(count)
            for (i in 0 until count) {
                val row = i / 3
                val col = i % 3
                val l = 24 + col * 348
                val t = 120 + row * 110
                val b = SurfaceDriver.Bounds(l, t, l + 320, (t + 90).coerceAtMost(sh - 20))
                // Keep noise elements non-overlapping with the scenario target so hit-rate reflects true occluders
                val intersectsTarget = b.right > skipBounds.left && b.left < skipBounds.right &&
                    b.bottom > skipBounds.top && b.top < skipBounds.bottom
                val safeBounds = if (intersectsTarget) SurfaceDriver.Bounds(10, 10, 120, 70) else b
                list.add(
                    SurfaceDriver.ElementInfo(
                        ref = "@e${i + 10}",
                        className = if (i % 2 == 0) "android.widget.Button" else "android.widget.TextView",
                        text = "Item #$i",
                        bounds = safeBounds,
                        clickable = i % 2 == 0,
                        windowLayer = 10,
                        stableUid = "u_noise_$i",
                    ),
                )
            }
            return list
        }

        val scenarios = mutableListOf<Scenario>()
        val targetCard = SurfaceDriver.ElementInfo(
            ref = "@e1",
            className = "android.widget.LinearLayout",
            text = "Confirm Order #442",
            bounds = SurfaceDriver.Bounds(40, 500, 1040, 960), // 1000x460, center=(540,730)
            clickable = true,
            windowLayer = 10,
            stableUid = "u_target_main",
        )
        val occluderSpecs = listOf(
            "center_fab_small" to listOf(SurfaceDriver.Bounds(460, 660, 620, 800) to 10),
            "center_fab_wide" to listOf(SurfaceDriver.Bounds(300, 640, 780, 820) to 10),
            "center_pill_tall" to listOf(SurfaceDriver.Bounds(440, 540, 640, 920) to 10),
            "right_half_badge" to listOf(SurfaceDriver.Bounds(500, 520, 1020, 940) to 10),
            "left_half_badge" to listOf(SurfaceDriver.Bounds(60, 520, 580, 940) to 10),
            "top_sheet_65pct" to listOf(SurfaceDriver.Bounds(0, 400, 1080, 800) to 20),
            "bottom_sticky_bar" to listOf(SurfaceDriver.Bounds(0, 680, 1080, 1100) to 20),
            "higher_dialog_center" to listOf(SurfaceDriver.Bounds(220, 600, 860, 860) to 25),
            "dual_center_and_left" to listOf(
                SurfaceDriver.Bounds(420, 650, 660, 810) to 10,
                SurfaceDriver.Bounds(80, 650, 380, 810) to 10,
            ),
            "dual_center_and_top" to listOf(
                SurfaceDriver.Bounds(420, 660, 660, 800) to 10,
                SurfaceDriver.Bounds(100, 510, 980, 650) to 20,
            ),
            "narrow_exposed_bottom" to listOf(SurfaceDriver.Bounds(0, 480, 1080, 890) to 20),
            "narrow_exposed_top" to listOf(SurfaceDriver.Bounds(0, 570, 1080, 1000) to 20),
            "narrow_exposed_left" to listOf(SurfaceDriver.Bounds(200, 480, 1060, 980) to 20),
            "narrow_exposed_right" to listOf(SurfaceDriver.Bounds(20, 480, 880, 980) to 20),
            "cross_center_bar" to listOf(SurfaceDriver.Bounds(60, 670, 1020, 790) to 10),
            "vertical_center_strip" to listOf(SurfaceDriver.Bounds(470, 510, 610, 950) to 10),
            "offset_lower_right_over_center" to listOf(SurfaceDriver.Bounds(480, 680, 1020, 940) to 10),
            "offset_upper_left_over_center" to listOf(SurfaceDriver.Bounds(60, 520, 600, 780) to 10),
            "large_higher_popup_80pct" to listOf(SurfaceDriver.Bounds(120, 540, 1040, 960) to 30),
            "triple_badges_around_center" to listOf(
                SurfaceDriver.Bounds(450, 670, 630, 790) to 10,
                SurfaceDriver.Bounds(650, 670, 830, 790) to 10,
                SurfaceDriver.Bounds(250, 670, 430, 790) to 10,
            ),
        )

        for ((name, rects) in occluderSpecs) {
            val occs = rects.mapIndexed { idx, (b, layer) ->
                SurfaceDriver.ElementInfo(
                    ref = "@e${idx + 2}",
                    className = "android.widget.Button",
                    text = "Occluder $idx",
                    bounds = b,
                    clickable = true,
                    windowLayer = layer,
                    stableUid = "u_occ_${name}_$idx",
                )
            }
            val noise = backgroundNoise(60 - 1 - occs.size, targetCard.bounds)
            scenarios.add(Scenario(name, targetCard, occs, listOf(targetCard) + occs + noise))
        }

        // Warmup JVM JIT
        repeat(50) {
            for (sc in scenarios) {
                LiveTargetResolver.findSafeTapPoint(sc.target, sc.allElements, sw, sh)
            }
        }

        // Measure latency & avoidance hit rate over 500 calls (25 passes x 20 60-element screens)
        val latenciesNs = LongArray(scenarios.size * 25)
        var avoidedHits = 0
        var totalMeasured = 0
        var idx = 0
        repeat(25) {
            for (sc in scenarios) {
                val t0 = System.nanoTime()
                val pt = LiveTargetResolver.findSafeTapPoint(sc.target, sc.allElements, sw, sh)
                val dt = System.nanoTime() - t0
                latenciesNs[idx++] = dt
                totalMeasured++
                val insideTarget = contains(sc.target.bounds, pt.pixelX, pt.pixelY)
                val hitAnyOccluder = sc.occluders.any { contains(it.bounds, pt.pixelX, pt.pixelY) }
                if (insideTarget && !hitAnyOccluder) {
                    avoidedHits++
                }
            }
        }

        latenciesNs.sort()
        val medianUs = latenciesNs[latenciesNs.size / 2] / 1_000.0
        val p95Us = latenciesNs[(latenciesNs.size * 95) / 100] / 1_000.0
        val maxUs = latenciesNs.last() / 1_000.0
        val hitRatePct = (avoidedHits * 100.0) / totalMeasured

        println(
            "TOUCH_ACCURACY_BENCHMARK screens=${scenarios.size} elements_per_screen=60 calls=$totalMeasured " +
                "avoidance_hits=$avoidedHits/$totalMeasured (${String.format(java.util.Locale.ROOT, "%.1f", hitRatePct)}%) " +
                "median_us=${String.format(java.util.Locale.ROOT, "%.2f", medianUs)} " +
                "p95_us=${String.format(java.util.Locale.ROOT, "%.2f", p95Us)} " +
                "max_us=${String.format(java.util.Locale.ROOT, "%.2f", maxUs)}",
        )

        assertEquals("Expected 100% occlusion avoidance hit rate across all 20 scenarios", totalMeasured, avoidedHits)
        assertTrue("Expected findSafeTapPoint p95 latency < 2000us, got ${p95Us}us", p95Us < 2_000.0)
    }

    @Test
    fun phoneCliTapRefReturnsNonZeroExitCodeWhenRefVanishes() {
        val state = SurfaceDriver.SurfaceState(
            packageName = "com.example.shop",
            activityName = "MainActivity",
            appLabel = "Shop",
            displayId = 0,
            width = 1080,
            height = 2400,
            imeVisible = false,
        )
        val fakeDriver = object : SurfaceDriver {
            override fun getState() = state
            override fun snapshot(includeAll: Boolean) = SurfaceDriver.Snapshot(state, emptyList(), 1.0, 0)
            override fun screenshot(maxWidth: Int, quality: Int) = SurfaceDriver.ScreenshotData("image/jpeg", "", 0, 0)
            override fun tapRef(ref: String, longPress: Boolean) =
                "Error: ref $ref \"Row #1\" is no longer on screen (run phone snap)"
            override fun tapPoint(x: Int, y: Int, longPress: Boolean) = "Tapped"
            override fun typeInto(ref: String, text: String, clear: Boolean, submit: Boolean) = "Typed"
            override fun swipe(direction: String, distanceRatio: Float, durationMs: Long) = "Swiped"
            override fun swipeCoords(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = "Swiped"
            override fun pressKey(key: String) = "Pressed"
            override fun openApp(nameOrPackage: String) = "Opened"
            override fun openUrl(url: String) = "Opened"
            override fun listApps(query: String?) = emptyList<SurfaceDriver.AppInfo>()
            override fun waitFor(ms: Long?, text: String?, packageName: String?) = "Waited"
            override fun queryData(source: String, args: List<String>) = SurfaceDriver.DataQueryResult("")
        }
        val tapRes = PhoneCli.dispatchPhone(fakeDriver, listOf("tap", "@e5"))
        assertEquals(1, tapRes.exitCode)
        assertTrue(tapRes.stdout.contains("is no longer on screen"))

        val clickRes = PhoneCli.dispatchPhone(fakeDriver, listOf("click", "@e5"))
        assertEquals(1, clickRes.exitCode)
    }
}
