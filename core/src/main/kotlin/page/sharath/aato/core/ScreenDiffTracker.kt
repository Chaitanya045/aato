package page.sharath.aato.core

import java.util.Locale

/**
 * Tracks consecutive UI snapshots within an [AgentSession] turn to emit:
 * - Immediate no-op warnings on the first failed UI-mutating action (saving 1–2 wasted turns)
 * - Directed-edge navigation loop detection (`A -> B -> A -> B` or `A -> B -> C -> A -> B`)
 *   without false-triggering on single Back (`A -> B -> A`) or hub-and-spoke browsing (`A -> B -> A -> C -> A`)
 * - Compact 1-line deterministic screen-change summaries (<160 chars, $0, <1ms)
 */
class ScreenDiffTracker {
    private data class ParsedElement(
        val key: String,
        val normalizedLine: String,
        val label: String,
    )

    private data class ParsedSnapshot(
        val hash: Int,
        val appHeader: String,
        val elements: List<ParsedElement>,
        val truncated: Boolean = false,
    )

    private fun snapshotsEquivalent(prev: ParsedSnapshot, curr: ParsedSnapshot): Boolean {
        if (prev.hash == curr.hash) return true
        if (!prev.truncated && !curr.truncated) return false
        if (prev.appHeader != curr.appHeader) return false
        val common = minOf(prev.elements.size, curr.elements.size)
        if (common == 0) return prev.elements.isEmpty() && curr.elements.isEmpty()
        for (i in 0 until common) {
            if (prev.elements[i].normalizedLine != curr.elements[i].normalizedLine) return false
        }
        return true
    }

    private data class Edge(val fromHash: Int, val toHash: Int)

    private var lastSnapshot: ParsedSnapshot? = null
    private var stagnantStreak: Int = 0
    private var pendingMutationCmd: String? = null
    private val recentEdges = ArrayList<Edge>(RECENT_EDGE_WINDOW + 1)

    /**
     * Seeds the initial baseline snapshot (e.g. from Turn-1 bootstrap) so a Step-1 no-op
     * UI mutation is detected immediately without requiring an extra `phone snap`.
     */
    fun seedBaselineSnapshot(snapshotText: String) {
        if (lastSnapshot != null) return
        if (snapshotText.contains(BLOCKED_BY_POLICY_MARKER)) return
        val parsed = parseSnapshotOrNull(snapshotText) ?: return
        lastSnapshot = parsed
        stagnantStreak = 0
    }

    /**
     * Clears any pending UI mutation after a failed non-zero command that did not emit a new snapshot.
     */
    fun clearPendingMutation() {
        pendingMutationCmd = null
    }

    /**
     * Syncs tracker baseline to the fresh popup snapshot emitted on `[MID_CHAIN_ABORT]` (`exitCode == 2`)
     * without falsely reporting a no-op or oscillation.
     */
    fun observeMidChainAbort(output: String): String {
        pendingMutationCmd = null
        if (output.contains(BLOCKED_BY_POLICY_MARKER)) return ""
        val curr = parseSnapshotOrNull(output) ?: return ""
        val prev = lastSnapshot
        lastSnapshot = curr
        stagnantStreak = 0
        if (prev == null || prev.hash == curr.hash) return ""
        val diffLine = buildChangeSummary(prev, curr)
        return if (diffLine.isNotEmpty()) "\n\n$diffLine" else ""
    }

