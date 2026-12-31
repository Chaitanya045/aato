package page.sharath.aato.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt

class PhoneZoomAndAutoVisionTest {

    private fun state(
        pkg: String = "com.example.app",
        width: Int = 1080,
        height: Int = 2400,
    ) = SurfaceDriver.SurfaceState(
        packageName = pkg,
        activityName = ".MainActivity",
        appLabel = "Example",
        displayId = 0,
        width = width,
        height = height,
        imeVisible = false,
    )

    private fun elem(
        ref: String,
        className: String,
        text: String = "",
        desc: String = "",
        hint: String = "",
        bounds: SurfaceDriver.Bounds = SurfaceDriver.Bounds(0, 0, 100, 100),
        clickable: Boolean = false,
        editable: Boolean = false,
        scrollable: Boolean = false,
        checkable: Boolean = false,
    ) = SurfaceDriver.ElementInfo(
        ref = ref,
        className = className,
        text = text,
        contentDesc = desc,
        hint = hint,
        bounds = bounds,
        clickable = clickable,
        editable = editable,
        scrollable = scrollable,
        checkable = checkable,
    )

    @Test
    fun computeZoomRegionClampsSwapsAndExpandsMinSpanCleanly() {
        // Normal region on 1080x2400
        val normal = AutoVisionHeuristics.computeZoomRegion(500, 600, 1000, 1000, 1080, 2400)
        assertEquals(500, normal.x1)
        assertEquals(600, normal.y1)
        assertEquals(1000, normal.x2)
        assertEquals(1000, normal.y2)
        assertEquals(540, normal.pxLeft)
        assertEquals(1440, normal.pxTop)
        assertEquals(1080, normal.pxRight)
        assertEquals(2400, normal.pxBottom)

        // Clamping negative and >1000 coordinates
        val clamped = AutoVisionHeuristics.computeZoomRegion(-150, -40, 1300, 1500, 1080, 2400)
        assertEquals(0, clamped.x1)
        assertEquals(0, clamped.y1)
        assertEquals(1000, clamped.x2)
        assertEquals(1000, clamped.y2)
        assertEquals(0, clamped.pxLeft)
        assertEquals(0, clamped.pxTop)
        assertEquals(1080, clamped.pxRight)
        assertEquals(2400, clamped.pxBottom)

        // Swapping inverted coordinates
        val swapped = AutoVisionHeuristics.computeZoomRegion(900, 850, 400, 200, 1080, 2400)
        assertEquals(400, swapped.x1)
        assertEquals(200, swapped.y1)
        assertEquals(900, swapped.x2)
        assertEquals(850, swapped.y2)

        // Degenerate 0-span point expands cleanly around center to >= 60 norm units
        val point = AutoVisionHeuristics.computeZoomRegion(500, 500, 500, 500, 1080, 2400)
        assertTrue(point.x2 - point.x1 >= 60)
        assertTrue(point.y2 - point.y1 >= 60)
        assertEquals(500, (point.x1 + point.x2) / 2)
        assertEquals(500, (point.y1 + point.y2) / 2)

        // Tiny crop near top-left edge stays within 0..1000 with >= 60 span
        val topLeft = AutoVisionHeuristics.computeZoomRegion(2, 5, 12, 15, 1080, 2400)
        assertEquals(0, topLeft.x1)
        assertEquals(0, topLeft.y1)
        assertTrue(topLeft.x2 >= 60)
        assertTrue(topLeft.y2 >= 60)

        // Tiny crop near bottom-right edge shifts inward cleanly within 0..1000
        val bottomRight = AutoVisionHeuristics.computeZoomRegion(992, 988, 1000, 996, 1080, 2400)
        assertEquals(1000, bottomRight.x2)
        assertEquals(1000, bottomRight.y2)
        assertTrue(bottomRight.x2 - bottomRight.x1 >= 60)
        assertTrue(bottomRight.y2 - bottomRight.y1 >= 60)
        assertTrue(bottomRight.x1 >= 0 && bottomRight.y1 >= 0)
    }

