package page.sharath.aato.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

data class SavedMacro(
    val id: String,
    val name: String,
    val triggers: List<String>,
    val commands: List<String>,
    val description: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastRunAtMs: Long = 0L,
    val runCount: Int = 0,
)

data class MacroMatch(
    val macro: SavedMacro,
    val slots: Map<String, String> = emptyMap(),
)

/**
 * Pure-JVM store for repeatable local `$0` macros persisted atomically in `/memory/macros.json`.
 */
class MacroStore(private val file: File) {
    private val lock = Any()
    private val macros = mutableListOf<SavedMacro>()

    companion object {
        private val SLOT_PATTERN = Regex("\\{([a-zA-Z0-9_]+)\\}")
        private val TRAILING_PUNCT = Regex("[.!?]+$")
        private val MULTI_SPACE = Regex("\\s+")
        private val UNSAFE_SLOT_CHARS = Regex("[\\u0000-\\u001F\\u007F\"'`$|;&<>\\\\]")

        fun slugify(raw: String): String =
            raw.trim()
                .lowercase(Locale.ROOT)
                .replace(Regex("[^a-z0-9]+"), "-")
                .trim('-')
                .ifEmpty { "macro" }

        fun normalizeTrigger(raw: String): String = cleanPromptCasePreserving(raw).lowercase(Locale.ROOT)

        fun cleanPromptCasePreserving(raw: String): String {
            var s = raw.trim().replace(MULTI_SPACE, " ")
            s = s.replace(TRAILING_PUNCT, "").trim()
            if (s.lowercase(Locale.ROOT).endsWith(" please")) {
                s = s.substring(0, s.length - " please".length).trim()
            }
            return s
        }

        fun expandCommands(macro: SavedMacro, slots: Map<String, String>): List<String> {
            if (slots.isEmpty()) return macro.commands
            val lowerSlots = slots.entries.associate { (k, v) -> k.lowercase(Locale.ROOT) to v }
            return macro.commands.map { cmd ->
                SLOT_PATTERN.replace(cmd) { match ->
                    val key = match.groupValues[1].lowercase(Locale.ROOT)
                    val rawVal = lowerSlots[key] ?: match.value
                    rawVal.replace(UNSAFE_SLOT_CHARS, " ").replace(MULTI_SPACE, " ").trim()
                }
            }
        }

        fun isDriverFailureOutput(stdout: String): Boolean {
            val s = stdout.trim()
            if (s.isEmpty()) return false
            val lower = s.lowercase(Locale.ROOT)
            return lower.startsWith("blocked:") ||
                lower.startsWith("error:") ||
                lower.startsWith("failed") ||
                lower.startsWith("unsupported:") ||
                lower.startsWith("tap failed") ||
                lower.startsWith("click failed") ||
                lower.startsWith("swipe cancelled") ||
                lower.startsWith("text not found") ||
                (lower.startsWith("text \"") && lower.contains("not found")) ||
                lower.startsWith("app not found:") ||
                lower.startsWith("no launcher activity") ||
                lower.startsWith("no focused") ||
                lower.startsWith("wait timed out") ||
                lower.startsWith("wait cancelled") ||
                lower.startsWith("unknown key") ||
                lower.startsWith("device is locked")
        }
    }

    init {
        load()
    }

    fun list(): List<SavedMacro> = synchronized(lock) { macros.toList() }

    fun get(idOrName: String): SavedMacro? = synchronized(lock) {
        val norm = idOrName.trim()
        if (norm.isEmpty()) return null
        val slug = slugify(norm)
        macros.firstOrNull {
            it.id.equals(norm, ignoreCase = true) ||
                it.id == slug ||
                it.name.equals(norm, ignoreCase = true)
        }
    }

    fun save(macro: SavedMacro): SavedMacro = synchronized(lock) {
        val cleanId = slugify(macro.id.ifBlank { macro.name })
        val cleanName = macro.name.trim().ifBlank { cleanId }
        val cleanTriggers = macro.triggers
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(cleanName.lowercase(Locale.ROOT)) }
            .distinctBy { normalizeTrigger(it) }
        val cleanCommands = macro.commands.map { it.trim() }.filter { it.isNotEmpty() }
        require(cleanCommands.isNotEmpty()) { "Macro must have at least one command." }