    /**
     * Unified entry point for any successful (`exitCode == 0`) `sh` command output.
     * Quote-aware segment analysis handles single commands, `&&`/`;` chains, and split
     * `phone tap` -> `phone snap` sequences without corrupting state on non-snapshot output.
     */
    fun observeShOutput(command: String, output: String): String {
        val segments = splitShellSegments(command)
        var lastSnapIdx = -1
        for (idx in segments.indices) {
            if (!segments[idx].pipedOut && isSnapshotProducingSegment(segments[idx].text)) {
                lastSnapIdx = idx
            }
        }

        var mutBeforeOrAtSnap: String? = null
        var trailingMutAfterSnap: String? = null
        for (idx in segments.indices) {
            val seg = segments[idx].text
            if (!isUiMutatingSegment(seg)) continue
            if (lastSnapIdx >= 0 && idx <= lastSnapIdx) {
                mutBeforeOrAtSnap = seg
            } else {
                trailingMutAfterSnap = seg
            }
        }

        if (lastSnapIdx < 0) {
            if (trailingMutAfterSnap != null) {
                pendingMutationCmd = trailingMutAfterSnap
            }
            return ""
        }

        if (output.contains(BLOCKED_BY_POLICY_MARKER)) {
            pendingMutationCmd = trailingMutAfterSnap
            return ""
        }

        val curr = parseSnapshotOrNull(output) ?: run {
            if (trailingMutAfterSnap != null) {
                pendingMutationCmd = trailingMutAfterSnap
            }
            return ""
        }

        val triggerMutation = mutBeforeOrAtSnap ?: pendingMutationCmd
        pendingMutationCmd = trailingMutAfterSnap

        val prev = lastSnapshot
        if (prev == null) {
            lastSnapshot = curr
            stagnantStreak = 0
            return ""
        }

        if (snapshotsEquivalent(prev, curr)) {
            stagnantStreak++
            if (triggerMutation != null) {
                val cmdShort = triggerMutation.take(64)
                return if (stagnantStreak == 1) {
                    "\n\n[Screen diff: NO CHANGE — Screen snapshot was identical after '$cmdShort'. " +
                        "Target may be disabled, obscured, or non-clickable via tap; try `phone click @eN`, " +
                        "`phone screenshot` + normalized 0..1000 coords, `phone tap_text`, or scroll the inner list.]"
                } else {
                    "\n\n[Harness note: Screen snapshot was identical ($stagnantStreak consecutive unchanged checks after '$cmdShort'). " +
                        "Stop repeating this action and change strategy now (`phone screenshot`, `phone click @eN`, different control, or `ask`).]"
                }
            }
            if (stagnantStreak >= 2) {
                stagnantStreak = 0
                return "\n\n[Harness note: Screen snapshot was identical across consecutive checks. " +
                    "If your previous tap/scroll had no effect, switch approach: try `phone screenshot` + normalized 0..1000 coords, " +
                    "`phone click @eN`, `phone tap_text`, or scroll the inner list.]"
            }
            return ""
        }

        // Screen changed: detect repeated directed transition edge (prev -> curr) within recent window
        stagnantStreak = 0
        val edge = Edge(prev.hash, curr.hash)
        val priorEdgeCount = recentEdges.count { it == edge }
        val isOscillation = priorEdgeCount >= 1
        pushEdge(edge)

        val diffLine = buildChangeSummary(prev, curr)
        lastSnapshot = curr

        val sb = StringBuilder()
        if (diffLine.isNotEmpty()) {
            sb.append("\n\n").append(diffLine)
        }
        if (isOscillation) {
            sb.append(
                "\n\n[Harness note: Navigation loop detected — repeated an earlier screen transition. " +
                    "Do not repeat the same back-and-forth path; try a different control, scroll, " +
                    "`phone screenshot`, or `ask` the user.]"
            )
        }
        return sb.toString()
    }

    private fun pushEdge(edge: Edge) {
        if (recentEdges.size >= RECENT_EDGE_WINDOW) {
            recentEdges.removeAt(0)
        }
        recentEdges.add(edge)
    }

    private fun indexElements(elements: List<ParsedElement>): LinkedHashMap<String, ParsedElement> {
        val counts = HashMap<String, Int>(elements.size)
        val out = LinkedHashMap<String, ParsedElement>(elements.size)
        for (e in elements) {
            val n = (counts[e.key] ?: 0) + 1
            counts[e.key] = n
            val uniqueKey = if (n == 1) e.key else "${e.key}#$n"
            out[uniqueKey] = e
        }
        return out
    }

    private fun buildChangeSummary(prev: ParsedSnapshot, curr: ParsedSnapshot): String {
        val prevMap = indexElements(prev.elements)
        val currMap = indexElements(curr.elements)

        val added = ArrayList<ParsedElement>()
        val updated = ArrayList<ParsedElement>()
        for ((k, ce) in currMap) {
            val pe = prevMap[k]
            if (pe == null) {
                added.add(ce)
            } else if (pe.normalizedLine != ce.normalizedLine) {
                updated.add(ce)
            }
        }
        var removedCount = 0
        for (k in prevMap.keys) {
            if (k !in currMap) removedCount++
        }

        if (prev.appHeader.isNotEmpty() && curr.appHeader.isNotEmpty() && prev.appHeader != curr.appHeader) {
            return "[Screen diff: app changed ${prev.appHeader} -> ${curr.appHeader} (+${added.size}/-$removedCount items)]"
        }
        if (added.isNotEmpty() || removedCount > 0) {
            val notable = added
                .map { it.label }
                .filter { it.isNotBlank() }
                .distinct()
                .take(3)
                .joinToString(", ") { "\"${it.take(28)}\"" }
            val suffix = if (notable.isNotEmpty()) " | added: $notable" else ""
            return "[Screen diff: +${added.size}/-$removedCount items$suffix]".take(MAX_DIFF_LINE_CHARS)
        }
        if (updated.isNotEmpty()) {
            val notable = updated
                .map { it.label.ifBlank { it.key } }
                .distinct()
                .take(2)
                .joinToString(", ") { "\"${it.take(32)}\"" }
            return "[Screen diff: updated $notable]".take(MAX_DIFF_LINE_CHARS)
        }
        return "[Screen diff: screen updated]"
    }

