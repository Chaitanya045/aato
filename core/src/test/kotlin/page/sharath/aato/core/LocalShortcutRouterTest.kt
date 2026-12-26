package page.sharath.aato.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalShortcutRouterTest {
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

    @Test
    fun routesEverydayNavigationScrollSettingsAndDeepLinks() {
        val router = LocalShortcutRouter()
        val driver = FakeDriver()

        val back = router.tryExecute("go back please.", driver)
        assertTrue(back.handled)
        assertEquals("nav:back", back.routeLabel)

        val home = router.tryExecute("Go Home", driver)
        assertTrue(home.handled)
        assertEquals("nav:home", home.routeLabel)

        val scrollDown = router.tryExecute("scroll down", driver)
        assertTrue(scrollDown.handled)
        assertTrue(driver.calls.contains("swipe:up:0.55"))

        val scrollMore = router.tryExecute("a little more", driver)
        assertTrue(scrollMore.handled)
        assertTrue(driver.calls.contains("swipe:up:0.35"))

        val displaySettings = router.tryExecute("open Display settings", driver)
        assertTrue(displaySettings.handled)
        assertTrue(driver.calls.contains("settings:display"))

        val dateSettings = router.tryExecute("open date and time settings", driver)
        assertTrue(dateSettings.handled)
        assertTrue(driver.calls.contains("settings:date"))

        val maps = router.tryExecute("open maps coffee near me", driver)
        assertTrue(maps.handled)
        assertTrue(driver.calls.any { it.startsWith("intent:geo:0,0?q=coffee") && it.endsWith(":com.google.android.apps.maps") })

        val yt = router.tryExecute("open youtube lofi hip hop", driver)
        assertTrue(yt.handled)
        assertTrue(driver.calls.any { it.contains("youtube.com/results?search_query=lofi") })

        val domain = router.tryExecute("open github.com/tnfssc/aato", driver)
        assertTrue(domain.handled)
        assertTrue(driver.calls.any { it.startsWith("intent:https://github.com/tnfssc/aato:") })

        val app = router.tryExecute("open WhatsApp", driver)
        assertTrue(app.handled)
        assertTrue(driver.calls.contains("openApp:com.whatsapp"))
    }

    @Test
    fun typeShortcutPreservesConjunctionsAndCurrencyWhileCompoundPromptsEscalateToLlm() {
        val router = LocalShortcutRouter()
        val driver = FakeDriver()

        val typed = router.tryExecute("type hello and world for $50", driver)
        assertTrue(typed.handled)
        assertTrue(driver.calls.contains("type:@focused:hello and world for $50:false"))

        assertNull(router.route("open settings and turn off bluetooth"))
        assertNull(router.route("scroll down then tap settings"))
        assertNull(router.route("how much did I spend on Swiggy this week?"))
        assertNull(router.route("open Chrome to search flights"))
    }

    @Test
    fun toggleRespectsExistingCheckedStateAndResolvesSameRowSwitchSibling() {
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

        val alreadyOff = router.tryExecute("turn off Dark theme", driver)
        assertTrue(alreadyOff.handled)
        assertTrue(driver.calls.isEmpty())

        val turnOn = router.tryExecute("turn on Dark theme", driver)
        assertTrue(turnOn.handled)
        assertEquals(listOf("tapRef:@e11:false"), driver.calls)

        val nonToggle = router.tryExecute("turn off Network & internet", driver)
        assertFalse(nonToggle.handled)
        assertNotNull(nonToggle.fallbackReason)
    }

    @Test
    fun politeSuffixesMultiSpacesAndDeepLinkValidationWork() {
        val router = LocalShortcutRouter()
        val driver = FakeDriver()

        val mapsPolite = router.tryExecute("open   maps   Blue Bottle Coffee please!", driver)
        assertTrue(mapsPolite.handled)
        assertTrue(driver.calls.last().contains("Blue+Bottle+Coffee"))
        assertFalse(driver.calls.last().contains("please"))

        val appPolite = router.tryExecute("open   The WhatsApp App please", driver)
        assertTrue(appPolite.handled)
        assertEquals("openApp:com.whatsapp", driver.calls.last())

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
    fun benchmarkLocalShortcutLatencyUnder20ms() {
        val driver = FakeDriver()
        val router = LocalShortcutRouter()
        val prompts = listOf(
            "scroll down",
            "go back",
            "go home",
            "open Display settings",
            "open maps coffee",
            "open WhatsApp",
        )

        repeat(20) {
            for (p in prompts) router.tryExecute(p, driver)
        }

        val samplesUs = mutableListOf<Double>()
        repeat(50) {
            for (p in prompts) {
                val t0 = System.nanoTime()
                val res = router.tryExecute(p, driver)
                val dtUs = (System.nanoTime() - t0) / 1_000.0
                assertTrue("Expected local shortcut handled for '$p'", res.handled)
                samplesUs.add(dtUs)
            }
        }
        samplesUs.sort()
        val medianMs = samplesUs[samplesUs.size / 2] / 1_000.0
        val p95Ms = samplesUs[(samplesUs.size * 95) / 100] / 1_000.0
        println("SHORTCUT_BENCHMARK samples=${samplesUs.size} median_ms=${"%.3f".format(medianMs)} p95_ms=${"%.3f".format(p95Ms)}")
        assertTrue("Expected median latency < 20ms, got ${medianMs}ms", medianMs < 20.0)
        assertTrue("Expected p95 latency < 20ms, got ${p95Ms}ms", p95Ms < 20.0)
    }
}
