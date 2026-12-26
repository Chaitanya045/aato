package page.sharath.aato.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LocalShortcutAndMacroTest {
    private class FakeDriver(
        private val elements: List<SurfaceDriver.ElementInfo> = emptyList(),
        private val apps: List<SurfaceDriver.AppInfo> = listOf(
            SurfaceDriver.AppInfo("com.android.settings", "Settings"),
            SurfaceDriver.AppInfo("com.google.android.youtube", "YouTube"),
            SurfaceDriver.AppInfo("com.whatsapp", "WhatsApp"),
        ),
        var failIntent: Boolean = false,
    ) : SurfaceDriver {
        val calls = mutableListOf<String>()

        override fun getState() = SurfaceDriver.SurfaceState("com.demo", "Main", "Demo", 0, 1080, 2400, false)
        override fun snapshot(includeAll: Boolean) = SurfaceDriver.Snapshot(getState(), elements, 2.0, elements.size)
        override fun screenshot(maxWidth: Int, quality: Int) = SurfaceDriver.ScreenshotData("image/jpeg", "", 540, 1200)
        override fun tapRef(ref: String, longPress: Boolean): String {
            calls.add("tapRef:$ref:$longPress")
            return "Tapped $ref"
        }
        override fun tapPoint(x: Int, y: Int, longPress: Boolean): String {
            calls.add("tapPoint:$x,$y")
            return "Tapped ($x,$y)"
        }
        override fun typeInto(ref: String, text: String, clear: Boolean, submit: Boolean): String {
            calls.add("type:$ref:$text:$submit")
            return "Typed $text"
        }
        override fun swipe(direction: String, distanceRatio: Float, durationMs: Long): String {
            calls.add("swipe:$direction:$distanceRatio")
            return "Swiped $direction"
        }
        override fun swipeCoords(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): String {
            calls.add("swipeCoords:$x1,$y1,$x2,$y2")
            return "Swiped"
        }
        override fun pressKey(key: String): String {
            calls.add("key:$key")
            return "Pressed $key"
        }
        override fun openApp(nameOrPackage: String): String {
            calls.add("openApp:$nameOrPackage")
            return "Opened $nameOrPackage"
        }
        override fun openUrl(url: String): String {
            calls.add("openUrl:$url")
            return "Opened $url"
        }
        override fun openSettingsPanel(panel: String): String {
            calls.add("settings:$panel")
            return "Opened $panel settings"
        }
        override fun openIntent(uri: String, packageName: String?): String {
            calls.add("intent:$uri:${packageName.orEmpty()}")
            return if (failIntent) "Failed to open intent '$uri'" else "Opened $uri"
        }
        override fun listApps(query: String?): List<SurfaceDriver.AppInfo> {
            if (query.isNullOrBlank()) return apps
            return apps.filter {
                it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true)
            }
        }
        override fun waitFor(ms: Long?, text: String?, packageName: String?): String {
            calls.add("wait:$ms:$text:$packageName")
            return "Waited"
        }
        override fun queryData(source: String, args: List<String>) = SurfaceDriver.DataQueryResult("[]\n")
    }

    private class FakeSandbox(
        private val driver: SurfaceDriver,
        private val failOnCommand: String? = null,
    ) : SandboxExecutor {
        val executed = mutableListOf<String>()

        override fun exec(command: String): SandboxExecutor.ExecResult {
            executed.add(command)
            if (failOnCommand != null && command.contains(failOnCommand)) {
                return SandboxExecutor.ExecResult("", "Element not found\n", 1)
            }
            val tokens = tokenize(command)
            return when (tokens.firstOrNull()) {
                "phone" -> PhoneCli.dispatchPhone(driver, tokens.drop(1))
                "data" -> PhoneCli.dispatchData(driver, tokens.drop(1))
                else -> SandboxExecutor.ExecResult("ok: $command\n")
            }
        }

        private fun tokenize(cmd: String): List<String> {
            val out = mutableListOf<String>()
            val cur = StringBuilder()
            var q: Char? = null
            for (ch in cmd) {
                when {
                    q != null -> if (ch == q) q = null else cur.append(ch)
                    ch == '"' || ch == '\'' -> q = ch
                    ch.isWhitespace() -> if (cur.isNotEmpty()) {
                        out.add(cur.toString())
                        cur.clear()
                    }
                    else -> cur.append(ch)
                }
            }
            if (cur.isNotEmpty()) out.add(cur.toString())
            return out
        }
    }

    @Test
    fun routesEverydayNavigationScrollSettingsAndDeepLinks() {
        val router = LocalShortcutRouter()
        val driver = FakeDriver()
        val sandbox = FakeSandbox(driver)

        val back = router.tryExecute("go back please.", driver, sandbox)
        assertTrue(back.handled)
        assertEquals("nav:back", back.routeLabel)

        val home = router.tryExecute("Go Home", driver, sandbox)
        assertTrue(home.handled)
        assertEquals("nav:home", home.routeLabel)

        val scrollDown = router.tryExecute("scroll down", driver, sandbox)
        assertTrue(scrollDown.handled)
        assertTrue(driver.calls.contains("swipe:up:0.55"))

        val scrollMore = router.tryExecute("a little more", driver, sandbox)
        assertTrue(scrollMore.handled)
        assertTrue(driver.calls.contains("swipe:up:0.35"))

        val displaySettings = router.tryExecute("open Display settings", driver, sandbox)
        assertTrue(displaySettings.handled)
        assertTrue(driver.calls.contains("settings:display"))

        val dateSettings = router.tryExecute("open date and time settings", driver, sandbox)
        assertTrue(dateSettings.handled)
        assertTrue(driver.calls.contains("settings:date"))

        val maps = router.tryExecute("open maps coffee near me", driver, sandbox)
        assertTrue(maps.handled)
        assertTrue(driver.calls.any { it.startsWith("intent:geo:0,0?q=coffee") && it.endsWith(":com.google.android.apps.maps") })

        val yt = router.tryExecute("open youtube lofi hip hop", driver, sandbox)
        assertTrue(yt.handled)
        assertTrue(driver.calls.any { it.contains("youtube.com/results?search_query=lofi") })

        val domain = router.tryExecute("open github.com/Chaitanya045/aato", driver, sandbox)
        assertTrue(domain.handled)
        assertTrue(driver.calls.any { it.startsWith("intent:https://github.com/Chaitanya045/aato:") })

        val app = router.tryExecute("open WhatsApp", driver, sandbox)
        assertTrue(app.handled)
        assertTrue(driver.calls.contains("openApp:com.whatsapp"))
    }

    @Test
    fun typeShortcutPreservesConjunctionsAndCurrencyWhileCompoundPromptsEscalateToLlm() {
        val router = LocalShortcutRouter()
        val driver = FakeDriver()
        val sandbox = FakeSandbox(driver)

        val typed = router.tryExecute("type hello and world for $50", driver, sandbox)
        assertTrue(typed.handled)
        assertTrue(driver.calls.contains("type:@focused:hello and world for $50:false"))

        assertNull(router.route("open settings and turn off bluetooth"))
        assertNull(router.route("scroll down then tap settings"))
        assertNull(router.route("how much did I spend on Swiggy this week?"))
        assertNull(router.route("open Chrome to search flights"))
    }

    @Test
    fun toggleRespectsExistingCheckedStateAndAvoidsDoubleFlip() {
        val router = LocalShortcutRouter()
        val wifiOff = SurfaceDriver.ElementInfo(
            ref = "@e4",
            className = "android.widget.Switch",
            text = "Wi-Fi",
            bounds = SurfaceDriver.Bounds(800, 300, 1000, 420),
            clickable = true,
            checkable = true,
            checked = false,
        )
        val driver = FakeDriver(elements = listOf(wifiOff))
        val sandbox = FakeSandbox(driver)

        val alreadyOff = router.tryExecute("turn off Wi-Fi", driver, sandbox)
        assertTrue(alreadyOff.handled)
        assertTrue(alreadyOff.title.contains("already off", ignoreCase = true))
        assertTrue(driver.calls.isEmpty())

        val turnOn = router.tryExecute("turn on Wi-Fi", driver, sandbox)
        assertTrue(turnOn.handled)
        assertEquals(listOf("tapRef:@e4:false"), driver.calls)
    }

    @Test
    fun toggleResolvesSameRowSwitchSiblingAndRefusesNonToggleRows() {
        val router = LocalShortcutRouter()
        val labelNode = SurfaceDriver.ElementInfo(
            ref = "@e10",
            className = "android.widget.TextView",
            text = "Dark theme",
            bounds = SurfaceDriver.Bounds(60, 800, 620, 880),
            clickable = false,
            checkable = false,
        )
        val switchNode = SurfaceDriver.ElementInfo(
            ref = "@e11",
            className = "android.widget.Switch",
            text = "",
            bounds = SurfaceDriver.Bounds(880, 810, 1020, 870),
            clickable = true,
            checkable = true,
            checked = false,
        )
        val submenuRow = SurfaceDriver.ElementInfo(
            ref = "@e20",
            className = "android.widget.TextView",
            text = "Network & internet",
            bounds = SurfaceDriver.Bounds(60, 400, 700, 480),
            clickable = true,
            checkable = false,
        )
        val driver = FakeDriver(elements = listOf(labelNode, switchNode, submenuRow))
        val sandbox = FakeSandbox(driver)

        val alreadyOff = router.tryExecute("turn off Dark theme", driver, sandbox)
        assertTrue(alreadyOff.handled)
        assertTrue(driver.calls.isEmpty())

        val turnOn = router.tryExecute("turn on Dark theme", driver, sandbox)
        assertTrue(turnOn.handled)
        assertEquals(listOf("tapRef:@e11:false"), driver.calls)

        val nonToggle = router.tryExecute("turn off Network & internet", driver, sandbox)
        assertFalse(nonToggle.handled)
        assertNotNull(nonToggle.fallbackReason)
    }

    @Test
    fun mixedCaseMacroSlotsPoliteSuffixesMultiSpacesAndZeroExitDriverFailuresWork() {
        val tmpDir = Files.createTempDirectory("aato-review-fixes").toFile()
        val store = MacroStore(File(tmpDir, "macros.json"))
        val driver = FakeDriver()
        val sandbox = FakeSandbox(driver)
        val router = LocalShortcutRouter()

        // Mixed-case slot preserves original casing of captured value.
        store.save(
            SavedMacro(
                id = "msg-contact",
                name = "Message Contact",
                triggers = listOf("note {contactName}"),
                commands = listOf("phone type @focused \"{contactName}\""),
            ),
        )
        val res = router.tryExecute("note Alice Smith please!", driver, sandbox, store)
        assertTrue(res.handled)
        assertTrue(sandbox.executed.last().contains("Alice Smith"))

        // Multi-space + polite suffix in open/maps/domain shortcuts.
        val mapsPolite = router.tryExecute("open   maps   Blue Bottle Coffee please!", driver, sandbox)
        assertTrue(mapsPolite.handled)
        assertTrue(driver.calls.last().contains("Blue+Bottle+Coffee"))
        assertFalse(driver.calls.last().contains("please"))

        val appPolite = router.tryExecute("open   The WhatsApp App please", driver, sandbox)
        assertTrue(appPolite.handled)
        assertEquals("openApp:com.whatsapp", driver.calls.last())

        // Zero-exit-code driver failure string ("Text not found: ...") triggers macro drift fallback!
        store.save(
            SavedMacro(
                id = "tap-missing",
                name = "Tap Missing",
                triggers = listOf("tap missing"),
                commands = listOf("phone tap_text GhostButton"),
            ),
        )
        val zeroExitFailureSandbox = object : SandboxExecutor {
            override fun exec(command: String) = SandboxExecutor.ExecResult("Text not found: GhostButton\n", "", 0)
        }
        val driftRes = router.tryExecute("tap missing", driver, zeroExitFailureSandbox, store)
        assertTrue(driftRes.matched)
        assertFalse(driftRes.handled)
        assertNotNull(driftRes.fallbackReason)
        assertEquals(0, store.get("tap-missing")?.runCount)
    }

    @Test
    fun validateDeepLinkBlocksUnsafeSchemesAndControlCharacters() {
        assertTrue(LocalShortcutRouter.validateDeepLink("https://example.com/path"))
        assertTrue(LocalShortcutRouter.validateDeepLink("geo:0,0?q=coffee"))
        assertTrue(LocalShortcutRouter.validateDeepLink("android.settings.DISPLAY_SETTINGS"))

        assertFalse(LocalShortcutRouter.validateDeepLink("javascript:alert(1)"))
        assertFalse(LocalShortcutRouter.validateDeepLink("file:///etc/passwd"))
        assertFalse(LocalShortcutRouter.validateDeepLink("intent:#Intent;end"))
        assertFalse(LocalShortcutRouter.validateDeepLink("https://example.com/a b"))
        assertFalse(LocalShortcutRouter.validateDeepLink("https://ex\u200Bample.com"))
        assertFalse(LocalShortcutRouter.validateDeepLink("android.settings.WIFI_SETTINGS;reboot"))
    }

    @Test
    fun macroStoreSavesReplaysParameterizedMacrosAndFallsBackOnDrift() {
        val tmpDir = Files.createTempDirectory("aato-macro-test").toFile()
        val store = MacroStore(File(tmpDir, "macros.json"))
        val driver = FakeDriver()
        val sandbox = FakeSandbox(driver)
        val router = LocalShortcutRouter()

        val saveRes = MacroCli.dispatch(
            store,
            sandbox,
            listOf(
                "save", "Display Check",
                "--trigger", "check display",
                "--cmd", "phone settings display",
                "--cmd", "phone scroll down",
                "--desc", "Opens display settings and scrolls down",
            ),
        )
        assertEquals(0, saveRes.exitCode)
        assertEquals(1, store.list().size)

        // Persist across store reload.
        val reloaded = MacroStore(File(tmpDir, "macros.json"))
        val replay = router.tryExecute("check display please!", driver, sandbox, reloaded)
        assertTrue(replay.handled)
        assertEquals("macro:display-check", replay.routeLabel)
        assertEquals(listOf("phone settings display", "phone scroll down"), sandbox.executed)
        assertEquals(1, reloaded.get("display-check")?.runCount)

        // Parameterized slot macro sanitizes unsafe shell chars.
        reloaded.save(
            SavedMacro(
                id = "yt-play",
                name = "YouTube Lookup",
                triggers = listOf("find {topic} on youtube"),
                commands = listOf("phone openurl https://www.youtube.com/results?search_query={topic}"),
            ),
        )
        val slotReplay = router.tryExecute("find jazz;rm -rf / on youtube", driver, sandbox, reloaded)
        assertTrue(slotReplay.handled)
        assertFalse(sandbox.executed.last().contains(";"))

        // Mid-macro drift falls back cleanly instead of pretending success.
        val driftingSandbox = FakeSandbox(driver, failOnCommand = "scroll down")
        val driftRes = router.tryExecute("check display", driver, driftingSandbox, reloaded)
        assertTrue(driftRes.matched)
        assertFalse(driftRes.handled)
        assertNotNull(driftRes.fallbackReason)

        // MemoryStore startup context surfaces saved macros.
        val memory = MemoryStore(tmpDir.toPath())
        val startup = memory.buildStartupContext()
        assertTrue(startup.contains("display-check"))
        assertTrue(startup.contains("Saved local macros"))
    }

    @Test
    fun benchmarkLocalShortcutAndMacroLatencyUnder20ms() {
        val tmpDir = Files.createTempDirectory("aato-bench-test").toFile()
        val store = MacroStore(File(tmpDir, "macros.json"))
        store.save(
            SavedMacro(
                id = "morning-routine",
                name = "Morning Routine",
                triggers = listOf("morning routine"),
                commands = listOf("phone settings display", "phone scroll down", "phone key back"),
            ),
        )
        val driver = FakeDriver()
        val sandbox = FakeSandbox(driver)
        val router = LocalShortcutRouter()
        val prompts = listOf(
            "scroll down",
            "go back",
            "go home",
            "open Display settings",
            "open maps coffee",
            "morning routine",
        )

        // Warmup JVM JIT before measuring.
        repeat(20) {
            for (p in prompts) router.tryExecute(p, driver, sandbox, store)
        }

        val samplesUs = mutableListOf<Double>()
        repeat(50) {
            for (p in prompts) {
                val t0 = System.nanoTime()
                val res = router.tryExecute(p, driver, sandbox, store)
                val dtUs = (System.nanoTime() - t0) / 1_000.0
                assertTrue("Expected local shortcut handled for '$p'", res.handled)
                samplesUs.add(dtUs)
            }
        }
        samplesUs.sort()
        val medianMs = samplesUs[samplesUs.size / 2] / 1_000.0
        val p95Ms = samplesUs[(samplesUs.size * 95) / 100] / 1_000.0
        println("PR1_BENCHMARK samples=${samplesUs.size} median_ms=${"%.3f".format(medianMs)} p95_ms=${"%.3f".format(p95Ms)} max_ms=${"%.3f".format(samplesUs.last() / 1_000.0)}")
        assertTrue("Expected median latency < 20ms, got ${medianMs}ms", medianMs < 20.0)
        assertTrue("Expected p95 latency < 20ms, got ${p95Ms}ms", p95Ms < 20.0)
    }
}
