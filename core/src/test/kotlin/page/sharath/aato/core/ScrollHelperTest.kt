package page.sharath.aato.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollHelperTest {

    @Test
    fun foregroundModalSheetBeatsLargerBackgroundList() {
        val bgList = ScrollHelper.ScrollCandidate(
            id = 1L,
            windowLayer = 1,
            windowFocused = false,
            windowActive = false,
            windowKind = ScreenTreePruner.WindowKind.APPLICATION,
            className = "android.widget.ScrollView",
            bounds = SurfaceDriver.Bounds(0, 120, 1080, 2360),
            canScrollForward = true,
        )
        val modalSheet = ScrollHelper.ScrollCandidate(
            id = 2L,
            windowLayer = 2,
            windowFocused = true,
            windowActive = true,
            windowKind = ScreenTreePruner.WindowKind.APPLICATION,
            className = "android.widget.ScrollView",
            bounds = SurfaceDriver.Bounds(40, 1500, 1040, 2320),
            canScrollForward = true,
        )

        val picked = ScrollHelper.selectBestContainer(
            candidates = listOf(bgList, modalSheet),
            horizontal = false,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertNotNull(picked)
        assertEquals(2L, picked!!.candidate.id)
    }

    @Test
    fun bottomSheetScrollViewIsNotMisclassifiedAsHorizontal() {
        val axis = ScrollHelper.inferAxes(
            className = "android.widget.ScrollView",
            bounds = SurfaceDriver.Bounds(0, 1560, 1080, 2240), // 1080x680 wide/short bottom sheet
            screenHeight = 2400,
        )
        assertEquals(ScrollHelper.ScrollAxis.VERTICAL, axis)
    }

    @Test
    fun horizontalScrollViewAndExplicitActionsClassifyHorizontal() {
        val h1 = ScrollHelper.inferAxes(
            className = "android.widget.HorizontalScrollView",
            bounds = SurfaceDriver.Bounds(0, 400, 1080, 620),
            screenHeight = 2400,
        )
        val h2 = ScrollHelper.inferAxes(
            className = "androidx.recyclerview.widget.RecyclerView",
            bounds = SurfaceDriver.Bounds(0, 400, 1080, 900),
            screenHeight = 2400,
            canScrollRight = true,
        )
        assertEquals(ScrollHelper.ScrollAxis.HORIZONTAL, h1)
        assertEquals(ScrollHelper.ScrollAxis.HORIZONTAL, h2)
    }

    @Test
    fun bottomSheetSwipeGetsFullTravelInsteadOfClampingAt82Percent() {
        val bottomSheet = SurfaceDriver.Bounds(0, 1500, 1080, 2280)
        val quad = ScrollHelper.computeSwipeQuad(
            box = bottomSheet,
            direction = ScrollHelper.SwipeDirection.UP,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertTrue("Expected bottom-sheet swipe start below 82% screen (1968), got ${quad.y1}", quad.y1 > 2050f)
        assertTrue("Expected swipe travel >= 450px inside 780px sheet, got ${quad.y1 - quad.y2}", quad.y1 - quad.y2 >= 450f)
        assertTrue("Swipe must stay inside container vertical bounds", quad.y2 >= bottomSheet.top && quad.y1 <= bottomSheet.bottom)
    }

    @Test
    fun fingerprintDetectsHorizontalMovementWhenTopIsUnchanged() {
        val before = ScrollHelper.buildFingerprint(
            listOf(
                ScrollHelper.FingerprintItem("Overview", left = 40, top = 780),
                ScrollHelper.FingerprintItem("Reviews", left = 420, top = 780),
                ScrollHelper.FingerprintItem("Photos", left = 800, top = 780),
            ),
        )
        val after = ScrollHelper.buildFingerprint(
            listOf(
                ScrollHelper.FingerprintItem("Overview", left = -240, top = 780),
                ScrollHelper.FingerprintItem("Reviews", left = 140, top = 780),
                ScrollHelper.FingerprintItem("Photos", left = 520, top = 780),
            ),
        )
        assertNotEquals(before, after)
        assertTrue(ScrollHelper.didScrollMove(before, after))
    }

    @Test
    fun scrollAndSwipeDirectionMappingMatchesSemantics() {
        assertEquals(ScrollHelper.SwipeDirection.UP, ScrollHelper.SwipeDirection.fromScrollArg("down"))
        assertEquals(ScrollHelper.SwipeDirection.DOWN, ScrollHelper.SwipeDirection.fromScrollArg("up"))
        assertEquals(ScrollHelper.SwipeDirection.LEFT, ScrollHelper.SwipeDirection.fromScrollArg("right"))
        assertEquals(ScrollHelper.SwipeDirection.RIGHT, ScrollHelper.SwipeDirection.fromScrollArg("left"))
        assertEquals(ScrollHelper.SwipeDirection.LEFT, ScrollHelper.SwipeDirection.fromSwipeArg("left"))
        assertFalse(ScrollHelper.didScrollMove("a@1,2;", "a@1,2;"))
    }

    @Test
    fun compactLineFormatsScrollAxesAndNormalizedDimensions() {
        val carousel = SurfaceDriver.ElementInfo(
            ref = "@e9",
            className = "android.widget.HorizontalScrollView",
            text = "",
            contentDesc = "Quick Actions Row",
            bounds = SurfaceDriver.Bounds(40, 900, 1040, 1140),
            scrollable = true,
            scrollAxes = "h",
        )
        val line = carousel.toCompactLine(screenWidth = 1080, screenHeight = 2400)
        assertTrue("Expected Sh flag in $line", line.contains("[HorizontalScrollView:Sh]"))
        assertTrue("Expected normalized [WxH] in $line", line.contains("[925x100]"))
    }
}
