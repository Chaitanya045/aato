package page.sharath.aato.core

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Pure-JVM deterministic local shortcut router (`<20ms`, `$0` LLM cost).
 *
 * Intercepts everyday single-step phone commands ("scroll down", "go back", "go home",
 * "open Display settings", verified app deep links, visible taps/toggles, typing) and
 * saved local macros before any cloud LLM call is attempted.
 */
class LocalShortcutRouter {
    @Volatile
    private var lastScrollDirection: String = "down"

    sealed class LocalAction {
        data class PressKey(val key: String) : LocalAction()
        data class Scroll(val direction: String, val distanceRatio: Float = 0.55f, val durationMs: Long = 300L) : LocalAction()
        data class Swipe(val direction: String, val distanceRatio: Float = 0.55f, val durationMs: Long = 300L) : LocalAction()
        data class OpenSettings(val panel: String, val displayName: String) : LocalAction()
        data class OpenDeepLink(val uri: String, val targetPackage: String? = null, val label: String) : LocalAction()
        data class OpenApp(val query: String) : LocalAction()
        data class TapVisible(val query: String) : LocalAction()
        data class ToggleVisible(val query: String, val desiredState: Boolean?) : LocalAction()
        data class TypeText(val text: String, val submit: Boolean = false) : LocalAction()
        data class RunMacro(val macro: SavedMacro, val slots: Map<String, String> = emptyMap()) : LocalAction()
        data class MacroCommand(val args: List<String>) : LocalAction()
    }

    data class ShortcutMatch(
        val action: LocalAction,
        val routeLabel: String,
        val summaryTitle: String,
    )

    data class ExecutionResult(
        val matched: Boolean,
        val handled: Boolean,
        val routeLabel: String = "",
        val title: String = "",
        val body: String = "",
        val commandsRun: List<String> = emptyList(),
        val durationMs: Long = 0L,
        val fallbackReason: String? = null,
    )

    companion object {
        private val INVISIBLE_CHARS = Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2060\\uFEFF]")
        private val COMMA_VERB_REGEX = Regex(",\\s*(open|launch|tap|click|press|scroll|swipe|type|search|find|send|turn|toggle|go|wait)\\b")
        private val DOMAIN_REGEX = Regex("^(?:www\\.)?[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z]{2,})(?:/[^\\s]*)?$", RegexOption.IGNORE_CASE)
        private val SETTINGS_ACTION_REGEX = Regex("^android\\.settings\\.[A-Z0-9_]+$")

        private val BACK_COMMANDS = setOf("back", "go back", "navigate back", "press back", "previous screen")
        private val HOME_COMMANDS = setOf("home", "go home", "go to home", "go to home screen", "home screen", "press home")
        private val RECENTS_COMMANDS = setOf("recents", "recent apps", "open recents", "show recent apps", "app switcher")
        private val NOTIFS_COMMANDS = setOf("notifications", "open notifications", "show notifications", "notification shade", "pull down notifications")

        private val SCROLL_MORE_COMMANDS = setOf(
            "a little more", "scroll a little more", "scroll more", "keep scrolling", "more", "again",
        )
        private val SMALL_SCROLL_TAILS = setOf("a little", "a bit", "slightly", "a little bit")
        private val NORMAL_SCROLL_TAILS = setOf("", "more", "further", "some more", "please")

        private val COMPOUND_SEPARATORS = listOf(" and ", " then ", " after ", "; ", " && ")
        private val QUESTION_OR_PLAN_PREFIXES = listOf(
            "how ", "what ", "why ", "when ", "where ", "who ", "can you check",
            "check my ", "summarize ", "compare ", "tell me ", "find me ", "read ",
        )

