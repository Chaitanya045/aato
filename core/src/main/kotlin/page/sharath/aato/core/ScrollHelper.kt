package page.sharath.aato.core

import java.util.Locale

/**
 * Pure-JVM scroll target selection, axis inference, gesture geometry, and container-scoped
 * movement fingerprinting shared by Android's Accessibility driver and unit tests.
 */
object ScrollHelper {
    const val DEFAULT_FINGERPRINT_LIMIT = 64
    private const val MIN_CONTAINER_SIDE_PX = 80
    private const val COORD_BUCKET_PX = 16

    enum class ScrollAxis {
        VERTICAL,
        HORIZONTAL,
        BOTH,
    }

    enum class SwipeDirection(val wireName: String, val isHorizontal: Boolean) {
        UP("up", false),
        DOWN("down", false),
        LEFT("left", true),
        RIGHT("right", true),
        ;

        companion object {
            fun fromSwipeArg(raw: String): SwipeDirection? = when (raw.trim().lowercase(Locale.ROOT)) {
                "up", "down_scroll" -> UP
                "down", "up_scroll" -> DOWN
                "left" -> LEFT
                "right" -> RIGHT
                else -> null
            }

            /**
             * `phone scroll down` (reveal content below) maps to dragging finger UP.
             * `phone scroll right` (reveal content to the right) maps to dragging finger LEFT.
             */
            fun fromScrollArg(raw: String): SwipeDirection? = when (raw.trim().lowercase(Locale.ROOT)) {
                "down" -> UP
                "up" -> DOWN
                "right" -> LEFT
                "left" -> RIGHT
                else -> null
            }
        }
    }

    data class ScrollCandidate(
        val id: Long,
        val windowLayer: Int,
        val windowFocused: Boolean,
        val windowActive: Boolean,
        val windowKind: ScreenTreePruner.WindowKind,
        val className: String,
        val bounds: SurfaceDriver.Bounds,
        val isScrollable: Boolean = true,
        val canScrollForward: Boolean = false,
        val canScrollBackward: Boolean = false,
        val canScrollUp: Boolean = false,
        val canScrollDown: Boolean = false,
        val canScrollLeft: Boolean = false,
        val canScrollRight: Boolean = false,
    )

    data class SelectedContainer(
        val candidate: ScrollCandidate,
        val clippedBounds: SurfaceDriver.Bounds,
        val axis: ScrollAxis,
    )

    data class SwipeQuad(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
    )

    data class FingerprintItem(
        val label: String,
        val left: Int,
        val top: Int,
    )

    fun inferAxes(
        className: String,
        bounds: SurfaceDriver.Bounds,
        screenHeight: Int,
        canScrollUp: Boolean = false,
        canScrollDown: Boolean = false,
        canScrollLeft: Boolean = false,
        canScrollRight: Boolean = false,
    ): ScrollAxis {
        val explicitH = canScrollLeft || canScrollRight
        val explicitV = canScrollUp || canScrollDown
        if (explicitH && explicitV) return ScrollAxis.BOTH
        if (explicitH) return ScrollAxis.HORIZONTAL
        if (explicitV) return ScrollAxis.VERTICAL

        val cls = className.lowercase(Locale.ROOT)
        if (cls.contains("horizontalscrollview") || cls.contains("viewpager")) {
            return ScrollAxis.HORIZONTAL
        }
        if (cls.contains("webview")) {
            return ScrollAxis.BOTH
        }
        if (cls.contains("nestedscrollview") ||
            cls.contains("listview") ||
            cls.contains("gridview") ||
            (cls.contains("scrollview") && !cls.contains("horizontal"))
        ) {
            return ScrollAxis.VERTICAL
        }

        val sh = screenHeight.coerceAtLeast(1)
        return if (bounds.width > bounds.height * 1.4f && bounds.height < sh * 0.45f) {
            ScrollAxis.HORIZONTAL
        } else {
            ScrollAxis.VERTICAL
        }
    }

    fun axisFlagSuffix(axis: ScrollAxis): String = when (axis) {
        ScrollAxis.VERTICAL -> "v"
        ScrollAxis.HORIZONTAL -> "h"
        ScrollAxis.BOTH -> "vh"
    }

    fun axisMatches(axis: ScrollAxis, horizontal: Boolean): Boolean = when (axis) {
        ScrollAxis.BOTH -> true
        ScrollAxis.HORIZONTAL -> horizontal
        ScrollAxis.VERTICAL -> !horizontal
    }

    fun clipBoundsToScreen(bounds: SurfaceDriver.Bounds, screenWidth: Int, screenHeight: Int): SurfaceDriver.Bounds? {
        val sw = screenWidth.coerceAtLeast(1)
        val sh = screenHeight.coerceAtLeast(1)
        val l = bounds.left.coerceIn(0, sw)
        val t = bounds.top.coerceIn(0, sh)
        val r = bounds.right.coerceIn(0, sw)
        val b = bounds.bottom.coerceIn(0, sh)
        if (r <= l || b <= t) return null
        return SurfaceDriver.Bounds(l, t, r, b)
    }

