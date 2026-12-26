package page.sharath.aato.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenDiffTrackerTest {

    private fun snapText(
        pkg: String,
        appLabel: String,
        elements: List<SurfaceDriver.ElementInfo>,
        elapsedMs: Double = 12.4,
    ): String {
        val state = SurfaceDriver.SurfaceState(pkg, ".Main", appLabel, 0, 1080, 2400, false)
        return SurfaceDriver.Snapshot(state, elements, elapsedMs = elapsedMs, rawNodeCount = elements.size).toCompactText()
    }

    private fun el(
        ref: String,
        cls: String,
        text: String,
        viewId: String = "",
        y: Int = 300,
        clickable: Boolean = true,
        checkable: Boolean = false,
        checked: Boolean = false,
    ) = SurfaceDriver.ElementInfo(
        ref = ref,
        className = cls,
        text = text,
        viewId = viewId,
        bounds = SurfaceDriver.Bounds(40, y, 1000, y + 120),
        clickable = clickable,
        checkable = checkable,
        checked = checked,
    )

    private val screenSettingsMain = snapText(
        "com.android.settings",
        "Settings",
        listOf(
            el("@e1", "android.widget.TextView", "Network & internet", "com.android.settings:id/network", 300),
            el("@e2", "android.widget.TextView", "Display", "com.android.settings:id/display", 500),
            el("@e3", "android.widget.Switch", "Dark theme", "com.android.settings:id/dark_theme", 700, checkable = true, checked = false),
        ),
    )

    private val screenSettingsDarkOn = snapText(
        "com.android.settings",
        "Settings",
        listOf(
            el("@e1", "android.widget.TextView", "Network & internet", "com.android.settings:id/network", 300),
            el("@e2", "android.widget.TextView", "Display", "com.android.settings:id/display", 500),
            el("@e3", "android.widget.Switch", "Dark theme", "com.android.settings:id/dark_theme", 700, checkable = true, checked = true),
        ),
        elapsedMs = 14.1,
    )

    private val screenDisplaySub = snapText(
        "com.android.settings",
        "Settings",
        listOf(
            el("@e1", "android.widget.Button", "Navigate up", "com.android.settings:id/back", 140),
            el("@e2", "android.widget.TextView", "Brightness level", "com.android.settings:id/brightness", 400),
            el("@e3", "android.widget.TextView", "Screen timeout", "com.android.settings:id/timeout", 600),
        ),
        elapsedMs = 11.0,
    )

    private val screenSoundSub = snapText(
        "com.android.settings",
        "Settings",
        listOf(
            el("@e1", "android.widget.Button", "Navigate up", "com.android.settings:id/back", 140),
            el("@e2", "android.widget.TextView", "Media volume", "com.android.settings:id/media_vol", 400),
        ),
        elapsedMs = 10.2,
    )

    private val screenChrome = snapText(
        "com.android.chrome",
        "Chrome",
        listOf(
            el("@e1", "android.widget.EditText", "Search \"pizza\" #4821", "com.android.chrome:id/url_bar", 160),
        ),
        elapsedMs = 15.0,
    )

    @Test
    fun warnsOnFirstNoOpAfterUiMutatingActionAndEscalatesOnSecond() {
        val tracker = ScreenDiffTracker()
        assertEquals("", tracker.observeShOutput("phone snap", screenSettingsMain))

        val miss1 = tracker.observeShOutput("phone tap @e2 --snap", "Tapped @e2\n\n$screenSettingsMain")
        assertTrue("First failed tap must warn immediately", miss1.contains("NO CHANGE"))
        assertTrue(miss1.contains("Screen snapshot was identical"))

        val miss2 = tracker.observeShOutput("phone tap @e2 --snap", "Tapped @e2\n\n$screenSettingsMain")
        assertTrue("Second consecutive miss must escalate", miss2.contains("2 consecutive unchanged checks"))
    }

    @Test
    fun flagsNoOpWhenMutationAndSnapAreSplitAcrossTwoCommands() {
        val tracker = ScreenDiffTracker()
        assertEquals("", tracker.observeShOutput("phone snap", screenSettingsMain))
        assertEquals("", tracker.observeShOutput("phone tap @e2", "Tapped @e2"))

        val afterSnap = tracker.observeShOutput("phone snap", screenSettingsMain)
        assertTrue("Split tap then unchanged phone snap must flag NO CHANGE immediately", afterSnap.contains("NO CHANGE"))
        assertTrue(afterSnap.contains("phone tap @e2"))
    }

    @Test
    fun readOnlyRepeatedSnapWaitsTwoUnchangedChecksBeforeWarning() {
        val tracker = ScreenDiffTracker()
        assertEquals("", tracker.observeShOutput("phone snap", screenSettingsMain))
        assertEquals("", tracker.observeShOutput("phone snap", screenSettingsMain))
        val third = tracker.observeShOutput("phone snap", screenSettingsMain)
        assertTrue(third.contains("Screen snapshot was identical"))
    }

    @Test
    fun directedEdgeLoopDetectorAllowsHubAndSpokeButCatchesPingPongAnd3Cycles() {
        val tracker = ScreenDiffTracker()
        // Step 1: Hub A
        assertEquals("", tracker.observeShOutput("phone snap", screenSettingsMain))
        // Step 2: A -> B
        val toB = tracker.observeShOutput("phone tap @e2 --snap", "Tapped @e2\n\n$screenDisplaySub")
        assertFalse(toB.contains("Navigation loop"))
        assertTrue(toB.contains("[Screen diff:") && toB.contains("Brightness level"))
        // Step 3: B -> A (single Back)
        val backFromB = tracker.observeShOutput("phone key back --snap", "Key back\n\n$screenSettingsMain")
        assertFalse("Single back A->B->A must not false-warn", backFromB.contains("Navigation loop"))
        // Step 4: A -> C (different submenu)
        val toC = tracker.observeShOutput("phone tap @e1 --snap", "Tapped @e1\n\n$screenSoundSub")
        assertFalse(toC.contains("Navigation loop"))
        // Step 5: C -> A (hub-and-spoke A->B->A->C->A: zero repeated edges!)
        val backFromC = tracker.observeShOutput("phone key back --snap", "Key back\n\n$screenSettingsMain")
        assertFalse("Hub-and-spoke A->B->A->C->A must NOT false-warn", backFromC.contains("Navigation loop"))
        // Step 6: A -> B again (edge A->B repeated!)
        val repeatToB = tracker.observeShOutput("phone tap @e2 --snap", "Tapped @e2\n\n$screenDisplaySub")
        assertTrue("Repeated transition A->B must trigger Navigation loop immediately", repeatToB.contains("Navigation loop detected"))
    }

    @Test
    fun emitsCompactDiffForAppSwitchStateToggleInnerQuotesAndDuplicateControls() {
        val tracker = ScreenDiffTracker()
        assertEquals("", tracker.observeShOutput("phone snap", screenSettingsMain))

        val toggled = tracker.observeShOutput("phone tap @e3 --snap", "Tapped @e3\n\n$screenSettingsDarkOn")
        assertTrue("Toggle state change should emit updated diff", toggled.contains("[Screen diff: updated \"Dark theme\"]"))
        assertFalse(toggled.contains("NO CHANGE"))

        val appSwitched = tracker.observeShOutput("phone open Chrome --snap", "Opened Chrome\n\n$screenChrome")
        assertTrue(
            "App switch should mention old and new app",
            appSwitched.contains("app changed Settings (com.android.settings) -> Chrome (com.android.chrome)"),
        )

        // Duplicate controls (two identical #switch_widget toggles, toggling the 2nd one + adding a 3rd)
        val dupTracker = ScreenDiffTracker()
        val twoSwitches = snapText(
            "com.example",
            "Demo",
            listOf(
                el("@e1", "android.widget.Switch", "Toggle", "com.example:id/switch_widget", 200, checkable = true, checked = false),
                el("@e2", "android.widget.Switch", "Toggle", "com.example:id/switch_widget", 400, checkable = true, checked = false),
            ),
        )
        val secondToggled = snapText(
            "com.example",
            "Demo",
            listOf(
                el("@e1", "android.widget.Switch", "Toggle", "com.example:id/switch_widget", 200, checkable = true, checked = false),
                el("@e2", "android.widget.Switch", "Toggle", "com.example:id/switch_widget", 400, checkable = true, checked = true),
            ),
        )
        val thirdAdded = snapText(
            "com.example",
            "Demo",
            listOf(
                el("@e1", "android.widget.Switch", "Toggle", "com.example:id/switch_widget", 200, checkable = true, checked = false),
                el("@e2", "android.widget.Switch", "Toggle", "com.example:id/switch_widget", 400, checkable = true, checked = true),
                el("@e3", "android.widget.Switch", "Toggle", "com.example:id/switch_widget", 600, checkable = true, checked = false),
            ),
        )
        dupTracker.observeShOutput("phone snap", twoSwitches)
        val dupUpdated = dupTracker.observeShOutput("phone tap @e2 --snap", "Tapped @e2\n\n$secondToggled")
        assertTrue("Second duplicate switch update must be detected", dupUpdated.contains("[Screen diff: updated \"Toggle\"]"))
        val dupAdded = dupTracker.observeShOutput("phone tap @e3 --snap", "Tapped @e3\n\n$thirdAdded")
        assertTrue("Adding a 3rd duplicate switch must count +1/-0", dupAdded.contains("+1/-0 items"))
    }

    @Test
    fun handlesShellChainsQuotedFlagsBlockedPolicyAndMultiSnapOutputsSafely() {
        val tracker = ScreenDiffTracker()
        assertEquals("", tracker.observeShOutput("phone snap", screenSettingsMain))

        // 1. Quoted `--snap` inside `phone type` or `echo "phone snap"` must NOT corrupt lastSnapshot
        assertEquals("", tracker.observeShOutput("echo \"phone snap --snap\"", "phone snap --snap"))
        assertEquals("", tracker.observeShOutput("phone type @e1 \"use --snap flag\"", "Typed"))
        // Because `phone type` was a real mutation without --snap, next unchanged snap catches it!
        val afterTyped = tracker.observeShOutput("phone snap", screenSettingsMain)
        assertTrue(afterTyped.contains("NO CHANGE"))

        // 2. [BLOCKED_BY_POLICY] must not overwrite lastSnapshot or emit bogus diffs
        val blocked = tracker.observeShOutput("phone snap", "[BLOCKED_BY_POLICY] Password manager screen hidden")
        assertEquals("", blocked)

        // 3. `phone snap && phone tap @e2` captures snap BEFORE tap -> must NOT falsely blame `phone tap @e2`
        val preTapSnap = tracker.observeShOutput("phone snap && phone tap @e2", "$screenSettingsMain\nTapped @e2")
        assertFalse("Pre-tap snap must not emit NO CHANGE for post-snap tap", preTapSnap.contains("NO CHANGE"))
        // And the trailing `phone tap @e2` was remembered for the NEXT snap!
        val nextSnap = tracker.observeShOutput("phone snap", screenSettingsMain)
        assertTrue("Trailing tap in previous chain must flag NO CHANGE on next unchanged snap", nextSnap.contains("phone tap @e2"))

        // 4. Multi-snap chain hashes/parses ONLY the final snapshot (ignoring earlier snap + trailing echo)
        val multiOut = "Tapped @e2\n\n$screenSettingsMain\n\nTapped @e2\n\n$screenDisplaySub\nok"
        val multiDiff = tracker.observeShOutput("phone tap @e2 --snap && phone tap @e2 --snap && echo ok", multiOut)
        assertTrue("Multi-snap chain must diff against final snapshot", multiDiff.contains("Brightness level"))
        // Subsequent identical phone snap must match final snapshot cleanly (proving multi-snap didn't corrupt hash)
        val unchangedAfterMulti = tracker.observeShOutput("phone tap @e2 --snap", "Tapped @e2\n\n$screenDisplaySub")
        assertTrue(unchangedAfterMulti.contains("NO CHANGE"))

        // 5. Piped snapshots (`phone snap | grep ...`, `phone snap | head ...`) must NOT corrupt lastSnapshot
        assertEquals("", tracker.observeShOutput("phone snap | grep Brightness", "@e2 [TextView:C] \"Brightness level\" @(500,191) #brightness"))
        assertEquals("", tracker.observeShOutput("phone snap | head -n 3", screenDisplaySub.substringBefore("</untrusted_screen_data>")))
        val stillMatchesDisplay = tracker.observeShOutput("phone tap @e2 --snap", "Tapped @e2\n\n$screenDisplaySub")
        assertTrue("Piped snaps must leave lastSnapshot and streak intact", stillMatchesDisplay.contains("2 consecutive unchanged checks"))

        // 6. `phone scroll_to ... --snap` updates lastSnapshot AND inner-quote / hashtag labels parse cleanly in-app
        val scrolledScreen = snapText(
            "com.android.settings",
            "Settings",
            listOf(
                el("@e1", "android.widget.TextView", "Order \"#4821\" Ready", "com.android.settings:id/order_row", 300),
            ),
        )
        val scrollDiff = tracker.observeShOutput("phone scroll_to \"Order\" --snap", "Scrolled\n\n$scrolledScreen")
        assertTrue("scroll_to --snap must observe snapshot and preserve inner quotes/#4821", scrollDiff.contains("Order \"#4821\" Ready"))
        val afterScrollNoOp = tracker.observeShOutput("phone tap @e1 --snap", "Tapped @e1\n\n$scrolledScreen")
        assertTrue("Next no-op tap after scroll_to --snap must immediately flag NO CHANGE", afterScrollNoOp.contains("NO CHANGE"))
    }
}