    private fun parseSnapshotOrNull(output: String): ParsedSnapshot? {
        val lastOpenTag = output.lastIndexOf("<untrusted_screen_data")
        val screenSlice = if (lastOpenTag >= 0) {
            val closeTag = output.indexOf("</untrusted_screen_data>", startIndex = lastOpenTag)
            if (closeTag < 0) return null
            val appIdx = output.lastIndexOf("App:", startIndex = lastOpenTag)
            val sliceStart = if (appIdx >= 0 && lastOpenTag - appIdx <= 256) appIdx else lastOpenTag
            val sliceEnd = closeTag + "</untrusted_screen_data>".length
            output.substring(sliceStart, sliceEnd)
        } else {
            // Support synthetic plain-text snapshots (e.g. unit tests) only if they contain @eN element lines
            val hasRefLines = output.lineSequence().any { REF_PREFIX_REGEX.containsMatchIn(it.trimStart()) }
            if (!hasRefLines) return null
            output
        }

        val normalized = screenSlice
            .replace(ELAPSED_MS_REGEX, "")
            .replace(CLOCK_TIME_REGEX, "")
            .lineSequence()
            .map { it.trimEnd() }
            .joinToString("\n")
            .trim()
        if (normalized.isEmpty()) return null

        var appHeader = ""
        var truncated = false
        val elements = ArrayList<ParsedElement>()
        val canonicalLines = StringBuilder()
        for (rawLine in normalized.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (TRUNCATION_LINE_REGEX.matches(line)) {
                truncated = true
                continue
            }
            if (appHeader.isEmpty() && line.startsWith("App:")) {
                appHeader = line.removePrefix("App:").substringBefore("·").substringBefore("[").trim().take(48)
                canonicalLines.append(line).append('\n')
                continue
            }
            if (!REF_PREFIX_REGEX.containsMatchIn(line)) {
                canonicalLines.append(line).append('\n')
                continue
            }
            canonicalLines.append(line).append('\n')
            val withoutRef = REF_PREFIX_REGEX.replaceFirst(line, "")
            val viewId = TRAILING_VIEW_ID_REGEX.find(withoutRef)?.groupValues?.getOrNull(1).orEmpty()
            val label = extractLabel(withoutRef)
            val key = when {
                viewId.isNotEmpty() && label.isNotEmpty() -> "$viewId|$label"
                label.isNotEmpty() -> label
                viewId.isNotEmpty() -> viewId
                else -> withoutRef.replace(COORDS_REGEX, "").trim()
            }
            elements.add(ParsedElement(key = key, normalizedLine = withoutRef, label = label))
        }
        return ParsedSnapshot(
            hash = canonicalLines.toString().hashCode(),
            appHeader = appHeader,
            elements = elements,
            truncated = truncated,
        )
    }

    private fun extractLabel(withoutRef: String): String {
        val qStart = withoutRef.indexOf('"')
        if (qStart >= 0) {
            // Anchor closing quote before ` @(` (ElementInfo.toCompactLine format) or trailing coords/viewId,
            // preserving any unescaped inner double quotes inside element text.
            val beforeCoords = withoutRef.lastIndexOf("\" @(")
            val qEnd = when {
                beforeCoords > qStart -> beforeCoords
                else -> {
                    val lastQ = withoutRef.lastIndexOf('"')
                    if (lastQ > qStart) lastQ else -1
                }
            }
            if (qEnd > qStart) return withoutRef.substring(qStart + 1, qEnd).trim()
        }
        val cleaned = withoutRef
            .replace(TRAILING_VIEW_ID_REGEX, "")
            .replace(COORDS_REGEX, "")
            .replace(BRACKET_TAG_REGEX, "")
            .trim()
        return cleaned.take(48)
    }

