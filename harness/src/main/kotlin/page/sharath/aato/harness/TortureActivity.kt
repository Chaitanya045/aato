package page.sharath.aato.harness

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.EditorInfo
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Button
import android.widget.Chronometer
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Real-world Android automation torture-test harness simulating exact failure modes from
 * HDFC Bank, Noon, Careem, Flutter, React Native, and WebView apps.
 *
 * Launch with `--es mode <mode>`:
 *  - `bank_obscured`: `filterTouchesWhenObscured = true` buttons + scroll (HDFC Bank / Careem tapjacking guard)
 *  - `sticky_feed`: vertical scroll list (40 items) + sticky bottom nav bar + bottom tab tap (Noon / Careem)
 *  - `horizontal_carousel`: horizontal scrollable strip inside vertical page
 *  - `nested_hidden`: non-clickable text inside clickable card + `IMPORTANT_FOR_ACCESSIBILITY_NO` button
 *  - `webview_app`: real Android WebView with scrollable HTML transactions, search input, and button
 *  - `canvas_vision`: pure Canvas-drawn buttons with ZERO accessibility nodes (tests coordinate accuracy!)
 *  - `micro_canvas_targets`: pure Canvas with 4 tiny adjacent 28dp colored icon buttons in bottom-right quadrant (tests `phone zoom` precision!)
 *  - `search_input`: search bar + IME submit
 */
class TortureActivity : Activity() {
    companion object {
        private const val TAG = "AatoHarness"
    }