        private val SETTINGS_ALIASES: Map<String, Pair<String, String>> = linkedMapOf(
            "display" to ("display" to "Display settings"),
            "screen" to ("display" to "Display settings"),
            "brightness" to ("display" to "Display settings"),
            "wifi" to ("wifi" to "Wi-Fi settings"),
            "wi-fi" to ("wifi" to "Wi-Fi settings"),
            "wi fi" to ("wifi" to "Wi-Fi settings"),
            "internet" to ("wifi" to "Internet settings"),
            "bluetooth" to ("bluetooth" to "Bluetooth settings"),
            "bt" to ("bluetooth" to "Bluetooth settings"),
            "battery" to ("battery" to "Battery settings"),
            "power" to ("battery" to "Battery settings"),
            "location" to ("location" to "Location settings"),
            "gps" to ("location" to "Location settings"),
            "sound" to ("sound" to "Sound settings"),
            "volume" to ("sound" to "Sound settings"),
            "audio" to ("sound" to "Sound settings"),
            "notifications" to ("notif" to "Notification settings"),
            "notification" to ("notif" to "Notification settings"),
            "notif" to ("notif" to "Notification settings"),
            "apps" to ("apps" to "Apps settings"),
            "app" to ("apps" to "Apps settings"),
            "applications" to ("apps" to "Apps settings"),
            "storage" to ("storage" to "Storage settings"),
            "date" to ("date" to "Date & Time settings"),
            "date and time" to ("date" to "Date & Time settings"),
            "time" to ("date" to "Date & Time settings"),
            "language" to ("language" to "Language settings"),
            "languages" to ("language" to "Language settings"),
            "keyboard" to ("language" to "Keyboard & Language settings"),
            "about" to ("about" to "About phone"),
            "about phone" to ("about" to "About phone"),
            "about device" to ("about" to "About phone"),
            "developer" to ("developer" to "Developer options"),
            "developer options" to ("developer" to "Developer options"),
            "accessibility" to ("accessibility" to "Accessibility settings"),
            "network" to ("network" to "Mobile network settings"),
            "mobile network" to ("network" to "Mobile network settings"),
            "security" to ("security" to "Security settings"),
            "privacy" to ("privacy" to "Privacy settings"),
        )

        /**
         * Pure URI & deep-link syntax validation (no blocking popups or PII redaction).
         */
        fun validateDeepLink(rawUri: String): Boolean {
            val uri = rawUri.trim()
            if (uri.isEmpty() || uri.length > 2048) return false
            if (INVISIBLE_CHARS.containsMatchIn(uri)) return false
            if (uri.any { it.isISOControl() || it.isWhitespace() }) return false
            if (SETTINGS_ACTION_REGEX.matches(uri)) return true

            val colon = uri.indexOf(':')
            if (colon <= 0) return false
            val scheme = uri.substring(0, colon).lowercase(Locale.ROOT)
            val rest = uri.substring(colon + 1)
            return when (scheme) {
                "https", "http" -> hasValidHttpHost(rest)
                "geo", "mailto", "tel", "sms" -> rest.isNotEmpty()
                else -> false
            }
        }

        private fun hasValidHttpHost(afterScheme: String): Boolean {
            if (!afterScheme.startsWith("//")) return false
            val authorityAndPath = afterScheme.removePrefix("//")
            val authority = authorityAndPath.substringBefore('/').substringBefore('?').substringBefore('#')
            if (authority.isEmpty() || authority.contains('@')) return false
            val host = authority.substringBefore(':').lowercase(Locale.ROOT)
            if (host.isEmpty() || host.startsWith('.') || host.endsWith('.')) return false
            return host == "localhost" || host.contains('.')
        }

        private fun urlEncode(value: String): String =
            URLEncoder.encode(value.trim(), StandardCharsets.UTF_8.name())