    /**
     * Picks the best scrollable container for [horizontal] scrolling.
     * Ranks by window Z-order (foreground dialogs/bottom sheets beat full-screen background lists),
     * then window focus/active state, then exact axis match, then visible clipped area.
     */
    fun selectBestContainer(
        candidates: List<ScrollCandidate>,
        horizontal: Boolean,
        screenWidth: Int,
        screenHeight: Int,
    ): SelectedContainer? {
        val matched = mutableListOf<SelectedContainer>()
        for (c in candidates) {
            if (c.windowKind == ScreenTreePruner.WindowKind.ACCESSIBILITY_OVERLAY ||
                c.windowKind == ScreenTreePruner.WindowKind.SPLIT_SCREEN_DIVIDER ||
                c.windowKind == ScreenTreePruner.WindowKind.INPUT_METHOD
            ) {
                continue
            }
            if (c.windowKind == ScreenTreePruner.WindowKind.SYSTEM && !c.windowFocused) {
                continue
            }
            val clipped = clipBoundsToScreen(c.bounds, screenWidth, screenHeight) ?: continue
            if (clipped.width < MIN_CONTAINER_SIDE_PX || clipped.height < MIN_CONTAINER_SIDE_PX) continue

            val axis = inferAxes(
                className = c.className,
                bounds = clipped,
                screenHeight = screenHeight,
                canScrollUp = c.canScrollUp,
                canScrollDown = c.canScrollDown,
                canScrollLeft = c.canScrollLeft,
                canScrollRight = c.canScrollRight,
            )
            if (!axisMatches(axis, horizontal)) continue
            matched.add(SelectedContainer(c, clipped, axis))
        }
        if (matched.isEmpty()) return null

        val desiredExactAxis = if (horizontal) ScrollAxis.HORIZONTAL else ScrollAxis.VERTICAL
        return matched.maxWithOrNull(
            compareBy<SelectedContainer>(
                { it.candidate.windowLayer },
                { if (it.candidate.windowFocused) 1 else 0 },
                { if (it.candidate.windowActive) 1 else 0 },
                { if (it.axis == desiredExactAxis) 1 else 0 },
                { it.clippedBounds.width.toLong() * it.clippedBounds.height.toLong() },
            ),
        )
    }

    /**
     * Computes safe swipe coordinates staying inside [box] while avoiding only the outermost
     * system gesture insets (6% top/bottom, 4% left/right) so bottom sheets and carousels get
     * full swipe travel instead of getting squashed by fixed viewport caps.
     */
    fun computeSwipeQuad(
        box: SurfaceDriver.Bounds,
        direction: SwipeDirection,
        screenWidth: Int,
        screenHeight: Int,
    ): SwipeQuad {
        val sw = screenWidth.coerceAtLeast(100).toFloat()
        val sh = screenHeight.coerceAtLeast(100).toFloat()
        val safeLeft = sw * 0.04f
        val safeRight = sw * 0.96f
        val safeTop = sh * 0.06f
        val safeBottom = sh * 0.94f

        val cx = box.centerX.toFloat().coerceIn(safeLeft, safeRight)
        val cy = box.centerY.toFloat().coerceIn(safeTop, safeBottom)

        return when (direction) {
            SwipeDirection.UP, SwipeDirection.DOWN -> {
                val h = box.height.coerceAtLeast(1).toFloat()
                val margin = (h * 0.16f).coerceIn(24f, 180f)
                var topY = (box.top + margin).coerceIn(safeTop, safeBottom - 40f)
                var botY = (box.bottom - margin).coerceIn(topY + 40f, safeBottom)
                if (botY - topY < 120f && box.height >= 160) {
                    val mid = ((topY + botY) / 2f).coerceIn(safeTop + 60f, safeBottom - 60f)
                    topY = (mid - 60f).coerceAtLeast(safeTop)
                    botY = (mid + 60f).coerceAtMost(safeBottom)
                }
                if (direction == SwipeDirection.UP) {
                    SwipeQuad(cx, botY, cx, topY)
                } else {
                    SwipeQuad(cx, topY, cx, botY)
                }
            }
            SwipeDirection.LEFT, SwipeDirection.RIGHT -> {
                val w = box.width.coerceAtLeast(1).toFloat()
                val margin = (w * 0.14f).coerceIn(24f, 160f)
                var leftX = (box.left + margin).coerceIn(safeLeft, safeRight - 40f)
                var rightX = (box.right - margin).coerceIn(leftX + 40f, safeRight)
                if (rightX - leftX < 100f && box.width >= 140) {
                    val mid = ((leftX + rightX) / 2f).coerceIn(safeLeft + 50f, safeRight - 50f)
                    leftX = (mid - 50f).coerceAtLeast(safeLeft)
                    rightX = (mid + 50f).coerceAtMost(safeRight)
                }
                if (direction == SwipeDirection.LEFT) {
                    SwipeQuad(rightX, cy, leftX, cy)
                } else {
                    SwipeQuad(leftX, cy, rightX, cy)
                }
            }
        }
    }

    /**
     * Encodes visible labels and bucketed (left, top) positions so both vertical and horizontal
     * scroll changes register deterministically.
     */
    fun buildFingerprint(items: List<FingerprintItem>, maxItems: Int = DEFAULT_FINGERPRINT_LIMIT): String {
        if (items.isEmpty() || maxItems <= 0) return ""
        val sb = StringBuilder()
        val limit = maxItems.coerceAtMost(items.size)
        for (i in 0 until limit) {
            val item = items[i]
            val clean = item.label.trim()
            if (clean.isEmpty()) continue
            sb.append(clean.take(24))
                .append('@')
                .append(item.left / COORD_BUCKET_PX)
                .append(',')
                .append(item.top / COORD_BUCKET_PX)
                .append(';')
        }
        return sb.toString()
    }

    fun didScrollMove(beforeFp: String, afterFp: String): Boolean {
        if (beforeFp.isEmpty() && afterFp.isEmpty()) return false
        return beforeFp != afterFp
    }
}