        val existingIdx = macros.indexOfFirst { it.id == cleanId }
        val existing = if (existingIdx >= 0) macros[existingIdx] else null
        val stored = macro.copy(
            id = cleanId,
            name = cleanName,
            triggers = cleanTriggers,
            commands = cleanCommands,
            createdAtMs = existing?.createdAtMs ?: macro.createdAtMs,
            lastRunAtMs = existing?.lastRunAtMs ?: macro.lastRunAtMs,
            runCount = existing?.runCount ?: macro.runCount,
        )
        if (existingIdx >= 0) {
            macros[existingIdx] = stored
        } else {
            macros.add(stored)
        }
        persistLocked()
        stored
    }

    fun delete(idOrName: String): Boolean = synchronized(lock) {
        val target = get(idOrName) ?: return false
        val removed = macros.removeIf { it.id == target.id }
        if (removed) persistLocked()
        removed
    }

    fun recordRun(id: String, nowMs: Long = System.currentTimeMillis()): SavedMacro? = synchronized(lock) {
        val idx = macros.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val updated = macros[idx].copy(
            runCount = macros[idx].runCount + 1,
            lastRunAtMs = nowMs,
        )
        macros[idx] = updated
        persistLocked()
        updated
    }

    /**
     * Matches a user prompt against saved macros:
     * 1. Explicit `run macro <name>` / `/macro <name>`
     * 2. Exact normalized trigger match
     * 3. Parameterized `{slot}` trigger match (e.g. `search {query} on maps`)
     */
    fun matchPrompt(prompt: String): MacroMatch? = synchronized(lock) {
        val normPrompt = normalizeTrigger(prompt)
        if (normPrompt.isEmpty() || macros.isEmpty()) return null

        val explicitName = when {
            normPrompt.startsWith("run macro ") -> normPrompt.removePrefix("run macro ").trim()
            normPrompt.startsWith("replay macro ") -> normPrompt.removePrefix("replay macro ").trim()
            normPrompt.startsWith("/macro ") -> normPrompt.removePrefix("/macro ").trim()
            else -> null
        }
        if (!explicitName.isNullOrEmpty()) {
            val found = get(explicitName)
            if (found != null) return MacroMatch(found)
        }

        // Exact normalized trigger match takes precedence over parameterized templates.
        for (m in macros) {
            for (trigger in m.triggers) {
                if (!trigger.contains('{') && normalizeTrigger(trigger) == normPrompt) {
                    return MacroMatch(m)
                }
            }
        }

        // Parameterized `{slot}` trigger match (preserving captured value casing).
        val rawClean = cleanPromptCasePreserving(prompt)
        for (m in macros) {
            for (trigger in m.triggers) {
                if (!trigger.contains('{')) continue
                val slots = matchTemplate(trigger, rawClean)
                if (slots != null) {
                    return MacroMatch(m, slots)
                }
            }
        }
        null
    }

    fun buildIndexSummary(maxEntries: Int = 20): String = synchronized(lock) {
        if (macros.isEmpty()) return ""
        val sb = StringBuilder("Saved local macros ($0 replay via `macro run <name>` or trigger phrase):\n")
        for (m in macros.take(maxEntries)) {
            val trig = m.triggers.joinToString(", ") { "\"$it\"" }
            sb.append("- ${m.id}: ${m.name} (triggers: $trig · ${m.commands.size} step${if (m.commands.size == 1) "" else "s"})")
            if (m.description.isNotBlank()) sb.append(" — ${m.description}")
            sb.append('\n')
        }
        sb.toString().trim()
    }

    private fun matchTemplate(template: String, rawCleanPrompt: String): Map<String, String>? {
        val cleanTemplate = cleanPromptCasePreserving(template)
        val slotNames = mutableListOf<String>()
        val regexBuf = StringBuilder("^")
        var cursor = 0
        for (m in SLOT_PATTERN.findAll(cleanTemplate)) {
            if (m.range.first > cursor) {
                regexBuf.append(Regex.escape(cleanTemplate.substring(cursor, m.range.first)))
            }
            slotNames.add(m.groupValues[1].lowercase(Locale.ROOT))
            regexBuf.append("(.+?)")
            cursor = m.range.last + 1
        }
        if (slotNames.isEmpty()) return null
        if (cursor < cleanTemplate.length) {
            regexBuf.append(Regex.escape(cleanTemplate.substring(cursor)))
        }
        regexBuf.append("$")
        val match = Regex(regexBuf.toString(), RegexOption.IGNORE_CASE).matchEntire(rawCleanPrompt) ?: return null
        val out = linkedMapOf<String, String>()
        for (i in slotNames.indices) {
            val value = match.groupValues[i + 1].trim()
            if (value.isEmpty() || value.any { it.isISOControl() }) return null
            out[slotNames[i]] = value
        }
        return out
    }

    private fun load() {
        synchronized(lock) {
            macros.clear()
            if (!file.isFile) return
            runCatching {
                val raw = file.readText(StandardCharsets.UTF_8).trim()
                if (raw.isEmpty()) return@runCatching
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val cmds = jsonStringList(o.optJSONArray("commands"))
                    if (cmds.isEmpty()) continue
                    val id = o.optString("id").ifBlank { slugify(o.optString("name")) }
                    val name = o.optString("name").ifBlank { id }
                    val triggers = jsonStringList(o.optJSONArray("triggers")).ifEmpty { listOf(name.lowercase(Locale.ROOT)) }
                    macros.add(
                        SavedMacro(
                            id = id,
                            name = name,
                            triggers = triggers,
                            commands = cmds,
                            description = o.optString("description", ""),
                            createdAtMs = o.optLong("createdAtMs", 0L),
                            lastRunAtMs = o.optLong("lastRunAtMs", 0L),
                            runCount = o.optInt("runCount", 0),
                        ),
                    )
                }
            }
        }
    }

    private fun persistLocked() {
        file.parentFile?.mkdirs()
        val arr = JSONArray()
        for (m in macros) {
            arr.put(
                JSONObject()
                    .put("id", m.id)
                    .put("name", m.name)
                    .put("triggers", JSONArray(m.triggers))
                    .put("commands", JSONArray(m.commands))
                    .put("description", m.description)
                    .put("createdAtMs", m.createdAtMs)
                    .put("lastRunAtMs", m.lastRunAtMs)
                    .put("runCount", m.runCount),
            )
        }
        val target = file.toPath()
        val tmp = target.parent.resolve("${target.fileName}.tmp")
        Files.write(tmp, (arr.toString(2) + "\n").toByteArray(StandardCharsets.UTF_8))
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun jsonStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i).trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }
}