    @Test
    fun computeZoomRegionPixelRoundTripAccuracyAcrossStandardResolutions() {
        val resolutions = listOf(
            1080 to 2400,
            1440 to 3120,
            720 to 1600,
        )
        val regions = listOf(
            listOf(0, 0, 1000, 1000),
            listOf(500, 600, 1000, 1000),
            listOf(625, 735, 975, 915),
            listOf(123, 234, 456, 789),
            listOf(840, 860, 980, 960),
        )

        for ((w, h) in resolutions) {
            for (box in regions) {
                val r = AutoVisionHeuristics.computeZoomRegion(box[0], box[1], box[2], box[3], w, h)
                assertTrue("pxLeft < pxRight for ${w}x${h}", r.pxLeft < r.pxRight)
                assertTrue("pxTop < pxBottom for ${w}x${h}", r.pxTop < r.pxBottom)
                assertTrue("pxRight <= origWidth", r.pxRight <= w)
                assertTrue("pxBottom <= origHeight", r.pxBottom <= h)

                val expectedLeft = r.x1 * w / 1000.0
                val expectedTop = r.y1 * h / 1000.0
                val expectedRight = r.x2 * w / 1000.0
                val expectedBottom = r.y2 * h / 1000.0

                assertTrue("pxLeft error <= 1px on ${w}x${h}", abs(r.pxLeft - expectedLeft) <= 1.0)
                assertTrue("pxTop error <= 1px on ${w}x${h}", abs(r.pxTop - expectedTop) <= 1.0)
                assertTrue("pxRight error <= 1px on ${w}x${h}", abs(r.pxRight - expectedRight) <= 1.0)
                assertTrue("pxBottom error <= 1px on ${w}x${h}", abs(r.pxBottom - expectedBottom) <= 1.0)

                // Verify global 0..1000 coordinate mapped to crop-local pixel and back to global pixel has <= 1px error
                val cropW = (r.pxRight - r.pxLeft).coerceAtLeast(1)
                val cropH = (r.pxBottom - r.pxTop).coerceAtLeast(1)
                for (step in 0..4) {
                    val gx = r.x1 + ((r.x2 - r.x1) * step) / 4
                    val gy = r.y1 + ((r.y2 - r.y1) * step) / 4
                    val expectedPxX = (gx / 1000.0) * w
                    val expectedPxY = (gy / 1000.0) * h
                    val localFracX = ((expectedPxX - r.pxLeft) / cropW.toDouble()).coerceIn(0.0, 1.0)
                    val localFracY = ((expectedPxY - r.pxTop) / cropH.toDouble()).coerceIn(0.0, 1.0)
                    val reconstructedPxX = r.pxLeft + localFracX * cropW
                    val reconstructedPxY = r.pxTop + localFracY * cropH
                    assertTrue(
                        "X round-trip <= 1px on ${w}x${h} (got ${abs(reconstructedPxX - expectedPxX)})",
                        abs(reconstructedPxX - expectedPxX) <= 1.0,
                    )
                    assertTrue(
                        "Y round-trip <= 1px on ${w}x${h} (got ${abs(reconstructedPxY - expectedPxY)})",
                        abs(reconstructedPxY - expectedPxY) <= 1.0,
                    )
                    val roundTripNormX = (reconstructedPxX * 1000.0 / w).roundToInt()
                    val roundTripNormY = (reconstructedPxY * 1000.0 / h).roundToInt()
                    assertTrue("Norm X error <= 1 on ${w}x${h}", abs(roundTripNormX - gx) <= 1)
                    assertTrue("Norm Y error <= 1 on ${w}x${h}", abs(roundTripNormY - gy) <= 1)
                }
            }
        }
    }