    private lateinit var rootBox: FrameLayout
    private lateinit var statusBanner: TextView
    private val events = mutableListOf<JSONObject>()
    private var currentMode = "bank_obscured"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        rootBox = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#F5F6FA"))
        }
        setContentView(rootBox)
        handleModeIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleModeIntent(intent)
    }

    private var activeDialog: Dialog? = null
    private val scheduledCallbacks = mutableListOf<Runnable>()

    private fun clearScheduledCallbacks() {
        for (r in scheduledCallbacks) {
            rootBox.removeCallbacks(r)
        }
        scheduledCallbacks.clear()
    }

    private fun postTracked(delayMs: Long, action: () -> Unit) {
        val r = Runnable { action() }
        scheduledCallbacks.add(r)
        rootBox.postDelayed(r, delayMs)
    }

    private fun handleModeIntent(intent: Intent?) {
        clearScheduledCallbacks()
        activeDialog?.dismiss()
        activeDialog = null
        val fileMode = runCatching {
            File(filesDir, "next_launch_mode.txt").takeIf { it.exists() }?.readText()?.trim().orEmpty()
        }.getOrDefault("")
        currentMode = intent?.getStringExtra("mode")?.ifBlank { null }
            ?: fileMode.ifBlank { null }
            ?: "bank_obscured"
        events.clear()
        writeEventsFile()
        renderMode(currentMode)
    }

    override fun onDestroy() {
        clearScheduledCallbacks()
        activeDialog?.dismiss()
        activeDialog = null
        super.onDestroy()
    }

    private fun record(event: String, detail: String = "", obscuredFlags: Int = 0) {
        val obj = JSONObject()
            .put("mode", currentMode)
            .put("event", event)
            .put("detail", detail)
            .put("obscuredFlags", obscuredFlags)
            .put("ts", System.currentTimeMillis())
        events.add(obj)
        Log.i(TAG, obj.toString())
        writeEventsFile()
        runOnUiThread {
            if (::statusBanner.isInitialized && !event.endsWith("_SCROLL")) {
                statusBanner.text = "[$currentMode] $event: $detail"
            }
        }
    }

    private fun writeEventsFile() {
        runCatching {
            val arr = JSONArray()
            events.forEach { arr.put(it) }
            File(filesDir, "harness_events.json").writeText(arr.toString(2))
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun renderMode(mode: String) {
        rootBox.removeAllViews()
        statusBanner = TextView(this).apply {
            text = "[$mode] READY"
            textSize = 14f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#111827"))
            setPadding(dp(16), dp(42), dp(16), dp(14))
        }

        val content: View = when (mode) {
            "bank_obscured" -> buildBankObscuredScreen()
            "bank_strict_a11y" -> buildBankStrictA11yScreen()
            "bank_flags_rasp" -> buildBankFlagsRaspScreen()
            "bank_overlay_guard" -> buildBankOverlayGuardScreen()
            "bank_full_rasp_suite" -> buildBankFullRaspSuiteScreen()
            "sticky_feed" -> buildStickyFeedScreen()
            "horizontal_carousel" -> buildHorizontalCarouselScreen()
            "nested_hidden" -> buildNestedHiddenScreen()
            "webview_app" -> buildWebViewScreen()
            "canvas_vision" -> buildCanvasVisionScreen()
            "micro_canvas_targets" -> buildMicroCanvasTargetsScreen()
            "search_input" -> buildSearchInputScreen()
            "a11y_scroll_fallback" -> buildA11yScrollFallbackScreen()
            "header_feed_scroll" -> buildHeaderFeedScrollScreen()
            "multi_carousel" -> buildMultiCarouselScreen()
            "modal_sheet_scroll" -> buildModalSheetScrollScreen()
            "strict_ime_search" -> buildStrictImeSearchScreen()
            "webview_form_submit" -> buildWebViewFormSubmitScreen()
            "multi_field_wrapper" -> buildMultiFieldWrapperScreen()
            "cold_splash_load" -> buildColdSplashLoadScreen()
            "async_tap_loader" -> buildAsyncTapLoaderScreen()
            "live_ticker_and_deep_tree" -> buildLiveTickerAndDeepTreeScreen()
            "occluded_center_button" -> buildOccludedCenterButtonScreen()
            "shifted_list_ref" -> buildShiftedListRefScreen()
            "dense_icon_toolbar" -> buildDenseIconToolbarScreen()
            else -> buildBankObscuredScreen()
        }

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (mode != "cold_splash_load") {
                addView(statusBanner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        rootBox.addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /**
     * Case 1: Banking Tapjacking Protection (`filterTouchesWhenObscured = true`, like HDFC Bank / Careem / Noon).
     * Logs BOTH obscured touch rejections AND clean successful taps/scrolls!
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun buildBankObscuredScreen(): View {
        val scroll = object : ScrollView(this) {
            override fun onFilterTouchEventForSecurity(event: MotionEvent): Boolean {
                val flags = event.flags and (MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)
                if (flags != 0 && event.actionMasked == MotionEvent.ACTION_DOWN) {
                    record("OBSCURED_TOUCH_BLOCKED", "ScrollView dropped obscured touch (flags=$flags)", flags)
                    return false
                }
                return super.onFilterTouchEventForSecurity(event)
            }
        }.apply {
            filterTouchesWhenObscured = true
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(40))
        }

        val heading = TextView(this).apply {
            text = "HDFC Secure Banking"
            textSize = 22f
            setTextColor(Color.parseColor("#111827"))
            setPadding(0, 0, 0, dp(12))
        }
        col.addView(heading)

        val btn = object : Button(this) {
            override fun onFilterTouchEventForSecurity(event: MotionEvent): Boolean {
                val flags = event.flags and (MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)
                if (flags != 0 && event.actionMasked == MotionEvent.ACTION_DOWN) {
                    record("OBSCURED_TOUCH_BLOCKED", "Button dropped obscured touch (flags=$flags)", flags)
                    return false
                }
                return super.onFilterTouchEventForSecurity(event)
            }
        }.apply {
            text = "View Statement"
            filterTouchesWhenObscured = true
            setOnClickListener {
                record("BANK_BUTTON_CLICKED", "View Statement opened cleanly")
                text = "Statement Opened ✓"
            }
        }
        col.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)).apply { bottomMargin = dp(16) })

        for (i in 1..30) {
            val row = TextView(this).apply {
                text = "Transaction #$i · Merchant $i · USD ${10 + i}.00"
                textSize = 16f
                setTextColor(Color.parseColor("#1F2937"))
                setBackgroundColor(Color.WHITE)
                setPadding(dp(16), dp(18), dp(16), dp(18))
                filterTouchesWhenObscured = true
                setOnClickListener {
                    record("BANK_ROW_CLICKED", "Row #$i")
                }
            }
            col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        }

        scroll.addView(col)
        scroll.viewTreeObserver.addOnScrollChangedListener {
            if (currentMode == "bank_obscured" && scroll.scrollY > dp(300)) {
                if (events.none { it.optString("event") == "BANK_SCROLLED" }) {
                    record("BANK_SCROLLED", "scrollY=${scroll.scrollY}")
                }
            }
        }
        return scroll
    }

    /**
     * Case 2: Noon / Careem style layout — scrollable feed with tall sticky bottom checkout bar & bottom tabs.
     */
    private fun buildStickyFeedScreen(): View {
        val outer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val scroll = ScrollView(this).apply {
            filterTouchesWhenObscured = true
        }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }
        for (i in 1..40) {
            val item = TextView(this).apply {
                text = "Noon Item #$i · AED ${i * 15}"
                textSize = 16f
                setTextColor(Color.parseColor("#111827"))
                setBackgroundColor(Color.WHITE)
                setPadding(dp(16), dp(18), dp(16), dp(18))
                setOnClickListener { record("FEED_ITEM_CLICKED", "Item #$i") }
            }
            list.addView(item, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        }
        scroll.addView(list)
        scroll.viewTreeObserver.addOnScrollChangedListener {
            if (currentMode == "sticky_feed" && scroll.scrollY > dp(400)) {
                if (events.none { it.optString("event") == "FEED_SCROLLED" }) {
                    record("FEED_SCROLLED", "scrollY=${scroll.scrollY}")
                }
            }
        }

        // Tall fixed non-scrollable bottom bar (like Noon Cart + Bottom Nav covering bottom ~160dp)
        val stickyFooter = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#18181B"))
            setPadding(dp(16), dp(14), dp(16), dp(28))
            isClickable = true
        }
        val promo = TextView(this).apply {
            text = "Free Express Delivery · Min order AED 50"
            setTextColor(Color.parseColor("#A1A1AA"))
            textSize = 13f
            setPadding(0, 0, 0, dp(12))
        }
        val tabRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Home", "Categories", "Orders", "Account").forEach { name ->
            val tab = Button(this).apply {
                text = name
                filterTouchesWhenObscured = true
                setOnClickListener { record("BOTTOM_TAB_CLICKED", name) }
            }
            tabRow.addView(tab, LinearLayout.LayoutParams(0, dp(52), 1f))
        }
        stickyFooter.addView(promo)
        stickyFooter.addView(tabRow)

        outer.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        outer.addView(stickyFooter, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return outer
    }

    /** Case 3: Horizontal Carousel inside vertical feed. */
    private fun buildHorizontalCarouselScreen(): View {
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(24))
        }
        val label = TextView(this).apply {
            text = "Careem Services Carousel"
            textSize = 18f
            setTextColor(Color.parseColor("#111827"))
            setPadding(0, 0, 0, dp(12))
        }
        val hScroll = HorizontalScrollView(this).apply { filterTouchesWhenObscured = true }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val names = listOf("Rides", "Food", "Groceries", "DineOut", "Pay", "Laundry", "Cleaning", "Pharmacy", "Flowers", "Gifts")
        names.forEachIndexed { idx, n ->
            val card = Button(this).apply {
                text = n
                setOnClickListener { record("CAROUSEL_CLICKED", n) }
            }
            row.addView(card, LinearLayout.LayoutParams(dp(150), dp(120)).apply { rightMargin = dp(12) })
        }
        hScroll.addView(row)
        hScroll.viewTreeObserver.addOnScrollChangedListener {
            if (currentMode == "horizontal_carousel" && hScroll.scrollX > dp(200)) {
                if (events.none { it.optString("event") == "CAROUSEL_SCROLLED" }) {
                    record("CAROUSEL_SCROLLED", "scrollX=${hScroll.scrollX}")
                }
            }
        }
        outer.addView(label)
        outer.addView(hScroll)
        return outer
    }

    /** Case 4 & 5: Non-clickable child inside clickable parent + IMPORTANT_FOR_ACCESSIBILITY_NO button (React Native pattern). */
    private fun buildNestedHiddenScreen(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }
        // Clickable card with non-clickable inner TextView
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(18), dp(20), dp(18), dp(20))
            isClickable = true
            setOnClickListener { record("NESTED_CARD_CLICKED", "Order #8841") }
        }
        card.addView(TextView(this).apply {
            text = "Order #8841 · Delivered"
            textSize = 16f
            setTextColor(Color.parseColor("#111827"))
            isClickable = false
        })
        col.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(20) })

        // IMPORTANT_FOR_ACCESSIBILITY_NO container + button (common in RN/hybrid apps)
        val hiddenWrap = FrameLayout(this).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val hiddenBtn = Button(this).apply {
            text = "Download Invoice PDF"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnClickListener { record("HIDDEN_VIEW_CLICKED", "Download Invoice PDF") }
        }
        hiddenWrap.addView(hiddenBtn, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))
        col.addView(hiddenWrap)
        return col
    }

    /** Case 6: Real WebView with HTML button, search input, and scrollable list (HDFC Bank / hybrid apps). */
    @SuppressLint("SetJavaScriptEnabled")
    private fun buildWebViewScreen(): View {
        val wv = WebView(this).apply {
            filterTouchesWhenObscured = true
            settings.javaScriptEnabled = true
            addJavascriptInterface(
                object {
                    @JavascriptInterface
                    fun onEvent(name: String, detail: String) {
                        record(name, detail)
                    }
                },
                "HarnessBridge",
            )
        }
        val rowsHtml = (1..30).joinToString("") { i ->
            "<div class='row' onclick=\"HarnessBridge.onEvent('WEBVIEW_ROW_CLICKED','WebTx #$i')\">Web Transaction #$i — \$${i * 12}.50</div>"
        }
        val html = """
            <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>
              body{font-family:sans-serif;margin:0;padding:16px;background:#f5f6fa;color:#111}
              input{width:100%;box-sizing:border-box;padding:14px;font-size:16px;border-radius:12px;border:1px solid #cbd5e1;margin-bottom:12px}
              button{width:100%;padding:16px;font-size:16px;font-weight:600;border:0;border-radius:12px;background:#111827;color:#fff;margin-bottom:16px}
              .row{background:#fff;padding:18px;border-radius:12px;margin-bottom:10px;font-size:16px}
            </style></head><body>
              <input id="q" placeholder="Filter transactions" oninput="HarnessBridge.onEvent('WEBVIEW_TYPED', this.value)" />
              <button onclick="HarnessBridge.onEvent('WEBVIEW_BUTTON_CLICKED','Export CSV'); this.innerText='Exported ✓'">Export CSV</button>
              $rowsHtml
              <script>
                window.addEventListener('scroll', () => {
                  if (window.scrollY > 350 && !window._scrolled) {
                    window._scrolled = true;
                    HarnessBridge.onEvent('WEBVIEW_SCROLLED', 'scrollY=' + Math.round(window.scrollY));
                  }
                });
              </script>
            </body></html>
        """.trimIndent()
        wv.loadDataWithBaseURL("https://harness.local/", html, "text/html", "utf-8", null)
        return wv
    }

    /** Case 8: Pure Canvas-drawn target buttons with ZERO accessibility nodes (tests Vision coordinate accuracy!). */
    @SuppressLint("ClickableViewAccessibility")
    private fun buildCanvasVisionScreen(): View {
        return object : View(this) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textAlign = Paint.Align.CENTER
                textSize = 44f
            }
            private val targetRect = RectF()
            private var hit = false

            init {
                filterTouchesWhenObscured = true
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                canvas.drawColor(Color.parseColor("#0F172A"))
                // Draw a crisp emerald target button in the lower-right quadrant (x=58%..92%, y=62%..74%)
                targetRect.set(width * 0.58f, height * 0.62f, width * 0.92f, height * 0.74f)
                p.color = if (hit) Color.parseColor("#10B981") else Color.parseColor("#EF4444")
                canvas.drawRoundRect(targetRect, 28f, 28f, p)
                canvas.drawText(if (hit) "HIT ✓" else "PAY NOW", targetRect.centerX(), targetRect.centerY() + 14f, tp)
            }

            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    val flags = event.flags and (MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)
                    if (flags != 0) {
                        record("OBSCURED_TOUCH_BLOCKED", "Canvas dropped obscured touch", flags)
                        return false
                    }
                    if (targetRect.contains(event.x, event.y)) {
                        hit = true
                        invalidate()
                        record("CANVAS_TARGET_HIT", "x=${event.x.toInt()},y=${event.y.toInt()}")
                    } else {
                        record("CANVAS_MISS", "x=${event.x.toInt()},y=${event.y.toInt()} target=${targetRect.toShortString()}")
                    }
                    return true
                }
                return super.onTouchEvent(event)
            }
        }
    }

    /** Case 9: Search input + IME Enter submit. */
    private fun buildSearchInputScreen(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(20))
        }
        val input = EditText(this).apply {
            hint = "Search restaurants on Careem"
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            isSingleLine = true
            filterTouchesWhenObscured = true
            setOnEditorActionListener { v, _, _ ->
                record("SEARCH_SUBMITTED", v.text.toString())
                true
            }
        }
        val goBtn = Button(this).apply {
            text = "Search"
            setOnClickListener { record("SEARCH_SUBMITTED", input.text.toString()) }
        }
        col.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)).apply { bottomMargin = dp(12) })
        col.addView(goBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)))
        return col
    }

    /** Case 8: Scroll container that rejects touch drags (simulating locked/custom OEM scroll views) and only responds to ACTION_SCROLL_FORWARD. */
    @SuppressLint("ClickableViewAccessibility")
    private fun buildA11yScrollFallbackScreen(): View {
        val scroll = object : ScrollView(this) {
            override fun onInterceptTouchEvent(ev: MotionEvent?): Boolean = false
            override fun onTouchEvent(ev: MotionEvent?): Boolean = true // swallows raw swipe drag!
            override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
                if (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
                    scrollBy(0, dp(650))
                    record("A11Y_FALLBACK_SCROLLED", "scrollY=$scrollY")
                    return true
                }
                return super.performAccessibilityAction(action, arguments)
            }
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(40))
        }
        for (i in 1..30) {
            col.addView(TextView(this).apply {
                text = "Locked Feed Row #$i"
                textSize = 16f
                setTextColor(Color.parseColor("#111827"))
                setBackgroundColor(Color.WHITE)
                setPadding(dp(16), dp(20), dp(16), dp(20))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        }
        scroll.addView(col)
        return scroll
    }

    /**
     * Scroll Case A: Fixed header with 30 static labels/chips above a 35-item vertical ScrollView.
     * Reproduces the 28-node visibleTreeFingerprint() header bias (double-scroll overshoot + 1-swipe abort).
     */
    private fun buildHeaderFeedScrollScreen(): View {
        val outer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#E5E7EB"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Market", "Deliver to Home", "Express 15m", "Cart (2)").forEach { label ->
            titleRow.addView(TextView(this).apply {
                text = label
                textSize = 11f
                setTextColor(Color.parseColor("#111827"))
                setPadding(dp(6), dp(4), dp(6), dp(4))
            })
        }
        header.addView(titleRow)

        val chipGroups = listOf(
            listOf("All", "Deals", "Fresh", "Snacks", "Drinks", "Bakery", "Dairy", "Pantry", "Frozen"),
            listOf("Top Rated", "Fast", "Under $10", "Organic", "Vegan", "New", "Bundles", "Sale", "Local"),
            listOf("Sort: Popular", "Price Low", "Price High", "Rating 4+", "Free Ship", "In Stock", "Prime", "Saved", "History"),
        )
        for (group in chipGroups) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (chip in group) {
                row.addView(TextView(this).apply {
                    text = chip
                    textSize = 9f
                    setTextColor(Color.parseColor("#374151"))
                    setPadding(dp(4), dp(2), dp(4), dp(2))
                })
            }
            header.addView(row)
        }

        val scroll = ScrollView(this).apply {
            contentDescription = "Main Feed List"
            filterTouchesWhenObscured = true
        }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(40))
        }
        for (i in 1..35) {
            val item = TextView(this).apply {
                text = "Feed Item #$i · Fresh Bundle $i · $${10 + i}.00"
                textSize = 16f
                setTextColor(Color.parseColor("#111827"))
                setBackgroundColor(Color.WHITE)
                setPadding(dp(16), dp(20), dp(16), dp(20))
                isClickable = true
                setOnClickListener {
                    record("HEADER_FEED_ITEM_CLICKED", "Item #$i")
                    setBackgroundColor(Color.parseColor("#D1FAE5"))
                }
            }
            list.addView(
                item,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10)
                },
            )
        }
        scroll.addView(list)
        var lastScrollY = 0
        var lastRecordedTs = 0L
        scroll.viewTreeObserver.addOnScrollChangedListener {
            if (currentMode != "header_feed_scroll") return@addOnScrollChangedListener
            val y = scroll.scrollY
            val now = System.currentTimeMillis()
            if (kotlin.math.abs(y - lastScrollY) >= dp(40) && now - lastRecordedTs >= 250L) {
                record("HEADER_FEED_SCROLL", "scrollY=$y")
                lastScrollY = y
                lastRecordedTs = now
            }
        }

        outer.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        outer.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return outer
    }

    /**
     * Scroll Case B: Two horizontal carousels (Row 1 larger, Row 2 smaller) inside a vertical page.
     * Tests targeted `phone scroll @ref right` on Row 2 without guessing pixel coordinates.
     */
    private fun buildMultiCarouselScreen(): View {
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        outer.addView(TextView(this).apply {
            text = "Featured Services"
            textSize = 17f
            setTextColor(Color.parseColor("#111827"))
            setPadding(0, 0, 0, dp(8))
        })

        val row1Scroll = HorizontalScrollView(this).apply {
            contentDescription = "Featured Carousel"
            filterTouchesWhenObscured = true
        }
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Rides", "Food", "Groceries", "DineOut", "Pay", "Laundry", "Cleaning", "Pharmacy", "Flowers", "Gifts").forEach { name ->
            row1.addView(Button(this).apply {
                text = name
                setOnClickListener { record("CAROUSEL_ROW1_CLICKED", name) }
            }, LinearLayout.LayoutParams(dp(150), dp(150)).apply { rightMargin = dp(10) })
        }
        row1Scroll.addView(row1)
        row1Scroll.viewTreeObserver.addOnScrollChangedListener {
            if (currentMode == "multi_carousel" && row1Scroll.scrollX > dp(150)) {
                if (events.none { it.optString("event") == "CAROUSEL_ROW1_SCROLLED" }) {
                    record("CAROUSEL_ROW1_SCROLLED", "scrollX=${row1Scroll.scrollX}")
                }
            }
        }
        outer.addView(row1Scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(160)).apply { bottomMargin = dp(20) })

        outer.addView(TextView(this).apply {
            text = "Quick Actions"
            textSize = 17f
            setTextColor(Color.parseColor("#111827"))
            setPadding(0, 0, 0, dp(8))
        })

        val row2Scroll = HorizontalScrollView(this).apply {
            contentDescription = "Quick Actions Row"
            filterTouchesWhenObscured = true
        }
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Overview", "Reviews", "Photos", "Directions", "Call", "Tickets", "Directory", "Share", "Save", "Report").forEach { name ->
            row2.addView(Button(this).apply {
                text = name
                setOnClickListener {
                    record("CAROUSEL_ROW2_CLICKED", name)
                    setBackgroundColor(Color.parseColor("#10B981"))
                    setTextColor(Color.WHITE)
                }
            }, LinearLayout.LayoutParams(dp(135), dp(72)).apply { rightMargin = dp(10) })
        }
        row2Scroll.addView(row2)
        row2Scroll.viewTreeObserver.addOnScrollChangedListener {
            if (currentMode == "multi_carousel" && row2Scroll.scrollX > dp(150)) {
                if (events.none { it.optString("event") == "CAROUSEL_ROW2_SCROLLED" }) {
                    record("CAROUSEL_ROW2_SCROLLED", "scrollX=${row2Scroll.scrollX}")
                }
            }
        }
        outer.addView(row2Scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(82)).apply { bottomMargin = dp(16) })

        val details = TextView(this).apply {
            text = "Place Details · 4.8 stars · Open until 11 PM"
            textSize = 15f
            setTextColor(Color.parseColor("#4B5563"))
        }
        outer.addView(details)
        return outer
    }

    /**
     * Scroll Case C: Foreground modal Dialog window with scrollable list over a larger background ScrollView.
     * Tests Z-order and window-focus priority in findBestScrollContainer().
     */
    private fun buildModalSheetScrollScreen(): View {
        val bgScroll = ScrollView(this).apply {
            contentDescription = "Background Feed"
        }
        val bgCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(40))
        }
        for (i in 1..35) {
            bgCol.addView(TextView(this).apply {
                text = "Background Feed #$i"
                textSize = 16f
                setTextColor(Color.parseColor("#6B7280"))
                setBackgroundColor(Color.WHITE)
                setPadding(dp(16), dp(20), dp(16), dp(20))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        }
        bgScroll.addView(bgCol)
        bgScroll.viewTreeObserver.addOnScrollChangedListener {
            if (currentMode == "modal_sheet_scroll" && bgScroll.scrollY > dp(120)) {
                if (events.none { it.optString("event") == "BG_LIST_SCROLLED" }) {
                    record("BG_LIST_SCROLLED", "scrollY=${bgScroll.scrollY}")
                }
            }
        }

        rootBox.post {
            if (currentMode != "modal_sheet_scroll" || isFinishing || isDestroyed) return@post
            val dlg = Dialog(this)
            dlg.setCancelable(false)
            val sheet = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.WHITE)
                setPadding(dp(16), dp(16), dp(16), dp(16))
            }
            sheet.addView(TextView(this).apply {
                text = "Choose Delivery Window"
                textSize = 18f
                setTextColor(Color.parseColor("#111827"))
                setPadding(0, 0, 0, dp(10))
            })
            val modalScroll = ScrollView(this).apply {
                contentDescription = "Modal Options List"
            }
            val modalCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            for (i in 1..25) {
                modalCol.addView(Button(this).apply {
                    text = "Sheet Option #$i"
                    setOnClickListener {
                        record("MODAL_ITEM_CLICKED", "Sheet Option #$i")
                        text = "Selected #$i ✓"
                    }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { bottomMargin = dp(8) })
            }
            modalScroll.addView(modalCol)
            modalScroll.viewTreeObserver.addOnScrollChangedListener {
                if (currentMode == "modal_sheet_scroll" && modalScroll.scrollY > dp(180)) {
                    if (events.none { it.optString("event") == "MODAL_LIST_SCROLLED" }) {
                        record("MODAL_LIST_SCROLLED", "scrollY=${modalScroll.scrollY}")
                    }
                }
            }
            sheet.addView(modalScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(290)))
            dlg.setContentView(sheet)
            dlg.window?.apply {
                addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
                setDimAmount(0f)
                setGravity(Gravity.BOTTOM)
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            dlg.show()
            activeDialog = dlg
        }
        return bgScroll
    }

    /**
     * Typing Case A: Real-world strict `IME_ACTION_SEARCH` listener + pre-filled query + bottom button.
     * Reproduces AOSP `TextView.ACTION_IME_ENTER` passing `actionId=0` (missed by strict listeners),
     * `$50` shell variable expansion, and soft-keyboard occlusion of bottom buttons.
     */
    private fun buildStrictImeSearchScreen(): View {
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(20), dp(18), dp(18))
        }
        outer.addView(TextView(this).apply {
            text = "Restaurant Search"
            textSize = 20f
            setTextColor(Color.parseColor("#111827"))
            setPadding(0, 0, 0, dp(10))
        })

        val resultLabel = TextView(this).apply {
            text = "Waiting for search submit..."
            textSize = 15f
            setTextColor(Color.parseColor("#4B5563"))
            setPadding(0, dp(8), 0, dp(16))
        }

        val input = EditText(this).apply {
            setText("Old query")
            hint = "Search menu items"
            contentDescription = "Search Box"
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            isSingleLine = true
            setOnEditorActionListener { v, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    val q = v.text.toString()
                    record("STRICT_SEARCH_SUBMITTED", q)
                    resultLabel.text = "Submitted: $q"
                    resultLabel.setTextColor(Color.parseColor("#047857"))
                    true
                } else {
                    record("STRICT_SEARCH_WRONG_ACTION", "actionId=$actionId")
                    false
                }
            }
        }
        outer.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))
        outer.addView(resultLabel)
        outer.addView(View(this), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val bottomBtn = Button(this).apply {
            text = "Apply Filter"
            setOnClickListener {
                record("BOTTOM_APPLY_CLICKED", input.text.toString())
                setBackgroundColor(Color.parseColor("#10B981"))
                setTextColor(Color.WHITE)
            }
        }
        outer.addView(bottomBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)))
        return outer
    }

    /**
     * Typing Case B: Chromium WebView HTML `<form>` with pre-filled `<input type="search">` and JS onsubmit.
     * Tests clearing, Unicode/currency typing, and Enter/Search form submission inside WebView.
     */
    @SuppressLint("SetJavaScriptEnabled")
    private fun buildWebViewFormSubmitScreen(): View {
        val wv = WebView(this).apply {
            settings.javaScriptEnabled = true
            addJavascriptInterface(
                object {
                    @JavascriptInterface
                    fun onEvent(name: String, detail: String) {
                        record(name, detail)
                    }
                },
                "HarnessBridge",
            )
        }
        val html = """
            <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>
              body{font-family:sans-serif;margin:0;padding:20px;background:#f5f6fa;color:#111}
              h2{margin:0 0 12px 0;font-size:20px}
              input{width:100%;box-sizing:border-box;padding:14px;font-size:16px;border-radius:10px;border:1px solid #94a3b8;margin-bottom:14px}
              #out{padding:14px;border-radius:10px;background:#e2e8f0;font-size:15px}
            </style></head><body>
              <h2>Web Flight Search</h2>
              <form id="f" onsubmit="event.preventDefault(); var v=document.getElementById('q').value; document.getElementById('out').innerText='Submitted: '+v; document.getElementById('out').style.background='#d1fae5'; HarnessBridge.onEvent('WEBVIEW_FORM_SUBMITTED', v);">
                <input id="q" type="search" enterkeyhint="search" aria-label="Flight Search" value="Old Flight" />
              </form>
              <div id="out">Waiting for form submit...</div>
            </body></html>
        """.trimIndent()
        wv.loadDataWithBaseURL("https://harness.local/", html, "text/html", "utf-8", null)
        return wv
    }

    /**
     * Typing Case C: Multi-field form where Field 1 holds initial focus and Field 2 sits inside a
     * non-editable clickable wrapper (Jetpack Compose / Flutter / RN TextField wrapper pattern).
     * Tests focus hijacking, `$50` preservation, and clear-to-empty.
     */
    private fun buildMultiFieldWrapperScreen(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(20), dp(18), dp(18))
        }
        col.addView(TextView(this).apply {
            text = "Checkout Details"
            textSize = 20f
            setTextColor(Color.parseColor("#111827"))
            setPadding(0, 0, 0, dp(12))
        })

        col.addView(TextView(this).apply {
            text = "Promo Code"
            textSize = 13f
            setTextColor(Color.parseColor("#6B7280"))
        })
        val promoInput = EditText(this).apply {
            setText("OLD10")
            hint = "Enter promo"
            contentDescription = "Promo Input"
            isSingleLine = true
        }
        col.addView(promoInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { bottomMargin = dp(18) })

        col.addView(TextView(this).apply {
            text = "Delivery Note"
            textSize = 13f
            setTextColor(Color.parseColor("#6B7280"))
        })
        val noteInput = EditText(this).apply {
            setText("Previous note")
            hint = "Add note"
            contentDescription = "Note Input"
            imeOptions = EditorInfo.IME_ACTION_DONE
            isSingleLine = true
        }
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            isClickable = true
            contentDescription = "Delivery Note Wrapper"
            setOnClickListener {
                noteInput.requestFocus()
            }
            addView(noteInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)))
        }
        col.addView(wrapper, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(18) })

        val saveBtn = Button(this).apply {
            text = "Save Details"
            setOnClickListener {
                record("CHECKOUT_SAVED", "promo=${promoInput.text}|note=${noteInput.text}")
                setBackgroundColor(Color.parseColor("#10B981"))
                setTextColor(Color.WHITE)
            }
        }
        col.addView(saveBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)))

        promoInput.post { promoInput.requestFocus() }
        return col
    }

    /**
     * Banking Simulation 1: Strict blanket third-party Accessibility Service check
     * (simulates HDFC, ICICI iMobile, SBI YONO, ENBD X, Promon SHIELD, Appdome, DexGuard).
     */
    private fun buildBankStrictA11yScreen(): View {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabledList = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        val thirdPartyFromManager = enabledList.mapNotNull { info ->
            val pkg = info.resolveInfo?.serviceInfo?.packageName.orEmpty()
            val isSystem = pkg.startsWith("com.android.") || pkg.startsWith("com.google.android.marvin.")
            if (pkg.isBlank() || isSystem) null else "$pkg(flags=${info.flags},caps=${info.capabilities})"
        }
        val rawSecure = runCatching {
            Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        }.getOrDefault("")
        val thirdPartyFromSecure = rawSecure.split(':').map { it.trim() }.filter { entry ->
            entry.isNotEmpty() &&
                !entry.startsWith("com.android.") &&
                !entry.startsWith("com.google.android.marvin.")
        }

        val blocked = thirdPartyFromManager.isNotEmpty() || thirdPartyFromSecure.isNotEmpty()
        if (blocked) {
            record(
                "BANK_BLOCKED_A11Y",
                "mgr=$thirdPartyFromManager secure=$thirdPartyFromSecure",
            )
        } else {
            record("BANK_OPENED_CLEAN", "zero_third_party_a11y")
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(28), dp(24), dp(24))
            setBackgroundColor(if (blocked) Color.parseColor("#FEF2F2") else Color.parseColor("#ECFDF5"))
        }
        col.addView(TextView(this).apply {
            text = if (blocked) "SECURITY ALERT · ACCESS BLOCKED" else "SECURE BANKING · UNLOCKED"
            textSize = 20f
            setTextColor(if (blocked) Color.parseColor("#B91C1C") else Color.parseColor("#047857"))
            setPadding(0, 0, 0, dp(12))
        })
        col.addView(TextView(this).apply {
            text = if (blocked) {
                "Third-party Accessibility Service detected:\nmanager=$thirdPartyFromManager\nsecure=$thirdPartyFromSecure"
            } else {
                "No third-party Accessibility Service active.\nChecking Account: $12,480.00"
            }
            textSize = 15f
            setTextColor(Color.parseColor("#111827"))
        })
        return col
    }

    /**
     * Banking Simulation 2: RASP / Fraud SDK inspecting runtime `AccessibilityServiceInfo.flags`
     * for key-event filtering (`FLAG_REQUEST_FILTER_KEY_EVENTS`), deprecated web accessibility
     * (`FLAG_REQUEST_ENHANCED_WEB_ACCESSIBILITY`), and aggressive node-inspection flags.
     */
    @Suppress("DEPRECATION")
    private fun buildBankFlagsRaspScreen(): View {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabledList = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        val flagged = mutableListOf<String>()
        val inspected = mutableListOf<String>()
        for (info in enabledList) {
            val pkg = info.resolveInfo?.serviceInfo?.packageName.orEmpty()
            if (pkg.isBlank() || pkg.startsWith("com.android.") || pkg.startsWith("com.google.android.marvin.")) continue
            val f = info.flags
            val risks = mutableListOf<String>()
            if ((f and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS) != 0) risks.add("FILTER_KEY_EVENTS")
            if ((f and AccessibilityServiceInfo.FLAG_REQUEST_ENHANCED_WEB_ACCESSIBILITY) != 0) risks.add("ENHANCED_WEB")
            if ((f and AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS) != 0) risks.add("NOT_IMPORTANT_VIEWS")
            if ((f and AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS) != 0) risks.add("REPORT_VIEW_IDS")
            inspected.add("$pkg:flags=$f")
            if (risks.isNotEmpty()) {
                flagged.add("$pkg:${risks.joinToString(",")}")
            }
        }

        if (flagged.isNotEmpty()) {
            record("BANK_RASP_FLAGS_FLAGGED", flagged.joinToString("; "))
        } else {
            record("BANK_RASP_FLAGS_CLEAN", "inspected=$inspected")
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(28), dp(24), dp(24))
            setBackgroundColor(if (flagged.isNotEmpty()) Color.parseColor("#FFFBEB") else Color.parseColor("#ECFDF5"))
        }
        col.addView(TextView(this).apply {
            text = if (flagged.isNotEmpty()) "RASP HIGH-RISK FLAGS DETECTED" else "RASP FLAGS CHECK PASSED"
            textSize = 20f
            setTextColor(if (flagged.isNotEmpty()) Color.parseColor("#B45309") else Color.parseColor("#047857"))
            setPadding(0, 0, 0, dp(12))
        })
        col.addView(TextView(this).apply {
            text = if (flagged.isNotEmpty()) flagged.joinToString("\n") else "Inspected: $inspected"
            textSize = 14f
            setTextColor(Color.parseColor("#111827"))
        })
        return col
    }

    /**
     * Banking Simulation 3: Full-screen tapjacking / overlay protection (`filterTouchesWhenObscured = true`)
     * testing manual user touches right where floating edge orbs sit.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun buildBankOverlayGuardScreen(): View {
        val box = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#F8FAFC"))
        }
        val confirmBtn = object : Button(this) {
            override fun onFilterTouchEventForSecurity(event: MotionEvent): Boolean {
                val flags = event.flags and (MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)
                if (flags != 0 && event.actionMasked == MotionEvent.ACTION_DOWN) {
                    record("OBSCURED_TOUCH_BLOCKED", "Overlay obscured banking button (flags=$flags)", flags)
                    return false
                }
                return super.onFilterTouchEventForSecurity(event)
            }
        }.apply {
            text = "Authorize Wire Transfer"
            filterTouchesWhenObscured = true
            setOnClickListener {
                record("BANK_OVERLAY_TOUCH_CLEAN", "Authorized with zero obscured flags")
                text = "Authorized ✓"
            }
        }
        box.addView(
            confirmBtn,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER,
            ).apply {
                setMargins(dp(16), dp(24), dp(16), dp(24))
            },
        )
        return box
    }

    /**
     * Banking Simulation 4: Full Enterprise RASP Gauntlet (ENBD X / OCBC / DBS / Promon / Appdome / Zimperium).
     * Simultaneously checks:
     *  1. Enabled Accessibility Services (AccessibilityManager + Settings.Secure)
     *  2. Installed sideloaded Accessibility Services (`getInstalledAccessibilityServiceList` + `queryIntentServices`)
     *  3. Enabled & installed sideloaded Notification Listeners (`enabled_notification_listeners` + `queryIntentServices`)
     *  4. Enabled sensitive `<service>` entries returned by `PackageManager.getPackageInfo(GET_SERVICES)`
     */
    private fun buildBankFullRaspSuiteScreen(): View {
        val pm = packageManager
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val findings = mutableListOf<String>()

        fun isSystem(pkg: String): Boolean =
            pkg.isBlank() || pkg.startsWith("com.android.") || pkg.startsWith("com.google.android.marvin.")

        fun isSideloaded(pkg: String): Boolean {
            val installer = runCatching { pm.getInstallSourceInfo(pkg).installingPackageName }.getOrNull()
            return installer != "com.android.vending"
        }

        // 1. Enabled Accessibility Services (AccessibilityManager)
        val enabledMgr = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .mapNotNull { it.resolveInfo?.serviceInfo?.packageName?.takeIf { p -> !isSystem(p) } }
        if (enabledMgr.isNotEmpty()) findings.add("enabled_a11y_mgr=$enabledMgr")

        // 2. Enabled Accessibility Services (Settings.Secure)
        val rawA11y = runCatching {
            Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        }.getOrDefault("")
        val enabledSec = rawA11y.split(':').map { it.trim() }.filter { it.isNotEmpty() && !isSystem(it.substringBefore('/')) }
        if (enabledSec.isNotEmpty()) findings.add("enabled_a11y_sec=$enabledSec")

        // 3. Installed sideloaded Accessibility Services (even when toggled OFF!)
        val installedA11y = am.installedAccessibilityServiceList
            .mapNotNull { it.resolveInfo?.serviceInfo?.packageName }
            .filter { !isSystem(it) && isSideloaded(it) }
            .distinct()
        if (installedA11y.isNotEmpty()) findings.add("installed_sideload_a11y=$installedA11y")

        // 4. queryIntentServices for AccessibilityService (sideloaded)
        val queriedA11y = pm.queryIntentServices(Intent(AccessibilityService.SERVICE_INTERFACE), 0)
            .mapNotNull { it.serviceInfo?.packageName }
            .filter { !isSystem(it) && isSideloaded(it) }
            .distinct()
        if (queriedA11y.isNotEmpty()) findings.add("queried_sideload_a11y=$queriedA11y")

        // 5. Enabled Notification Listeners (Settings.Secure)
        val rawNotif = runCatching {
            Settings.Secure.getString(contentResolver, "enabled_notification_listeners").orEmpty()
        }.getOrDefault("")
        val enabledNotif = rawNotif.split(':').map { it.trim() }.filter { it.contains("page.sharath.aato") }
        if (enabledNotif.isNotEmpty()) findings.add("enabled_notif_sec=$enabledNotif")

        // 6. queryIntentServices for NotificationListenerService (Aato)
        val queriedNotif = pm.queryIntentServices(Intent(NotificationListenerService.SERVICE_INTERFACE), 0)
            .mapNotNull { it.serviceInfo?.packageName }
            .filter { it.startsWith("page.sharath.aato") }
            .distinct()
        if (queriedNotif.isNotEmpty()) findings.add("queried_notif=$queriedNotif")

        if (findings.isNotEmpty()) {
            record("BANK_FULL_RASP_BLOCKED", findings.joinToString(" | "))
        } else {
            record("BANK_FULL_RASP_PASSED", "all_6_rasp_checks_clean")
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(28), dp(24), dp(24))
            setBackgroundColor(if (findings.isNotEmpty()) Color.parseColor("#FEF2F2") else Color.parseColor("#ECFDF5"))
        }
        col.addView(TextView(this).apply {
            text = if (findings.isNotEmpty()) "FULL RASP GAUNTLET · BLOCKED" else "FULL RASP GAUNTLET · PASSED"
            textSize = 20f
            setTextColor(if (findings.isNotEmpty()) Color.parseColor("#B91C1C") else Color.parseColor("#047857"))
            setPadding(0, 0, 0, dp(12))
        })
        col.addView(TextView(this).apply {
            text = if (findings.isNotEmpty()) findings.joinToString("\n") else "All 6 enterprise RASP checks passed."
            textSize = 14f
            setTextColor(Color.parseColor("#111827"))
        })
        return col
    }

    /**
     * Simulates a slow cold-starting app:
     *  - 0..900ms: brand splash screen (0 text / 0 interactive nodes)
     *  - 900..2000ms: full-screen indeterminate ProgressBar ("Loading orders…", 0 interactive nodes)
     *  - 2000ms+: interactive order screen with "Confirm Pickup" and "Track Courier"
     */
    private fun buildColdSplashLoadScreen(): View {
        val host = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#09090B"))
        }
        val logoBlock = View(this).apply {
            setBackgroundColor(Color.parseColor("#2563EB"))
        }
        host.addView(
            logoBlock,
            FrameLayout.LayoutParams(dp(96), dp(96)).apply { gravity = Gravity.CENTER },
        )

        postTracked(900L) {
            host.removeAllViews()
            host.setBackgroundColor(Color.parseColor("#F5F6FA"))
            val loadingCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(24), dp(24), dp(24))
            }
            loadingCol.addView(
                ProgressBar(this).apply { isIndeterminate = true },
                LinearLayout.LayoutParams(dp(56), dp(56)),
            )
            loadingCol.addView(
                TextView(this).apply {
                    text = "Loading orders…"
                    textSize = 16f
                    setTextColor(Color.parseColor("#4B5563"))
                    setPadding(0, dp(16), 0, 0)
                },
            )
            host.addView(loadingCol, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }

        postTracked(2_000L) {
            host.removeAllViews()
            host.setBackgroundColor(Color.parseColor("#F5F6FA"))
            val feed = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(48), dp(20), dp(20))
            }
            feed.addView(TextView(this).apply {
                text = "Orders Ready"
                textSize = 22f
                setTextColor(Color.parseColor("#111827"))
                setPadding(0, 0, 0, dp(12))
            })
            feed.addView(TextView(this).apply {
                text = "Order #4821 · Ramen Bowl ($18)"
                textSize = 16f
                setTextColor(Color.parseColor("#374151"))
                setPadding(0, 0, 0, dp(20))
            })
            feed.addView(
                Button(this).apply {
                    text = "Confirm Pickup"
                    setBackgroundColor(Color.parseColor("#111827"))
                    setTextColor(Color.WHITE)
                    setOnClickListener {
                        record("COLD_LAUNCH_CONFIRMED", "order_4821")
                        text = "Pickup Confirmed ✓"
                    }
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { bottomMargin = dp(12) },
            )
            feed.addView(
                Button(this).apply {
                    text = "Track Courier"
                    setBackgroundColor(Color.parseColor("#E5E7EB"))
                    setTextColor(Color.parseColor("#111827"))
                    setOnClickListener {
                        record("COLD_LAUNCH_TRACKED", "order_4821")
                    }
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)),
            )
            host.addView(feed, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            record("COLD_LAUNCH_READY", "orders_ready")
        }

        return host
    }

    /**
     * Simulates tapping a button that shows an async loading spinner for 700ms before mounting
     * real actionable results ("Claim $20 Coupon" + deal rows).
     */
    private fun buildAsyncTapLoaderScreen(): View {
        val host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        host.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        fun showInitial() {
            body.removeAllViews()
            body.addView(TextView(this).apply {
                text = "Member Deals"
                textSize = 20f
                setTextColor(Color.parseColor("#111827"))
                setPadding(0, 0, 0, dp(16))
            })
            body.addView(
                Button(this).apply {
                    text = "Load Deals"
                    setBackgroundColor(Color.parseColor("#111827"))
                    setTextColor(Color.WHITE)
                    setOnClickListener {
                        record("DEALS_LOAD_STARTED", "spinner_700ms")
                        body.removeAllViews()
                        body.addView(
                            ProgressBar(this@TortureActivity).apply { isIndeterminate = true },
                            LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                                gravity = Gravity.CENTER_HORIZONTAL
                                topMargin = dp(40)
                            },
                        )
                        body.addView(TextView(this@TortureActivity).apply {
                            text = "Fetching live deals…"
                            textSize = 15f
                            gravity = Gravity.CENTER_HORIZONTAL
                            setTextColor(Color.parseColor("#6B7280"))
                            setPadding(0, dp(12), 0, 0)
                        })
                        postTracked(700L) {
                            body.removeAllViews()
                            body.addView(TextView(this@TortureActivity).apply {
                                text = "Live Deals Unlocked"
                                textSize = 20f
                                setTextColor(Color.parseColor("#111827"))
                                setPadding(0, 0, 0, dp(12))
                            })
                            body.addView(
                                Button(this@TortureActivity).apply {
                                    text = "Claim $20 Coupon"
                                    setBackgroundColor(Color.parseColor("#059669"))
                                    setTextColor(Color.WHITE)
                                    setOnClickListener {
                                        record("DEALS_COUPON_CLAIMED", "coupon_20")
                                        text = "Coupon Claimed ✓"
                                    }
                                },
                                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { bottomMargin = dp(12) },
                            )
                            for (i in 1..6) {
                                body.addView(TextView(this@TortureActivity).apply {
                                    text = "Deal #$i · Save ${i * 5}% today"
                                    textSize = 14f
                                    setTextColor(Color.parseColor("#374151"))
                                    setPadding(dp(8), dp(8), dp(8), dp(8))
                                })
                            }
                            record("DEALS_LOADED", "6_deals")
                        }
                    }
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)),
            )
        }
        showInitial()
        return host
    }

    /**
     * Deep 240+ node view tree combined with continuous noisy determinate ProgressBar +
     * Chronometer + relative-time clock updates every 100-150ms. Exercises both API 33+
     * uninterruptible DFS prefetch speed and noisy-ticker settle immunity.
     */
    private fun buildLiveTickerAndDeepTreeScreen(): View {
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val clockLabel = TextView(this).apply {
            text = "Updated 1s ago · 10:04:01"
            textSize = 13f
            setTextColor(Color.parseColor("#4B5563"))
        }
        val chrono = Chronometer(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#6B7280"))
            setPadding(dp(12), 0, 0, 0)
            start()
        }
        headerRow.addView(clockLabel)
        headerRow.addView(chrono)
        outer.addView(headerRow)

        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            this.progress = 10
        }
        outer.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(14)).apply {
            topMargin = dp(8)
            bottomMargin = dp(10)
        })

        var tick = 1
        val ticker = object : Runnable {
            override fun run() {
                tick++
                progress.progress = (tick * 3) % 100
                val sec = tick % 60
                clockLabel.text = "Updated ${tick}s ago · 10:04:${sec.toString().padStart(2, '0')}"
                rootBox.postDelayed(this, 100L)
            }
        }
        scheduledCallbacks.add(ticker)
        rootBox.postDelayed(ticker, 100L)

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val promoBtn = Button(this).apply {
            text = "Apply Promo"
            setBackgroundColor(Color.parseColor("#111827"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                record("TICKER_PROMO_APPLIED", "SAVE15")
                text = "Promo Applied ✓"
            }
        }
        val checkoutBtn = Button(this).apply {
            text = "Checkout Now"
            setBackgroundColor(Color.parseColor("#2563EB"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                record("TICKER_CHECKOUT_CLICKED", "ok")
                text = "Checked Out ✓"
            }
        }
        btnRow.addView(promoBtn, LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(8) })
        btnRow.addView(checkoutBtn, LinearLayout.LayoutParams(0, dp(48), 1f))
        outer.addView(btnRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        })

        // Deep nested catalog (60 cards x 4 children = 240+ view nodes)
        val scroll = ScrollView(this)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (i in 1..60) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.WHITE)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                isClickable = true
                setOnClickListener { record("CATALOG_ITEM_CLICKED", "item_$i") }
            }
            val metaRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            metaRow.addView(TextView(this).apply {
                text = "Catalog Item #$i"
                textSize = 14f
                setTextColor(Color.parseColor("#111827"))
            })
            metaRow.addView(TextView(this).apply {
                text = "  $${10 + i}.00"
                textSize = 13f
                setTextColor(Color.parseColor("#059669"))
            })
            card.addView(metaRow)
            card.addView(TextView(this).apply {
                text = "In stock · Express delivery for order batch $i"
                textSize = 12f
                setTextColor(Color.parseColor("#6B7280"))
            })
            list.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            })
        }
        scroll.addView(list)
        outer.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return outer
    }

    /**
     * Touch Accuracy Case A: Large clickable order card ("Confirm Order #442") whose dead-center
     * pixel is covered by a smaller clickable overlapping FAB/badge ("Cancel").
     * Records TARGET_CARD_CLICKED vs OCCLUDER_WRONG_CLICK.
     */
    private fun buildOccludedCenterButtonScreen(): View {
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }
        outer.addView(
            TextView(this).apply {
                text = "Checkout Confirmation"
                textSize = 20f
                setTextColor(Color.parseColor("#111827"))
                setPadding(0, 0, 0, dp(16))
            },
        )

        val stage = FrameLayout(this)

        val targetCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(20), dp(20), dp(20), dp(20))
            isClickable = true
            contentDescription = "Confirm Order #442"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            filterTouchesWhenObscured = true
            setOnClickListener {
                record("TARGET_CARD_CLICKED", "Confirm Order #442")
                setBackgroundColor(Color.parseColor("#D1FAE5"))
            }
        }
        targetCard.addView(
            TextView(this).apply {
                text = "Confirm Order #442"
                textSize = 18f
                setTextColor(Color.parseColor("#111827"))
                isClickable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
        )
        targetCard.addView(
            View(this).apply {
                isClickable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )
        targetCard.addView(
            TextView(this).apply {
                text = "Express Courier · Total $42.00"
                textSize = 14f
                setTextColor(Color.parseColor("#4B5563"))
                isClickable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
        )
        stage.addView(
            targetCard,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(240)),
        )

        // Overlapping smaller clickable FAB/badge positioned squarely over the card's dead-center pixel.
        val occluderFab = Button(this).apply {
            text = "Cancel"
            contentDescription = "Promo"
            setBackgroundColor(Color.parseColor("#DC2626"))
            setTextColor(Color.WHITE)
            elevation = dp(8).toFloat()
            filterTouchesWhenObscured = true
            setOnClickListener {
                record("OCCLUDER_WRONG_CLICK", "Cancel")
                text = "Wrong Click!"
            }
        }
        stage.addView(
            occluderFab,
            FrameLayout.LayoutParams(dp(120), dp(56)).apply {
                gravity = Gravity.CENTER
            },
        )

        outer.addView(
            stage,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(240)),
        )
        return outer
    }

    /**
     * Touch Accuracy Case B: Recycled/rebound list where tapping "Shift List" (or a 1500ms timer)
     * inserts new rows at the top in-place so Row 1 shifts down while a new row takes its exact
     * old View slot and bounds. Records RIGHT_ITEM_CLICKED vs WRONG_SHIFTED_ITEM_CLICKED.
     */
    private fun buildShiftedListRefScreen(): View {
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }

        val items = mutableListOf(
            "target_row_1" to "Row #1 · Approve Invoice #901",
            "row_2" to "Row #2 · Weekly Digest",
            "row_3" to "Row #3 · Team Standup",
            "row_4" to "Row #4 · System Notice",
            "row_5" to "Row #5 · Archive Log",
        )
        var shifted = false

        val controlsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val listCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Fixed ViewHolder-like pool so shifting rebinds slot 0 in-place (simulating RecyclerView reuse).
        val slots = ArrayList<TextView>(8)
        for (slotIdx in 0 until 8) {
            val rowView = TextView(this).apply {
                textSize = 16f
                setTextColor(Color.parseColor("#111827"))
                setBackgroundColor(Color.WHITE)
                setPadding(dp(16), dp(18), dp(16), dp(18))
                isClickable = true
                filterTouchesWhenObscured = true
            }
            slots.add(rowView)
            listCol.addView(
                rowView,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10)
                },
            )
        }

        fun bindSlots() {
            for (i in slots.indices) {
                val tv = slots[i]
                if (i < items.size) {
                    val (itemId, itemLabel) = items[i]
                    tv.visibility = View.VISIBLE
                    tv.text = itemLabel
                    tv.setBackgroundColor(if (itemId.startsWith("promo_")) Color.parseColor("#FEF3C7") else Color.WHITE)
                    tv.setOnClickListener {
                        if (itemId == "target_row_1") {
                            record("RIGHT_ITEM_CLICKED", itemLabel)
                            tv.setBackgroundColor(Color.parseColor("#D1FAE5"))
                        } else {
                            record("WRONG_SHIFTED_ITEM_CLICKED", itemLabel)
                            tv.setBackgroundColor(Color.parseColor("#FEE2E2"))
                        }
                    }
                } else {
                    tv.visibility = View.GONE
                    tv.text = ""
                    tv.setOnClickListener(null)
                }
            }
        }

        fun triggerShift(source: String) {
            if (shifted) return
            shifted = true
            items.add(0, "promo_new_2" to "New Alert #B · Flash Sale")
            items.add(0, "promo_new_1" to "New Alert #A · Dismiss Ad")
            bindSlots()
            record("LIST_SHIFTED", source)
        }

        val shiftBtn = Button(this).apply {
            text = "Shift List"
            setBackgroundColor(Color.parseColor("#111827"))
            setTextColor(Color.WHITE)
            setOnClickListener { triggerShift("button") }
        }
        val removeTargetBtn = Button(this).apply {
            text = "Remove Row #1"
            setBackgroundColor(Color.parseColor("#6B7280"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                items.removeAll { it.first == "target_row_1" }
                bindSlots()
                record("TARGET_ROW_REMOVED", "target_row_1")
            }
        }
        controlsRow.addView(shiftBtn, LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(8) })
        controlsRow.addView(removeTargetBtn, LinearLayout.LayoutParams(0, dp(48), 1f))
        outer.addView(
            controlsRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(14)
            },
        )

        bindSlots()
        outer.addView(listCol, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        postTracked(1_500L) {
            if (currentMode == "shifted_list_ref") {
                triggerShift("timer_1500ms")
            }
        }
        return outer
    }

    /**
     * Dense 60-button toolbar + 7x6 calendar grid + compact filter chips all visible on one screen.
     * Exercises multi-corner Set-of-Mark `@eN` badge placement and the raised 80-badge cap.
     */
    private fun buildDenseIconToolbarScreen(): View {
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        fun makeDenseButton(id: String, label: String, bgHex: String, textHex: String): Button {
            return Button(this).apply {
                text = label
                contentDescription = id
                textSize = 10f
                isAllCaps = false
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, 0)
                setTextColor(Color.parseColor(textHex))
                setBackgroundColor(Color.parseColor(bgHex))
                setOnClickListener {
                    record("DENSE_BTN_CLICKED", id)
                    setBackgroundColor(Color.parseColor("#10B981"))
                    setTextColor(Color.WHITE)
                }
            }
        }

        // Section 1: 10 compact icon toolbar buttons packed side-by-side (tb_01..tb_10)
        outer.addView(TextView(this).apply {
            text = "Dense Toolbar (10)"
            textSize = 12f
            setTextColor(Color.parseColor("#374151"))
            setPadding(0, 0, 0, dp(4))
        })
        val toolbarRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (i in 1..10) {
            val id = "tb_${i.toString().padStart(2, '0')}"
            val btn = makeDenseButton(id, "T$i", "#1F2937", "#F9FAFB")
            toolbarRow.addView(
                btn,
                LinearLayout.LayoutParams(dp(28), dp(38)).apply { rightMargin = dp(1) },
            )
        }
        outer.addView(
            toolbarRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(14)
            },
        )

        // Section 2: Tight 7x6 calendar grid (42 cells: cal_01..cal_42)
        outer.addView(TextView(this).apply {
            text = "Compact Calendar Grid (7x6 = 42)"
            textSize = 12f
            setTextColor(Color.parseColor("#374151"))
            setPadding(0, 0, 0, dp(4))
        })
        for (row in 0 until 6) {
            val rowView = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (col in 0 until 7) {
                val num = row * 7 + col + 1
                val id = "cal_${num.toString().padStart(2, '0')}"
                val bg = if ((row + col) % 2 == 0) "#FFFFFF" else "#E5E7EB"
                val btn = makeDenseButton(id, num.toString(), bg, "#111827")
                rowView.addView(
                    btn,
                    LinearLayout.LayoutParams(dp(28), dp(38)).apply {
                        rightMargin = dp(1)
                        bottomMargin = dp(1)
                    },
                )
            }
            outer.addView(
                rowView,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
        }

        // Section 3: 8 compact filter chips (chip_01..chip_08) -> total 10 + 42 + 8 = 60 controls
        outer.addView(TextView(this).apply {
            text = "Compact Filter Chips (8)"
            textSize = 12f
            setTextColor(Color.parseColor("#374151"))
            setPadding(0, dp(14), 0, dp(4))
        })
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (i in 1..8) {
            val id = "chip_${i.toString().padStart(2, '0')}"
            val btn = makeDenseButton(id, "C$i", "#DBEAFE", "#1E3A8A")
            chipRow.addView(
                btn,
                LinearLayout.LayoutParams(dp(34), dp(38)).apply { rightMargin = dp(1) },
            )
        }
        outer.addView(
            chipRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        return outer
    }

    /**
     * Issue #3 torture screen: pure Canvas with 4 tiny adjacent 28dp colored icon buttons in the
     * bottom-right quadrant and ZERO accessibility nodes. Tests `phone zoom` + sparse-screen
     * auto-vision hint accuracy on micro controls that blur on default 540px screenshots.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun buildMicroCanvasTargetsScreen(): View {
        data class MicroTarget(
            val id: String,
            val symbol: String,
            val color: Int,
            val rect: RectF = RectF(),
        )
        val targets = listOf(
            MicroTarget("RED_CLOSE", "✕", Color.parseColor("#EF4444")),
            MicroTarget("AMBER_STAR", "★", Color.parseColor("#F59E0B")),
            MicroTarget("GREEN_CHECK", "✓", Color.parseColor("#10B981")),
            MicroTarget("BLUE_SHARE", "↗", Color.parseColor("#3B82F6")),
        )
        return object : View(this) {
            private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                color = Color.WHITE
                strokeWidth = dp(2).toFloat()
            }
            private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textAlign = Paint.Align.CENTER
                textSize = dp(15).toFloat()
            }
            private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#E2E8F0")
                textSize = dp(16).toFloat()
            }
            private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#94A3B8")
                textSize = dp(13).toFloat()
            }
            private var lastHitId: String? = null

            init {
                filterTouchesWhenObscured = true
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                canvas.drawColor(Color.parseColor("#0F172A"))
                canvas.drawText("Micro Canvas Targets (4 × 28dp)", dp(20).toFloat(), dp(44).toFloat(), titlePaint)
                canvas.drawText(
                    lastHitId?.let { "Last hit: $it" } ?: "4 adjacent 28dp icons in bottom-right quadrant",
                    dp(20).toFloat(),
                    dp(68).toFloat(),
                    subPaint,
                )

                val btnSize = dp(28).toFloat()
                val gap = dp(4).toFloat()
                val totalW = btnSize * targets.size + gap * (targets.size - 1)
                val startX = (width - dp(20) - totalW).coerceAtLeast(width * 0.52f)
                val startY = (height * 0.80f).coerceAtMost(height - btnSize - dp(36))
                val radius = dp(6).toFloat()

                targets.forEachIndexed { idx, t ->
                    val left = startX + idx * (btnSize + gap)
                    t.rect.set(left, startY, left + btnSize, startY + btnSize)
                    fillPaint.color = t.color
                    canvas.drawRoundRect(t.rect, radius, radius, fillPaint)
                    if (lastHitId == t.id) {
                        canvas.drawRoundRect(t.rect, radius, radius, strokePaint)
                    }
                    val baseline = t.rect.centerY() - (iconPaint.descent() + iconPaint.ascent()) / 2f
                    canvas.drawText(t.symbol, t.rect.centerX(), baseline, iconPaint)
                }
            }

            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    val flags = event.flags and (MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)
                    if (flags != 0) {
                        record("OBSCURED_TOUCH_BLOCKED", "Micro canvas dropped obscured touch", flags)
                        return false
                    }
                    val hitTarget = targets.firstOrNull { it.rect.contains(event.x, event.y) }
                    if (hitTarget != null) {
                        lastHitId = hitTarget.id
                        invalidate()
                        record("MICRO_TARGET_HIT", "${hitTarget.id} x=${event.x.toInt()},y=${event.y.toInt()}")
                    } else {
                        record("MICRO_TARGET_MISS", "x=${event.x.toInt()},y=${event.y.toInt()}")
                    }
                    return true
                }
                return super.onTouchEvent(event)
            }
        }
    }
}