    companion object {
        private const val RECENT_EDGE_WINDOW = 8
        private const val MAX_DIFF_LINE_CHARS = 160
        private const val BLOCKED_BY_POLICY_MARKER = "[BLOCKED_BY_POLICY]"

        private val ELAPSED_MS_REGEX = Regex("\\s*\\(\\d+(?:\\.\\d+)?ms\\)")
        private val TRUNCATION_LINE_REGEX = Regex("^\\(\\.\\.\\. \\+\\d+ more elements;.*\\)$")
        private val CLOCK_TIME_REGEX = Regex("\\b\\d{1,2}:\\d{2}(?::\\d{2})?\\b")
        private val REF_PREFIX_REGEX = Regex("^@e\\d+\\s+")
        private val COORDS_REGEX = Regex("@?\\(\\d+,\\d+\\)")
        private val TRAILING_VIEW_ID_REGEX = Regex("\\s(#[A-Za-z0-9_.:-]+)$")
        private val BRACKET_TAG_REGEX = Regex("\\[[^\\]]+\\]")

        private val UI_MUTATING_SUBCOMMANDS = setOf(
            "tap", "longpress", "click", "tap_text", "type",
            "swipe", "scroll", "scroll_to", "key",
            "open", "openurl", "settings", "intent",
        )

        private val SNAP_FLAG_SUBCOMMANDS = setOf(
            "tap", "longpress", "click", "tap_text", "type",
            "swipe", "scroll", "scroll_to", "key",
            "open", "openurl", "settings", "intent", "wait",
        )

        internal data class ShellSegment(val text: String, val pipedOut: Boolean)

        internal fun splitShellSegments(command: String): List<ShellSegment> {
            val out = ArrayList<ShellSegment>()
            val cur = StringBuilder()
            var inSingle = false
            var inDouble = false
            var escaped = false
            var i = 0
            while (i < command.length) {
                val c = command[i]
                if (escaped) {
                    cur.append(c)
                    escaped = false
                    i++
                    continue
                }
                if (c == '\\' && !inSingle) {
                    cur.append(c)
                    escaped = true
                    i++
                    continue
                }
                if (c == '\'' && !inDouble) {
                    inSingle = !inSingle
                    cur.append(c)
                    i++
                    continue
                }
                if (c == '"' && !inSingle) {
                    inDouble = !inDouble
                    cur.append(c)
                    i++
                    continue
                }
                if (!inSingle && !inDouble) {
                    if (c == ';') {
                        val s = cur.toString().trim()
                        if (s.isNotEmpty()) out.add(ShellSegment(s, pipedOut = false))
                        cur.setLength(0)
                        i++
                        continue
                    }
                    if ((c == '&' && i + 1 < command.length && command[i + 1] == '&') ||
                        (c == '|' && i + 1 < command.length && command[i + 1] == '|')
                    ) {
                        val s = cur.toString().trim()
                        if (s.isNotEmpty()) out.add(ShellSegment(s, pipedOut = false))
                        cur.setLength(0)
                        i += 2
                        continue
                    }
                    if (c == '|') {
                        val s = cur.toString().trim()
                        if (s.isNotEmpty()) out.add(ShellSegment(s, pipedOut = true))
                        cur.setLength(0)
                        i++
                        continue
                    }
                }
                cur.append(c)
                i++
            }
            val tail = cur.toString().trim()
            if (tail.isNotEmpty()) out.add(ShellSegment(tail, pipedOut = false))
            return out
        }

        private fun tokenizeUnquotedWords(segment: String): List<Pair<String, Boolean>> {
            // Returns (word, wasQuoted) pairs so `--snap` inside quotes is never treated as a CLI flag.
            val tokens = ArrayList<Pair<String, Boolean>>()
            val cur = StringBuilder()
            var inSingle = false
            var inDouble = false
            var escaped = false
            var sawQuotes = false
            for (c in segment) {
                if (escaped) {
                    cur.append(c)
                    escaped = false
                    continue
                }
                if (c == '\\' && !inSingle) {
                    escaped = true
                    continue
                }
                if (c == '\'' && !inDouble) {
                    inSingle = !inSingle
                    sawQuotes = true
                    continue
                }
                if (c == '"' && !inSingle) {
                    inDouble = !inDouble
                    sawQuotes = true
                    continue
                }
                if (!inSingle && !inDouble && c.isWhitespace()) {
                    if (cur.isNotEmpty()) {
                        tokens.add(cur.toString() to sawQuotes)
                        cur.setLength(0)
                        sawQuotes = false
                    }
                    continue
                }
                cur.append(c)
            }
            if (cur.isNotEmpty()) {
                tokens.add(cur.toString() to sawQuotes)
            }
            return tokens
        }

        private fun isSnapshotProducingSegment(segment: String): Boolean {
            val tokens = tokenizeUnquotedWords(segment)
            if (tokens.size < 2 || tokens[0].first != "phone" || tokens[0].second) return false
            val sub = tokens[1].first.lowercase(Locale.ROOT)
            if (sub == "snap" || sub == "screenshot") return true
            if (sub !in SNAP_FLAG_SUBCOMMANDS) return false
            return tokens.drop(2).any { (word, quoted) -> !quoted && word == "--snap" }
        }

        private fun isUiMutatingSegment(segment: String): Boolean {
            val tokens = tokenizeUnquotedWords(segment)
            if (tokens.size < 2 || tokens[0].first != "phone" || tokens[0].second) return false
            return tokens[1].first.lowercase(Locale.ROOT) in UI_MUTATING_SUBCOMMANDS
        }
    }
}