    @Test
    fun assessSnapshotVisionNeedDetectsSparseVisualScreens() {
        val st = state()

        // 1. Empty canvas / zero elements
        val emptySnap = SurfaceDriver.Snapshot(st, emptyList(), 5.0, 0)
        val emptyRes = AutoVisionHeuristics.assessSnapshotVisionNeed(emptySnap)
        assertTrue("Empty screen must recommend vision", emptyRes.recommendVision)
        assertTrue(emptyRes.reason.isNotBlank())

        // 2. Canvas with only a top status banner (micro_canvas_targets / canvas_vision pattern)
        val bannerOnlySnap = SurfaceDriver.Snapshot(
            st,
            listOf(
                elem("@e1", "android.widget.TextView", text = "[micro_canvas_targets] READY", bounds = SurfaceDriver.Bounds(0, 0, 1080, 180)),
            ),
            6.0,
            2,
        )
        val bannerRes = AutoVisionHeuristics.assessSnapshotVisionNeed(bannerOnlySnap)
        assertTrue("Canvas screen with only header banner must recommend vision", bannerRes.recommendVision)

        // 3. Sparse WebView occupying main viewport with only 1 Back button
        val sparseWebView = SurfaceDriver.Snapshot(
            st,
            listOf(
                elem("@e1", "android.widget.ImageButton", desc = "Back", bounds = SurfaceDriver.Bounds(0, 80, 120, 200), clickable = true),
                elem("@e2", "android.webkit.WebView", bounds = SurfaceDriver.Bounds(0, 200, 1080, 2300), scrollable = true),
            ),
            12.0,
            4,
        )
        val webRes = AutoVisionHeuristics.assessSnapshotVisionNeed(sparseWebView)
        assertTrue("Sparse large WebView must recommend vision", webRes.recommendVision)
        assertTrue(webRes.reason.contains("WebView", ignoreCase = true))

        // 4. Sparse FlutterView
        val sparseFlutter = SurfaceDriver.Snapshot(
            st,
            listOf(
                elem("@e1", "io.flutter.embedding.android.FlutterView", bounds = SurfaceDriver.Bounds(0, 100, 1080, 2350)),
            ),
            8.0,
            2,
        )
        val flutterRes = AutoVisionHeuristics.assessSnapshotVisionNeed(sparseFlutter)
        assertTrue("Sparse FlutterView must recommend vision", flutterRes.recommendVision)

        // 5. Sparse SurfaceView / Canvas
        val sparseSurface = SurfaceDriver.Snapshot(
            st,
            listOf(
                elem("@e1", "android.view.SurfaceView", bounds = SurfaceDriver.Bounds(0, 120, 1080, 2200)),
            ),
            7.0,
            2,
        )
        assertTrue(AutoVisionHeuristics.assessSnapshotVisionNeed(sparseSurface).recommendVision)

        // 6. Icon-only toolbar (unlabeled clickable controls dominating screen)
        val iconOnly = SurfaceDriver.Snapshot(
            st,
            listOf(
                elem("@e1", "android.widget.ImageButton", bounds = SurfaceDriver.Bounds(20, 2100, 180, 2260), clickable = true),
                elem("@e2", "android.widget.ImageButton", bounds = SurfaceDriver.Bounds(220, 2100, 380, 2260), clickable = true),
                elem("@e3", "android.widget.ImageButton", bounds = SurfaceDriver.Bounds(420, 2100, 580, 2260), clickable = true),
                elem("@e4", "android.widget.ImageButton", bounds = SurfaceDriver.Bounds(620, 2100, 780, 2260), clickable = true),
            ),
            9.0,
            8,
        )
        val iconRes = AutoVisionHeuristics.assessSnapshotVisionNeed(iconOnly)
        assertTrue("Icon-only unlabeled toolbar must recommend vision", iconRes.recommendVision)
    }