/**
 * Pure-JVM CLI dispatcher for `macro <list|show|save|run|delete>`.
 */
object MacroCli {
    fun dispatch(
        store: MacroStore,
        sandbox: SandboxExecutor,
        args: List<String>,
    ): SandboxExecutor.ExecResult {
        if (args.isEmpty()) {
            return SandboxExecutor.ExecResult(
                stdout = "",
                stderr = "Usage: macro <list|show|save|run|delete>\n",
                exitCode = 1,
            )
        }
        val sub = args[0].lowercase(Locale.ROOT)
        val rest = args.drop(1)
        return when (sub) {
            "list" -> {
                val items = store.list()
                if (items.isEmpty()) {
                    SandboxExecutor.ExecResult("(no saved macros yet — save one with `macro save <name> --trigger \"...\" --cmd \"...\"`)\n")
                } else {
                    val out = items.joinToString("\n") { m ->
                        val trigs = m.triggers.joinToString(", ") { "\"$it\"" }
                        "${m.id} (${m.name}) · ${m.commands.size} step(s) · runs=${m.runCount} · triggers: $trigs"
                    }
                    SandboxExecutor.ExecResult("$out\n")
                }
            }
            "show" -> {
                val target = rest.joinToString(" ").trim()
                if (target.isEmpty()) {
                    return SandboxExecutor.ExecResult("", "Usage: macro show <name>\n", 1)
                }
                val m = store.get(target)
                    ?: return SandboxExecutor.ExecResult("", "Macro not found: $target\n", 1)
                val sb = StringBuilder()
                sb.append("Macro: ${m.name} (${m.id})\n")
                if (m.description.isNotBlank()) sb.append("Description: ${m.description}\n")
                sb.append("Triggers: ${m.triggers.joinToString(", ") { "\"$it\"" }}\n")
                sb.append("Runs: ${m.runCount}\n")
                sb.append("Commands:\n")
                m.commands.forEachIndexed { idx, cmd ->
                    sb.append("  ${idx + 1}. $cmd\n")
                }
                SandboxExecutor.ExecResult(sb.toString())
            }
            "save" -> handleSave(store, rest)
            "run" -> handleRun(store, sandbox, rest)
            "delete", "rm" -> {
                val target = rest.joinToString(" ").trim()
                if (target.isEmpty()) {
                    return SandboxExecutor.ExecResult("", "Usage: macro delete <name>\n", 1)
                }
                if (store.delete(target)) {
                    SandboxExecutor.ExecResult("Deleted macro \"$target\"\n")
                } else {
                    SandboxExecutor.ExecResult("", "Macro not found: $target\n", 1)
                }
            }
            else -> SandboxExecutor.ExecResult("", "Unknown macro subcommand: $sub\n", 1)
        }
    }

    private fun handleSave(store: MacroStore, args: List<String>): SandboxExecutor.ExecResult {
        val triggers = mutableListOf<String>()
        val commands = mutableListOf<String>()
        var desc = ""
        val pos = mutableListOf<String>()
        var i = 0
        while (i < args.size) {
            when (args[i]) {
                "--trigger", "-t" -> if (i + 1 < args.size) triggers.add(args[++i])
                "--cmd", "-c" -> if (i + 1 < args.size) commands.add(args[++i])
                "--desc", "-d" -> if (i + 1 < args.size) desc = args[++i]
                else -> pos.add(args[i])
            }
            i++
        }
        val name = pos.joinToString(" ").trim()
        if (name.isEmpty() || commands.isEmpty()) {
            return SandboxExecutor.ExecResult(
                stdout = "",
                stderr = "Usage: macro save <name> --trigger \"<phrase>\" --cmd \"<cmd1>\" [--cmd \"<cmd2>\"] [--desc \"...\"]\n",
                exitCode = 1,
            )
        }
        val saved = store.save(
            SavedMacro(
                id = MacroStore.slugify(name),
                name = name,
                triggers = triggers.ifEmpty { listOf(name.lowercase(Locale.ROOT)) },
                commands = commands,
                description = desc,
            ),
        )
        return SandboxExecutor.ExecResult(
            "Saved macro \"${saved.name}\" (${saved.id}) with ${saved.commands.size} step(s) and trigger(s): ${saved.triggers.joinToString(", ") { "\"$it\"" }}\n",
        )
    }

    private fun handleRun(
        store: MacroStore,
        sandbox: SandboxExecutor,
        args: List<String>,
    ): SandboxExecutor.ExecResult {
        val slots = linkedMapOf<String, String>()
        val pos = mutableListOf<String>()
        var i = 0
        while (i < args.size) {
            if (args[i] == "--var" && i + 1 < args.size) {
                val kv = args[++i]
                val eq = kv.indexOf('=')
                if (eq > 0) {
                    slots[kv.substring(0, eq).trim().lowercase(Locale.ROOT)] = kv.substring(eq + 1).trim()
                }
            } else {
                pos.add(args[i])
            }
            i++
        }
        val name = pos.joinToString(" ").trim()
        if (name.isEmpty()) {
            return SandboxExecutor.ExecResult("", "Usage: macro run <name> [--var key=value]\n", 1)
        }
        val macro = store.get(name)
            ?: return SandboxExecutor.ExecResult("", "Macro not found: $name\n", 1)
        val expanded = MacroStore.expandCommands(macro, slots)
        val outBuf = StringBuilder()
        val errBuf = StringBuilder()
        var lastShot: SurfaceDriver.ScreenshotData? = null
        for ((idx, cmd) in expanded.withIndex()) {
            val res = sandbox.exec(cmd)
            if (res.stdout.isNotEmpty()) outBuf.append(res.stdout)
            if (res.stderr.isNotEmpty()) errBuf.append(res.stderr)
            res.screenshot?.let { lastShot = it }
            if (res.exitCode != 0 || MacroStore.isDriverFailureOutput(res.stdout)) {
                val failCode = if (res.exitCode != 0) res.exitCode else 1
                errBuf.append("Macro \"${macro.name}\" stopped at step ${idx + 1}/${expanded.size}: $cmd\n")
                return SandboxExecutor.ExecResult(outBuf.toString(), errBuf.toString(), failCode, lastShot)
            }
        }
        store.recordRun(macro.id)
        if (outBuf.isEmpty()) {
            outBuf.append("Ran macro \"${macro.name}\" (${expanded.size} step(s))\n")
        }
        return SandboxExecutor.ExecResult(outBuf.toString(), errBuf.toString(), 0, lastShot)
    }
}