        private fun tokenizeShellArgs(cmd: String): List<String> {
            val out = mutableListOf<String>()
            val cur = StringBuilder()
            var quote: Char? = null
            for (ch in cmd) {
                when {
                    quote != null -> if (ch == quote) quote = null else cur.append(ch)
                    ch == '\'' || ch == '"' -> quote = ch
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

    fun route(prompt: String, macroStore: MacroStore? = null): ShortcutMatch? {
        val rawTrimmed = prompt.trim()
        if (rawTrimmed.isEmpty() || rawTrimmed.contains('\n')) return null

        // Direct CLI macro management (`macro list`, `macro save ...`, `macro run ...`, `macro delete ...`).
        if (rawTrimmed.lowercase(Locale.ROOT).startsWith("macro ")) {
            val tokens = tokenizeShellArgs(rawTrimmed)
            if (tokens.size >= 2 && tokens[0].equals("macro", ignoreCase = true)) {
                return ShortcutMatch(
                    action = LocalAction.MacroCommand(tokens.drop(1)),
                    routeLabel = "macro_cli",
                    summaryTitle = "Macro ${tokens[1].lowercase(Locale.ROOT)}",
                )
            }
        }

        // 1. Saved macros run first so user-defined multi-step phrases replay locally at $0.
        if (macroStore != null) {
            val macroMatch = macroStore.matchPrompt(rawTrimmed)
            if (macroMatch != null) {
                return ShortcutMatch(
                    action = LocalAction.RunMacro(macroMatch.macro, macroMatch.slots),
                    routeLabel = "macro:${macroMatch.macro.id}",
                    summaryTitle = "Ran macro: ${macroMatch.macro.name}",
                )
            }
        }

        // 2. Typing runs before compound-conjunction bailout so "type hello and world" works.
        routeType(rawTrimmed)?.let { return it }

        val rawClean = MacroStore.cleanPromptCasePreserving(rawTrimmed)
        val cleaned = rawClean.lowercase(Locale.ROOT)
        if (cleaned.isEmpty()) return null

        // 3. Bail out to LLM on questions or multi-step compound prompts.
        if (isCompoundOrComplex(cleaned)) return null

        // 4. Built-in navigation shortcuts.
        if (cleaned in BACK_COMMANDS) {
            return ShortcutMatch(LocalAction.PressKey("back"), "nav:back", "Went back")
        }
        if (cleaned in HOME_COMMANDS) {
            return ShortcutMatch(LocalAction.PressKey("home"), "nav:home", "Went home")
        }
        if (cleaned in RECENTS_COMMANDS) {
            return ShortcutMatch(LocalAction.PressKey("recents"), "nav:recents", "Opened recent apps")
        }
        if (cleaned in NOTIFS_COMMANDS) {
            return ShortcutMatch(LocalAction.PressKey("notifications"), "nav:notifications", "Opened notifications")
        }

        // 5. Scroll & swipe shortcuts.
        routeScrollOrSwipe(cleaned)?.let { return it }

        // 6. Android Settings panels, verified deep links, and installed apps.
        routeSettingsOrOpen(cleaned, rawClean)?.let { return it }

        // 7. On-screen toggle & tap shortcuts.
        routeToggle(cleaned)?.let { return it }
        routeTap(cleaned)?.let { return it }

        return null
    }

    fun tryExecute(
        prompt: String,
        driver: SurfaceDriver,
        sandbox: SandboxExecutor,
        macroStore: MacroStore? = null,
    ): ExecutionResult {
        val startNs = System.nanoTime()
        val match = route(prompt, macroStore)
            ?: return ExecutionResult(matched = false, handled = false)

        val elapsedMs = { ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L) }

        return when (val action = match.action) {
            is LocalAction.MacroCommand -> {
                if (macroStore == null) {
                    return ExecutionResult(matched = true, handled = false, fallbackReason = "MacroStore unavailable")
                }
                val res = MacroCli.dispatch(macroStore, sandbox, action.args)
                val out = (res.stdout + res.stderr).trim()
                ExecutionResult(
                    matched = true,
                    handled = true,
                    routeLabel = match.routeLabel,
                    title = if (res.exitCode == 0) match.summaryTitle else "Macro error",
                    body = out.ifBlank { "Done." },
                    commandsRun = listOf(prompt.trim()),
                    durationMs = elapsedMs(),
                )
            }
            is LocalAction.RunMacro -> {
                val expanded = MacroStore.expandCommands(action.macro, action.slots)
                val outputs = mutableListOf<String>()
                val ran = mutableListOf<String>()
                for ((idx, cmd) in expanded.withIndex()) {
                    val res = sandbox.exec(cmd)
                    ran.add(cmd)
                    val trimmedOut = res.stdout.trim()
                    if (trimmedOut.isNotEmpty()) outputs.add(trimmedOut)
                    val driverFailed = MacroStore.isDriverFailureOutput(res.stdout)
                    if (res.exitCode != 0 || driverFailed) {
                        val detail = res.stderr.trim().ifBlank { trimmedOut.ifBlank { cmd } }
                        val reason = "Macro '${action.macro.name}' step ${idx + 1}/${expanded.size} failed: $detail"
                        return ExecutionResult(
                            matched = true,
                            handled = false,
                            routeLabel = match.routeLabel,
                            commandsRun = ran,
                            durationMs = elapsedMs(),
                            fallbackReason = reason,
                        )
                    }
                }
                macroStore?.recordRun(action.macro.id)
                val summary = if (outputs.isNotEmpty()) {
                    outputs.last().take(400)
                } else {
                    "Completed ${expanded.size} local step${if (expanded.size == 1) "" else "s"} with $0 LLM cost."
                }
                ExecutionResult(
                    matched = true,
                    handled = true,
                    routeLabel = match.routeLabel,
                    title = match.summaryTitle,
                    body = summary,
                    commandsRun = ran,
                    durationMs = elapsedMs(),
                )
            }
            is LocalAction.PressKey -> {
                val out = driver.pressKey(action.key)
                val ok = !MacroStore.isDriverFailureOutput(out)
                ExecutionResult(
                    matched = true,
                    handled = ok,
                    routeLabel = match.routeLabel,
                    title = match.summaryTitle,
                    body = out,
                    commandsRun = listOf("phone key ${action.key}"),
                    durationMs = elapsedMs(),
                    fallbackReason = if (ok) null else out,
                )
            }
            is LocalAction.Scroll -> {
                val swipeDir = scrollToSwipeDirection(action.direction)
                val out = driver.swipe(swipeDir, action.distanceRatio, action.durationMs)
                val ok = !MacroStore.isDriverFailureOutput(out)
                ExecutionResult(
                    matched = true,
                    handled = ok,
                    routeLabel = match.routeLabel,
                    title = match.summaryTitle,
                    body = out,
                    commandsRun = listOf("phone scroll ${action.direction}"),
                    durationMs = elapsedMs(),
                    fallbackReason = if (ok) null else out,
                )
            }
            is LocalAction.Swipe -> {
                val out = driver.swipe(action.direction, action.distanceRatio, action.durationMs)
                val ok = !MacroStore.isDriverFailureOutput(out)
                ExecutionResult(
                    matched = true,
                    handled = ok,
                    routeLabel = match.routeLabel,
                    title = match.summaryTitle,
                    body = out,
                    commandsRun = listOf("phone swipe ${action.direction}"),
                    durationMs = elapsedMs(),
                    fallbackReason = if (ok) null else out,
                )
            }
            is LocalAction.OpenSettings -> {
                val out = driver.openSettingsPanel(action.panel)
                val ok = !MacroStore.isDriverFailureOutput(out)
                ExecutionResult(
                    matched = true,
                    handled = ok,
                    routeLabel = match.routeLabel,
                    title = match.summaryTitle,
                    body = out,
                    commandsRun = listOf("phone settings ${action.panel}"),
                    durationMs = elapsedMs(),
                    fallbackReason = if (ok) null else out,
                )
            }
            is LocalAction.OpenDeepLink -> {
                if (!validateDeepLink(action.uri)) {
                    return ExecutionResult(
                        matched = true,
                        handled = false,
                        routeLabel = match.routeLabel,
                        durationMs = elapsedMs(),
                        fallbackReason = "Invalid deep link URI",
                    )
                }
                val out = driver.openIntent(action.uri, action.targetPackage)
                val ok = !MacroStore.isDriverFailureOutput(out)
                ExecutionResult(
                    matched = true,
                    handled = ok,
                    routeLabel = match.routeLabel,
                    title = match.summaryTitle,
                    body = out,
                    commandsRun = listOf("phone intent ${action.uri}" + (action.targetPackage?.let { " --pkg $it" } ?: "")),
                    durationMs = elapsedMs(),
                    fallbackReason = if (ok) null else out,
                )
            }
            is LocalAction.OpenApp -> {
                val apps = driver.listApps(action.query)
                if (apps.isEmpty()) {
                    return ExecutionResult(
                        matched = true,
                        handled = false,
                        routeLabel = match.routeLabel,
                        durationMs = elapsedMs(),
                        fallbackReason = "No installed app matched '${action.query}'",
                    )
                }
                val out = driver.openApp(apps.first().packageName)
                val ok = !MacroStore.isDriverFailureOutput(out)
                ExecutionResult(
                    matched = true,
                    handled = ok,
                    routeLabel = match.routeLabel,
                    title = "Opened ${apps.first().label}",
                    body = out,
                    commandsRun = listOf("phone open ${apps.first().packageName}"),
                    durationMs = elapsedMs(),
                    fallbackReason = if (ok) null else out,
                )
            }
            is LocalAction.ToggleVisible -> executeToggle(action, match, driver, elapsedMs)
            is LocalAction.TapVisible -> executeTapVisible(action, match, driver, elapsedMs)
            is LocalAction.TypeText -> {
                val out = driver.typeInto("@focused", action.text, clear = false, submit = action.submit)
                val ok = !MacroStore.isDriverFailureOutput(out)
                ExecutionResult(
                    matched = true,
                    handled = ok,
                    routeLabel = match.routeLabel,
                    title = match.summaryTitle,
                    body = out,
                    commandsRun = listOf("phone type @focused \"${action.text}\""),
                    durationMs = elapsedMs(),
                    fallbackReason = if (ok) null else out,
                )
            }
        }
    }

    private fun executeToggle(
        action: LocalAction.ToggleVisible,
        match: ShortcutMatch,
        driver: SurfaceDriver,
        elapsedMs: () -> Long,
    ): ExecutionResult {
        val snap = driver.snapshot(includeAll = false)
        if (snap.blockedByPolicy) {
            return ExecutionResult(matched = true, handled = false, routeLabel = match.routeLabel, durationMs = elapsedMs(), fallbackReason = snap.policyNotice)
        }
        val best = findBestElement(snap.elements, action.query, preferInteractive = true)
            ?: return ExecutionResult(
                matched = true,
                handled = false,
                routeLabel = match.routeLabel,
                durationMs = elapsedMs(),
                fallbackReason = "No visible toggle matching '${action.query}'",
            )
        val checkableTarget = if (best.checkable) {
            best
        } else {
            findSameRowCheckableSibling(snap.elements, best)
        }
        if (action.desiredState != null && checkableTarget == null) {
            return ExecutionResult(
                matched = true,
                handled = false,
                routeLabel = match.routeLabel,
                durationMs = elapsedMs(),
                fallbackReason = "Matched '${elementLabel(best)}' has no checkable switch state on screen",
            )
        }
        val tapTarget = checkableTarget ?: best
        if (action.desiredState != null && tapTarget.checkable && tapTarget.checked == action.desiredState) {
            val stateWord = if (action.desiredState) "on" else "off"
            return ExecutionResult(
                matched = true,
                handled = true,
                routeLabel = match.routeLabel,
                title = "${action.query} is already $stateWord",
                body = "${elementLabel(best).ifBlank { action.query }} is already $stateWord.",
                commandsRun = emptyList(),
                durationMs = elapsedMs(),
            )
        }
        val out = driver.tapRef(tapTarget.ref)
        val ok = !MacroStore.isDriverFailureOutput(out)
        return ExecutionResult(
            matched = true,
            handled = ok,
            routeLabel = match.routeLabel,
            title = match.summaryTitle,
            body = out,
            commandsRun = listOf("phone tap ${tapTarget.ref}"),
            durationMs = elapsedMs(),
            fallbackReason = if (ok) null else out,
        )
    }

    private fun findSameRowCheckableSibling(
        elements: List<SurfaceDriver.ElementInfo>,
        anchor: SurfaceDriver.ElementInfo,
    ): SurfaceDriver.ElementInfo? {
        val aTop = anchor.bounds.top
        val aBottom = anchor.bounds.bottom
        val aCenterY = anchor.bounds.centerY
        return elements
            .filter { el ->
                if (!el.checkable || el.ref == anchor.ref) return@filter false
                val overlapsVertically = minOf(aBottom, el.bounds.bottom) > maxOf(aTop, el.bounds.top)
                val maxBand = maxOf(anchor.bounds.height, el.bounds.height, 96)
                overlapsVertically && kotlin.math.abs(el.bounds.centerY - aCenterY) <= maxBand
            }
            .minByOrNull { kotlin.math.abs(it.bounds.centerY - aCenterY) }
    }

    private fun executeTapVisible(
        action: LocalAction.TapVisible,
        match: ShortcutMatch,
        driver: SurfaceDriver,
        elapsedMs: () -> Long,
    ): ExecutionResult {
        val snap = driver.snapshot(includeAll = false)
        if (snap.blockedByPolicy) {
            return ExecutionResult(matched = true, handled = false, routeLabel = match.routeLabel, durationMs = elapsedMs(), fallbackReason = snap.policyNotice)
        }
        val best = findBestElement(snap.elements, action.query, preferInteractive = true)
            ?: return ExecutionResult(
                matched = true,
                handled = false,
                routeLabel = match.routeLabel,
                durationMs = elapsedMs(),
                fallbackReason = "No visible element matching '${action.query}'",
            )
        val out = driver.tapRef(best.ref)
        val ok = !MacroStore.isDriverFailureOutput(out)
        return ExecutionResult(
            matched = true,
            handled = ok,
            routeLabel = match.routeLabel,
            title = "Tapped ${elementLabel(best).ifBlank { best.ref }}",
            body = out,
            commandsRun = listOf("phone tap ${best.ref}"),
            durationMs = elapsedMs(),
            fallbackReason = if (ok) null else out,
        )
    }

    private fun isCompoundOrComplex(cleaned: String): Boolean {
        if (QUESTION_OR_PLAN_PREFIXES.any { cleaned.startsWith(it) }) return true
        // Allow "date and time settings" even though it contains " and ".
        val withoutSafeAnd = cleaned.replace("date and time", "datetime")
        if (COMPOUND_SEPARATORS.any { withoutSafeAnd.contains(it) }) return true
        if (COMMA_VERB_REGEX.containsMatchIn(withoutSafeAnd)) return true
        return false
    }

    private fun routeType(rawTrimmed: String): ShortcutMatch? {
        val lower = rawTrimmed.lowercase(Locale.ROOT)
        val payload = when {
            lower.startsWith("type ") -> rawTrimmed.substring(5)
            lower.startsWith("enter text ") -> rawTrimmed.substring(11)
            else -> return null
        }.trim()
        if (payload.isEmpty()) return null
        val unquoted = if (payload.length >= 2 && ((payload.startsWith("\"") && payload.endsWith("\"")) || (payload.startsWith("'") && payload.endsWith("'")))) {
            payload.substring(1, payload.length - 1)
        } else {
            payload
        }
        if (unquoted.isEmpty()) return null
        return ShortcutMatch(
            action = LocalAction.TypeText(unquoted),
            routeLabel = "input:type",
            summaryTitle = "Typed text",
        )
    }

    private fun routeScrollOrSwipe(cleaned: String): ShortcutMatch? {
        if (cleaned in SCROLL_MORE_COMMANDS) {
            val dir = lastScrollDirection
            return ShortcutMatch(
                action = LocalAction.Scroll(dir, distanceRatio = 0.35f, durationMs = 260L),
                routeLabel = "scroll:$dir:more",
                summaryTitle = "Scrolled $dir",
            )
        }
        if (cleaned == "page down") {
            lastScrollDirection = "down"
            return ShortcutMatch(LocalAction.Scroll("down", 0.72f, 340L), "scroll:down:page", "Scrolled down")
        }
        if (cleaned == "page up") {
            lastScrollDirection = "up"
            return ShortcutMatch(LocalAction.Scroll("up", 0.72f, 340L), "scroll:up:page", "Scrolled up")
        }
        for (dir in listOf("down", "up", "left", "right")) {
            val scrollPrefix = "scroll $dir"
            if (cleaned == scrollPrefix || cleaned.startsWith("$scrollPrefix ")) {
                val tail = cleaned.removePrefix(scrollPrefix).trim()
                val ratio = when (tail) {
                    in SMALL_SCROLL_TAILS -> 0.35f
                    in NORMAL_SCROLL_TAILS -> 0.55f
                    else -> return null
                }
                lastScrollDirection = dir
                return ShortcutMatch(
                    action = LocalAction.Scroll(dir, distanceRatio = ratio, durationMs = 300L),
                    routeLabel = "scroll:$dir",
                    summaryTitle = "Scrolled $dir",
                )
            }
            val swipePrefix = "swipe $dir"
            if (cleaned == swipePrefix || cleaned.startsWith("$swipePrefix ")) {
                val tail = cleaned.removePrefix(swipePrefix).trim()
                val ratio = when (tail) {
                    in SMALL_SCROLL_TAILS -> 0.35f
                    in NORMAL_SCROLL_TAILS -> 0.55f
                    else -> return null
                }
                return ShortcutMatch(
                    action = LocalAction.Swipe(dir, distanceRatio = ratio, durationMs = 300L),
                    routeLabel = "swipe:$dir",
                    summaryTitle = "Swiped $dir",
                )
            }
        }
        return null
    }

    private fun routeSettingsOrOpen(cleaned: String, rawClean: String): ShortcutMatch? {
        // Explicit settings phrases without "open", e.g. "display settings", "wifi settings", "about phone".
        matchSettingsPhrase(cleaned)?.let { return it }

        // Maps / directions deep links.
        val mapsQuery = when {
            cleaned.startsWith("open maps ") -> rawClean.substring("open maps ".length).trim()
            cleaned.startsWith("search maps for ") -> rawClean.substring("search maps for ".length).trim()
            cleaned.startsWith("directions to ") -> rawClean.substring("directions to ".length).trim()
            cleaned.startsWith("navigate to ") -> rawClean.substring("navigate to ".length).trim()
            else -> null
        }
        if (!mapsQuery.isNullOrEmpty()) {
            val uri = "geo:0,0?q=${urlEncode(mapsQuery)}"
            return ShortcutMatch(
                action = LocalAction.OpenDeepLink(uri, "com.google.android.apps.maps", "Maps: $mapsQuery"),
                routeLabel = "deeplink:maps",
                summaryTitle = "Opened Maps for $mapsQuery",
            )
        }

        // YouTube search deep links.
        val ytQuery = when {
            cleaned.startsWith("open youtube ") -> rawClean.substring("open youtube ".length).trim()
            cleaned.startsWith("search youtube for ") -> rawClean.substring("search youtube for ".length).trim()
            cleaned.startsWith("search youtube ") -> rawClean.substring("search youtube ".length).trim()
            else -> null
        }
        if (!ytQuery.isNullOrEmpty()) {
            val uri = "https://www.youtube.com/results?search_query=${urlEncode(ytQuery)}"
            return ShortcutMatch(
                action = LocalAction.OpenDeepLink(uri, "com.google.android.youtube", "YouTube: $ytQuery"),
                routeLabel = "deeplink:youtube",
                summaryTitle = "Searched YouTube for $ytQuery",
            )
        }

        val targetRaw = when {
            cleaned.startsWith("open ") -> rawClean.substring("open ".length).trim()
            cleaned.startsWith("launch ") -> rawClean.substring("launch ".length).trim()
            cleaned.startsWith("start ") -> rawClean.substring("start ".length).trim()
            else -> return null
        }
        if (targetRaw.isEmpty()) return null

        val targetLower = targetRaw.lowercase(Locale.ROOT)

        // Settings panel inside "open <...>".
        if (targetLower == "settings") {
            return ShortcutMatch(LocalAction.OpenSettings("settings", "Settings"), "settings:main", "Opened Settings")
        }
        matchSettingsPhrase(targetLower)?.let { return it }

        // Direct HTTP/HTTPS URL or domain name.
        if (targetRaw.startsWith("https://", ignoreCase = true) || targetRaw.startsWith("http://", ignoreCase = true)) {
            if (validateDeepLink(targetRaw)) {
                return ShortcutMatch(
                    action = LocalAction.OpenDeepLink(targetRaw, null, targetRaw),
                    routeLabel = "deeplink:url",
                    summaryTitle = "Opened URL",
                )
            }
            return null
        }
        if (DOMAIN_REGEX.matches(targetRaw)) {
            val uri = "https://$targetRaw"
            if (validateDeepLink(uri)) {
                return ShortcutMatch(
                    action = LocalAction.OpenDeepLink(uri, null, targetRaw),
                    routeLabel = "deeplink:domain",
                    summaryTitle = "Opened $targetRaw",
                )
            }
        }

        // Reject multi-word task intents like "open chrome and search..." or "open gmail to send...".
        if (targetLower.contains(" to ") || targetLower.contains(" for ") || targetLower.contains(" with ")) {
            return null
        }
        var appQuery = targetRaw
        if (appQuery.lowercase(Locale.ROOT).startsWith("the ")) {
            appQuery = appQuery.substring(4).trim()
        }
        if (appQuery.lowercase(Locale.ROOT).endsWith(" app") && appQuery.length > 4) {
            appQuery = appQuery.substring(0, appQuery.length - 4).trim()
        }
        if (appQuery.isEmpty() || appQuery.split(' ').size > 4) return null
        return ShortcutMatch(
            action = LocalAction.OpenApp(appQuery),
            routeLabel = "app:open",
            summaryTitle = "Opened $appQuery",
        )
    }

    private fun matchSettingsPhrase(phrase: String): ShortcutMatch? {
        val cleaned = phrase.removePrefix("the ").trim()
        if (cleaned == "about phone" || cleaned == "about device" || cleaned == "developer options") {
            val (panel, title) = SETTINGS_ALIASES[cleaned] ?: return null
            return ShortcutMatch(LocalAction.OpenSettings(panel, title), "settings:$panel", "Opened $title")
        }
        val stripped = when {
            cleaned.endsWith(" settings") -> cleaned.removeSuffix(" settings").trim()
            cleaned.endsWith(" setting") -> cleaned.removeSuffix(" setting").trim()
            cleaned.startsWith("settings ") -> cleaned.removePrefix("settings ").trim()
            else -> return null
        }
        val (panel, title) = SETTINGS_ALIASES[stripped] ?: return null
        return ShortcutMatch(
            action = LocalAction.OpenSettings(panel, title),
            routeLabel = "settings:$panel",
            summaryTitle = "Opened $title",
        )
    }

    private fun routeToggle(cleaned: String): ShortcutMatch? {
        val (desired, target) = when {
            cleaned.startsWith("turn on ") -> true to cleaned.removePrefix("turn on ")
            cleaned.startsWith("enable ") -> true to cleaned.removePrefix("enable ")
            cleaned.startsWith("turn off ") -> false to cleaned.removePrefix("turn off ")
            cleaned.startsWith("disable ") -> false to cleaned.removePrefix("disable ")
            cleaned.startsWith("toggle ") -> null to cleaned.removePrefix("toggle ")
            else -> return null
        }
        val cleanTarget = stripTargetNoise(target)
        if (cleanTarget.isEmpty() || cleanTarget.split(' ').size > 5) return null
        val verb = when (desired) {
            true -> "Turned on"
            false -> "Turned off"
            null -> "Toggled"
        }
        return ShortcutMatch(
            action = LocalAction.ToggleVisible(cleanTarget, desired),
            routeLabel = "ui:toggle",
            summaryTitle = "$verb $cleanTarget",
        )
    }

    private fun routeTap(cleaned: String): ShortcutMatch? {
        val target = when {
            cleaned.startsWith("tap on ") -> cleaned.removePrefix("tap on ")
            cleaned.startsWith("tap ") -> cleaned.removePrefix("tap ")
            cleaned.startsWith("click on ") -> cleaned.removePrefix("click on ")
            cleaned.startsWith("click ") -> cleaned.removePrefix("click ")
            cleaned.startsWith("press ") -> cleaned.removePrefix("press ")
            else -> return null
        }
        val cleanTarget = stripTargetNoise(target)
        if (cleanTarget.isEmpty() || cleanTarget.split(' ').size > 5) return null
        return ShortcutMatch(
            action = LocalAction.TapVisible(cleanTarget),
            routeLabel = "ui:tap",
            summaryTitle = "Tapped $cleanTarget",
        )
    }

    private fun stripTargetNoise(raw: String): String {
        var s = raw.trim()
        for (prefix in listOf("on the ", "the ", "on ")) {
            if (s.startsWith(prefix)) s = s.removePrefix(prefix).trim()
        }
        for (suffix in listOf(" button", " icon", " tab", " switch", " toggle")) {
            if (s.endsWith(suffix) && s.length > suffix.length) {
                s = s.removeSuffix(suffix).trim()
            }
        }
        return s
    }

    private fun scrollToSwipeDirection(scrollDir: String): String = when (scrollDir.lowercase(Locale.ROOT)) {
        "down" -> "up"
        "up" -> "down"
        "right" -> "left"
        "left" -> "right"
        else -> scrollDir
    }

    private fun elementLabel(e: SurfaceDriver.ElementInfo): String =
        e.text.ifBlank { e.contentDesc }.trim()

    private fun findBestElement(
        elements: List<SurfaceDriver.ElementInfo>,
        query: String,
        preferInteractive: Boolean,
    ): SurfaceDriver.ElementInfo? {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return null
        val qTokens = q.split(' ').filter { it.isNotBlank() }

        var best: Pair<Int, SurfaceDriver.ElementInfo>? = null
        for (el in elements) {
            val text = el.text.trim().lowercase(Locale.ROOT)
            val desc = el.contentDesc.trim().lowercase(Locale.ROOT)
            val combined = listOf(text, desc).filter { it.isNotEmpty() }.joinToString(" ")
            if (combined.isEmpty()) continue

            val baseScore = when {
                text == q || desc == q -> 100
                text.startsWith(q) || desc.startsWith(q) -> 85
                text.length >= 3 && q.startsWith(text) -> 75
                desc.length >= 3 && q.startsWith(desc) -> 75
                combined.contains(q) -> 70
                qTokens.size > 1 && qTokens.all { combined.contains(it) } -> 60
                else -> 0
            }
            if (baseScore == 0) continue
            val isInteractive = el.clickable || el.checkable || el.editable
            val bonus = if (preferInteractive && isInteractive) 12 else 0
            val total = baseScore + bonus
            if (best == null || total > best.first || (total == best.first && combined.length < elementLabel(best.second).length)) {
                best = total to el
            }
        }
        return best?.second
    }
}