    @Test
    fun assessSnapshotVisionNeedHasZeroFalsePositivesOnNativeAndBlockedScreens() {
        val st = state(pkg = "com.android.settings")

        // 1. Policy-blocked screen must NEVER recommend vision
        val blocked = SurfaceDriver.Snapshot(
            st,
            emptyList(),
            1.0,
            0,
            blockedByPolicy = true,
            policyNotice = "Banking app blocked",
        )
        assertFalse(
            "Policy-blocked snapshot must not recommend vision",
            AutoVisionHeuristics.assessSnapshotVisionNeed(blocked).recommendVision,
        )

        // 2. Rich native Android Settings screen
        val settingsSnap = SurfaceDriver.Snapshot(
            st,
            listOf(
                elem("@e1", "android.widget.ImageButton", bounds = SurfaceDriver.Bounds(0, 80, 120, 200), clickable = true),
                elem("@e2", "android.widget.TextView", text = "Network & internet", bounds = SurfaceDriver.Bounds(0, 220, 1080, 380), clickable = true),
                elem("@e3", "android.widget.TextView", text = "Connected devices", bounds = SurfaceDriver.Bounds(0, 390, 1080, 550), clickable = true),
                elem("@e4", "android.widget.TextView", text = "Apps", bounds = SurfaceDriver.Bounds(0, 560, 1080, 720), clickable = true),
                elem("@e5", "android.widget.TextView", text = "Notifications", bounds = SurfaceDriver.Bounds(0, 730, 1080, 890), clickable = true),
                elem("@e6", "android.widget.TextView", text = "Battery", bounds = SurfaceDriver.Bounds(0, 900, 1080, 1060), clickable = true),
            ),
            12.0,
            30,
        )
        assertFalse(
            "Native Settings must not trigger vision hint",
            AutoVisionHeuristics.assessSnapshotVisionNeed(settingsSnap).recommendVision,
        )

        // 3. Rich native form screen (EditText with hint + Submit button)
        val formSnap = SurfaceDriver.Snapshot(
            st,
            listOf(
                elem("@e1", "android.widget.EditText", hint = "Search restaurants", bounds = SurfaceDriver.Bounds(40, 200, 1040, 340), clickable = true, editable = true),
                elem("@e2", "android.widget.Button", text = "Search", bounds = SurfaceDriver.Bounds(40, 380, 1040, 500), clickable = true),
            ),
            8.0,
            6,
        )
        assertFalse(
            "Native form screen must not trigger vision hint",
            AutoVisionHeuristics.assessSnapshotVisionNeed(formSnap).recommendVision,
        )

        // 4. Hydrated WebView with plenty of labeled controls must NOT trigger vision hint
        val hydratedWebView = SurfaceDriver.Snapshot(
            st,
            listOf(
                elem("@e1", "android.webkit.WebView", bounds = SurfaceDriver.Bounds(0, 180, 1080, 2300), scrollable = true),
                elem("@e2", "android.widget.EditText", hint = "Filter transactions", bounds = SurfaceDriver.Bounds(40, 220, 1040, 340), editable = true),
                elem("@e3", "android.widget.Button", text = "Export CSV", bounds = SurfaceDriver.Bounds(40, 360, 1040, 480), clickable = true),
                elem("@e4", "android.view.View", text = "Web Transaction #1", bounds = SurfaceDriver.Bounds(40, 500, 1040, 620), clickable = true),
            ),
            14.0,
            24,
        )
        assertFalse(
            "Hydrated WebView with labeled controls must not trigger vision hint",
            AutoVisionHeuristics.assessSnapshotVisionNeed(hydratedWebView).recommendVision,
        )
    }

    @Test
    fun phoneCliZoomValidatesArgsFiltersLegendAndFormatsGlobalCaption() {
        val zoomCalls = mutableListOf<String>()
        var currentSnapshot = SurfaceDriver.Snapshot(
            state = state(width = 1080, height = 2400),
            elements = listOf(
                elem("@e1", "android.widget.Button", text = "Top Left Menu", bounds = SurfaceDriver.Bounds(20, 100, 240, 240), clickable = true),
                elem("@e2", "android.widget.Button", text = "Confirm Pay", bounds = SurfaceDriver.Bounds(600, 1600, 1000, 1800), clickable = true),
                elem("@e3", "android.widget.CheckBox", text = "Save Card", bounds = SurfaceDriver.Bounds(560, 1900, 960, 2040), checkable = true),
            ),
            elapsedMs = 10.0,
            rawNodeCount = 10,
        )
        var nextZoomShot = SurfaceDriver.ScreenshotData(
            mimeType = "image/jpeg",
            base64 = "ZOOM_B64",
            width = 582,
            height = 988,
            savedPath = "/memory/scratch/shot-12345.jpg",
        )

        val driver = object : SurfaceDriver {
            override fun getState() = currentSnapshot.state
            override fun snapshot(includeAll: Boolean) = currentSnapshot
            override fun screenshot(maxWidth: Int, quality: Int) =
                SurfaceDriver.ScreenshotData("image/jpeg", "FULL_B64", 540, 1200)
            override fun zoomScreenshot(x1: Int, y1: Int, x2: Int, y2: Int, maxWidth: Int, quality: Int): SurfaceDriver.ScreenshotData {
                zoomCalls.add("$x1,$y1,$x2,$y2:$maxWidth:$quality")
                return nextZoomShot
            }
            override fun tapRef(ref: String, longPress: Boolean) = "Tapped $ref"
            override fun tapPoint(x: Int, y: Int, longPress: Boolean) = "Tapped ($x,$y)"
            override fun typeInto(ref: String, text: String, clear: Boolean, submit: Boolean) = "Typed"
            override fun swipe(direction: String, distanceRatio: Float, durationMs: Long) = "Swiped"
            override fun swipeCoords(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = "Swiped"
            override fun pressKey(key: String) = "Key"
            override fun openApp(nameOrPackage: String) = "Opened"
            override fun openUrl(url: String) = "Opened"
            override fun listApps(query: String?) = emptyList<SurfaceDriver.AppInfo>()
            override fun waitFor(ms: Long?, text: String?, packageName: String?) = "Waited"
            override fun queryData(source: String, args: List<String>) = SurfaceDriver.DataQueryResult("")
        }

        // Invalid argument counts & non-numeric coords fail cleanly
        val badMissing = PhoneCli.dispatchPhone(driver, listOf("zoom", "500", "600"))
        assertEquals(1, badMissing.exitCode)
        assertNull(badMissing.screenshot)
        assertTrue(badMissing.stderr.contains("Usage: phone zoom"))

        val badAlpha = PhoneCli.dispatchPhone(driver, listOf("zoom", "a", "b", "c", "d"))
        assertEquals(1, badAlpha.exitCode)
        assertNull(badAlpha.screenshot)

        // Valid zoom call returns image, exact 0..1000 caption, and ONLY elements inside zoomed region
        val ok = PhoneCli.dispatchPhone(driver, listOf("zoom", "500", "600", "1000", "1000", "--width", "800", "--quality", "88"))
        assertEquals(0, ok.exitCode)
        assertNotNull(ok.screenshot)
        assertEquals("ZOOM_B64", ok.screenshot!!.base64)
        assertTrue(zoomCalls.contains("500,600,1000,1000:800:88"))
        assertTrue(
            "Expected exact 0..1000 caption, got:\n${ok.stdout}",
            ok.stdout.contains("Zoomed region (500,600)..(1000,1000) in full-screen 0..1000 coordinates"),
        )
        assertTrue("Expected @e2 inside zoomed region", ok.stdout.contains("@e2") && ok.stdout.contains("Confirm Pay"))
        assertTrue("Expected @e3 inside zoomed region", ok.stdout.contains("@e3") && ok.stdout.contains("Save Card"))
        assertFalse("Must exclude @e1 outside zoomed region", ok.stdout.contains("Top Left Menu"))

        // Inverted & out-of-range coords get clamped & swapped before invoking driver and in caption
        val inverted = PhoneCli.dispatchPhone(driver, listOf("zoom", "1200", "950", "600", "650"))
        assertEquals(0, inverted.exitCode)
        assertTrue(zoomCalls.contains("600,650,1000,950:720:82"))
        assertTrue(inverted.stdout.contains("Zoomed region (600,650)..(1000,950) in full-screen 0..1000 coordinates"))

        // FLAG_SECURE zoom returns notice with null screenshot
        nextZoomShot = SurfaceDriver.ScreenshotData(
            mimeType = "image/jpeg",
            base64 = "",
            width = 0,
            height = 0,
            isFlagSecureBlack = true,
            notice = "Protected banking screen",
        )
        val secure = PhoneCli.dispatchPhone(driver, listOf("zoom", "500", "600", "1000", "1000"))
        assertEquals(0, secure.exitCode)
        assertNull(secure.screenshot)
        assertTrue(secure.stdout.startsWith("[FLAG_SECURE]"))

        // Vision hint on phone snap & --snap: NOT shown on rich native screen
        val richSnap = PhoneCli.dispatchPhone(driver, listOf("snap"))
        assertEquals(0, richSnap.exitCode)
        assertFalse("Rich native snap must not emit Vision hint", richSnap.stdout.contains("[Vision hint:"))

        // Vision hint IS shown on sparse empty canvas for both `phone snap` and `phone tap ... --snap`
        currentSnapshot = SurfaceDriver.Snapshot(
            state = state(pkg = "page.sharath.aato.harness"),
            elements = emptyList(),
            elapsedMs = 4.0,
            rawNodeCount = 0,
        )
        val sparseSnap = PhoneCli.dispatchPhone(driver, listOf("snap"))
        assertEquals(0, sparseSnap.exitCode)
        assertTrue(
            "Expected Vision hint on sparse phone snap, got:\n${sparseSnap.stdout}",
            sparseSnap.stdout.contains("[Vision hint:") && sparseSnap.stdout.contains("phone screenshot or phone zoom x1 y1 x2 y2]"),
        )

        val sparseTapSnap = PhoneCli.dispatchPhone(driver, listOf("tap", "500", "500", "--snap"))
        assertEquals(0, sparseTapSnap.exitCode)
        assertTrue(
            "Expected Vision hint on sparse --snap output, got:\n${sparseTapSnap.stdout}",
            sparseTapSnap.stdout.contains("[Vision hint:") && sparseTapSnap.stdout.contains("phone screenshot or phone zoom x1 y1 x2 y2]"),
        )
    }

    @Test
    fun surfaceDriverDefaultZoomScreenshotReturnsUnsupportedFallback() {
        val minimalDriver = object : SurfaceDriver {
            override fun getState() = state()
            override fun snapshot(includeAll: Boolean) = SurfaceDriver.Snapshot(state(), emptyList(), 1.0, 0)
            override fun screenshot(maxWidth: Int, quality: Int) = SurfaceDriver.ScreenshotData("image/jpeg", "", 0, 0)
            override fun tapRef(ref: String, longPress: Boolean) = ""
            override fun tapPoint(x: Int, y: Int, longPress: Boolean) = ""
            override fun typeInto(ref: String, text: String, clear: Boolean, submit: Boolean) = ""
            override fun swipe(direction: String, distanceRatio: Float, durationMs: Long) = ""
            override fun swipeCoords(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = ""
            override fun pressKey(key: String) = ""
            override fun openApp(nameOrPackage: String) = ""
            override fun openUrl(url: String) = ""
            override fun listApps(query: String?) = emptyList<SurfaceDriver.AppInfo>()
            override fun waitFor(ms: Long?, text: String?, packageName: String?) = ""
            override fun queryData(source: String, args: List<String>) = SurfaceDriver.DataQueryResult("")
        }
        val res = PhoneCli.dispatchPhone(minimalDriver, listOf("zoom", "500", "600", "1000", "1000"))
        assertEquals(1, res.exitCode)
        assertNull(res.screenshot)
        assertTrue(res.stderr.contains("Unsupported", ignoreCase = true))
    }
}
