package page.sharath.aato.core

/**
 * Pure-JVM block & inline Markdown parser shared across Compose (`AatoMarkdown`), native Android
 * overlays (`AatoOverlayController`, `AatoMcpService`), and Android notifications
 * (`AatoAgentService`, `AatoMcpService`).
 */
sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class BulletItem(val text: String, val indentLevel: Int = 0) : MarkdownBlock
    data class NumberedItem(val number: String, val text: String, val indentLevel: Int = 0) : MarkdownBlock
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock
    data object Divider : MarkdownBlock
}

sealed interface MarkdownInline {
    data class Text(val text: String) : MarkdownInline
    data class Bold(val children: List<MarkdownInline>) : MarkdownInline
    data class Italic(val children: List<MarkdownInline>) : MarkdownInline
    data class BoldItalic(val children: List<MarkdownInline>) : MarkdownInline
    data class Strike(val children: List<MarkdownInline>) : MarkdownInline
    data class Code(val code: String) : MarkdownInline
    data class Link(val label: List<MarkdownInline>, val url: String, val isBareUrl: Boolean = false) : MarkdownInline
}

object MarkdownParser {
    private val NUMBERED_ITEM_REGEX = Regex("^(\\d+)[.)]\\s+(.*)$")
    private val TABLE_SEP_REGEX = Regex("^\\|?(\\s*:?-+:?\\s*\\|)+(\\s*:?-+:?\\s*)?\\|?$")
    private val DIVIDER_REGEX = Regex("^([-*_])(\\s*\\1){2,}$")
    private val HEADING_REGEX = Regex("^(#{1,4})\\s+(.*)$")
    private val BARE_URL_REGEX = Regex("https?://[^\\s<>()\\[\\]\"']+")

    fun parseBlocks(raw: String): List<MarkdownBlock> {
        if (raw.isEmpty()) return emptyList()
        val lines = raw.replace("\r\n", "\n").split("\n")
        val blocks = mutableListOf<MarkdownBlock>()
        val paragraphLines = mutableListOf<String>()

        fun flushParagraph() {
            if (paragraphLines.isNotEmpty()) {
                blocks += MarkdownBlock.Paragraph(paragraphLines.joinToString("\n"))
                paragraphLines.clear()
            }
        }

        var i = 0
        val n = lines.size
        while (i < n) {
            val line = lines[i]
            val trimmed = line.trim()

            if (trimmed.isEmpty()) {
                flushParagraph()
                i++
                continue
            }

            // Fenced code block (supports unclosed fence while streaming)
            if (trimmed.startsWith("```")) {
                flushParagraph()
                val lang = trimmed.removePrefix("```").trim()
                val codeLines = mutableListOf<String>()
                i++
                while (i < n && !lines[i].trimStart().startsWith("```")) {
                    codeLines += lines[i]
                    i++
                }
                if (i < n && lines[i].trimStart().startsWith("```")) {
                    i++
                }
                blocks += MarkdownBlock.CodeBlock(language = lang, code = codeLines.joinToString("\n"))
                continue
            }

            // Horizontal divider
            if (DIVIDER_REGEX.matches(trimmed)) {
                flushParagraph()
                blocks += MarkdownBlock.Divider
                i++
                continue
            }

            // Heading (#, ##, ###, ####)
            val headingMatch = HEADING_REGEX.matchEntire(trimmed)
            if (headingMatch != null) {
                flushParagraph()
                blocks += MarkdownBlock.Heading(
                    level = headingMatch.groupValues[1].length,
                    text = headingMatch.groupValues[2].trim(),
                )
                i++
                continue
            }

            // Markdown pipe table (header row + separator row)
            if (trimmed.contains('|') && i + 1 < n && TABLE_SEP_REGEX.matches(lines[i + 1].trim())) {
                flushParagraph()
                val headers = splitTableRow(trimmed)
                i += 2
                val rows = mutableListOf<List<String>>()
                while (i < n) {
                    val rowTrim = lines[i].trim()
                    if (rowTrim.isEmpty() || !rowTrim.contains('|')) break
                    rows += splitTableRow(rowTrim)
                    i++
                }
                blocks += MarkdownBlock.Table(headers = headers, rows = rows)
                continue
            }

            // Blockquote (merges consecutive `> ` lines)
            if (trimmed.startsWith(">")) {
                flushParagraph()
                val quoteLines = mutableListOf<String>()
                while (i < n) {
                    val qt = lines[i].trimStart()
                    if (!qt.startsWith(">")) break
                    quoteLines += qt.removePrefix(">").removePrefix(" ")
                    i++
                }
                blocks += MarkdownBlock.Quote(quoteLines.joinToString("\n").trim())
                continue
            }

            // Bullet list item (`- `, `* `, `• `)
            val leadingSpaces = line.indexOfFirst { it != ' ' }.let { if (it < 0) 0 else it }
            val indentLevel = (leadingSpaces / 2).coerceAtMost(3)
            val trimmedStart = line.trimStart()
            val bulletText = when {
                trimmedStart.startsWith("- ") -> trimmedStart.removePrefix("- ")
                trimmedStart.startsWith("* ") -> trimmedStart.removePrefix("* ")
                trimmedStart.startsWith("• ") -> trimmedStart.removePrefix("• ")
                else -> null
            }
            if (bulletText != null) {
                flushParagraph()
                blocks += MarkdownBlock.BulletItem(text = bulletText, indentLevel = indentLevel)
                i++
                continue
            }

            // Numbered list item (`1. `, `2) `)
            val numberedMatch = NUMBERED_ITEM_REGEX.matchEntire(trimmedStart)
            if (numberedMatch != null) {
                flushParagraph()
                blocks += MarkdownBlock.NumberedItem(
                    number = numberedMatch.groupValues[1],
                    text = numberedMatch.groupValues[2],
                    indentLevel = indentLevel,
                )
                i++
                continue
            }

            paragraphLines += line
            i++
        }

        flushParagraph()
        return blocks
    }

    fun parseInline(raw: String): List<MarkdownInline> {
        if (raw.isEmpty()) return emptyList()
        val out = mutableListOf<MarkdownInline>()
        val textBuf = StringBuilder()

        fun flushText() {
            if (textBuf.isNotEmpty()) {
                out += MarkdownInline.Text(textBuf.toString())
                textBuf.setLength(0)
            }
        }

        var i = 0
        val n = raw.length
        while (i < n) {
            // 1. Markdown link: [label](url)
            if (raw[i] == '[') {
                val closeBracket = raw.indexOf("](", i + 1)
                val closeParen = if (closeBracket > i + 1) raw.indexOf(')', closeBracket + 2) else -1
                if (closeBracket > i + 1 && closeParen > closeBracket + 2) {
                    val labelRaw = raw.substring(i + 1, closeBracket)
                    val url = raw.substring(closeBracket + 2, closeParen).trim()
                    if (url.isNotEmpty() && !url.contains(' ')) {
                        flushText()
                        out += MarkdownInline.Link(
                            label = parseInline(labelRaw),
                            url = url,
                            isBareUrl = false,
                        )
                        i = closeParen + 1
                        continue
                    }
                }
            }

            // 2. Bare URL: https://... or http://...
            if ((raw[i] == 'h' || raw[i] == 'H') &&
                (raw.regionMatches(i, "https://", 0, 8, ignoreCase = true) ||
                    raw.regionMatches(i, "http://", 0, 7, ignoreCase = true))
            ) {
                val match = BARE_URL_REGEX.find(raw, i)
                if (match != null && match.range.first == i) {
                    var url = match.value
                    while (url.length > 8 && url.last() in charArrayOf('.', ',', ';', ':', '!', '?')) {
                        url = url.dropLast(1)
                    }
                    flushText()
                    out += MarkdownInline.Link(
                        label = listOf(MarkdownInline.Text(url)),
                        url = url,
                        isBareUrl = true,
                    )
                    i += url.length
                    continue
                }
            }

            // 3. Inline code: `code`
            if (raw[i] == '`') {
                val end = raw.indexOf('`', i + 1)
                if (end > i + 1) {
                    flushText()
                    out += MarkdownInline.Code(raw.substring(i + 1, end))
                    i = end + 1
                    continue
                }
            }

            // 4. Bold + Italic: ***text***
            if (i + 2 < n && raw[i] == '*' && raw[i + 1] == '*' && raw[i + 2] == '*') {
                val end = raw.indexOf("***", i + 3)
                if (end > i + 3) {
                    flushText()
                    out += MarkdownInline.BoldItalic(parseInline(raw.substring(i + 3, end)))
                    i = end + 3
                    continue
                }
            }

            // 5. Bold: **text** or __text__
            if (i + 1 < n && ((raw[i] == '*' && raw[i + 1] == '*') || (raw[i] == '_' && raw[i + 1] == '_'))) {
                val delim = if (raw[i] == '*') "**" else "__"
                val end = raw.indexOf(delim, i + 2)
                if (end > i + 2) {
                    flushText()
                    out += MarkdownInline.Bold(parseInline(raw.substring(i + 2, end)))
                    i = end + 2
                    continue
                }
            }

            // 6. Strikethrough: ~~text~~
            if (i + 1 < n && raw[i] == '~' && raw[i + 1] == '~') {
                val end = raw.indexOf("~~", i + 2)
                if (end > i + 2) {
                    flushText()
                    out += MarkdownInline.Strike(parseInline(raw.substring(i + 2, end)))
                    i = end + 2
                    continue
                }
            }

            // 7. Italic: *text*
            if (raw[i] == '*' && i + 1 < n && raw[i + 1] != ' ' && raw[i + 1] != '*') {
                val end = raw.indexOf('*', i + 1)
                if (end > i + 1 && raw[end - 1] != ' ') {
                    flushText()
                    out += MarkdownInline.Italic(parseInline(raw.substring(i + 1, end)))
                    i = end + 1
                    continue
                }
            }

            // 8. Italic: _text_ (word-boundary guarded so snake_case_identifiers stay intact)
            if (raw[i] == '_' && i + 1 < n && raw[i + 1] != ' ' && raw[i + 1] != '_') {
                val prevIsWord = i > 0 && raw[i - 1].isLetterOrDigit()
                if (!prevIsWord) {
                    val end = raw.indexOf('_', i + 1)
                    val nextIsWord = end >= 0 && end + 1 < n && raw[end + 1].isLetterOrDigit()
                    if (end > i + 1 && raw[end - 1] != ' ' && !nextIsWord) {
                        flushText()
                        out += MarkdownInline.Italic(parseInline(raw.substring(i + 1, end)))
                        i = end + 1
                        continue
                    }
                }
            }

            textBuf.append(raw[i])
            i++
        }

        flushText()
        return out
    }

    fun inlineToPlainText(tokens: List<MarkdownInline>): String {
        val sb = StringBuilder()
        for (tok in tokens) {
            when (tok) {
                is MarkdownInline.Text -> sb.append(tok.text)
                is MarkdownInline.Bold -> sb.append(inlineToPlainText(tok.children))
                is MarkdownInline.Italic -> sb.append(inlineToPlainText(tok.children))
                is MarkdownInline.BoldItalic -> sb.append(inlineToPlainText(tok.children))
                is MarkdownInline.Strike -> sb.append(inlineToPlainText(tok.children))
                is MarkdownInline.Code -> sb.append(tok.code)
                is MarkdownInline.Link -> sb.append(inlineToPlainText(tok.label).ifBlank { tok.url })
            }
        }
        return sb.toString()
    }

    fun stripInline(raw: String): String = inlineToPlainText(parseInline(raw))

    /**
     * Converts rich Markdown into a crisp single-line plain summary suitable for collapsed
     * notification previews, completion pills, and Skydive status chips (zero raw syntax).
     */
    fun toPlainSummary(raw: String, maxChars: Int = 200): String {
        val blocks = parseBlocks(raw)
        if (blocks.isEmpty()) return raw.replace('\n', ' ').trim().take(maxChars)
        val parts = mutableListOf<String>()
        for (b in blocks) {
            val part = when (b) {
                is MarkdownBlock.Heading -> stripInline(b.text)
                is MarkdownBlock.Paragraph -> stripInline(b.text).replace('\n', ' ')
                is MarkdownBlock.BulletItem -> "• ${stripInline(b.text)}"
                is MarkdownBlock.NumberedItem -> "${b.number}. ${stripInline(b.text)}"
                is MarkdownBlock.Quote -> stripInline(b.text).replace('\n', ' ')
                is MarkdownBlock.CodeBlock -> b.code.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                is MarkdownBlock.Table -> {
                    val firstRow = b.rows.firstOrNull()
                    if (firstRow != null && b.headers.isNotEmpty()) {
                        b.headers.zip(firstRow) { h, v -> "${stripInline(h)}: ${stripInline(v)}" }
                            .joinToString(", ")
                    } else {
                        b.headers.joinToString(" · ") { stripInline(it) }
                    }
                }
                MarkdownBlock.Divider -> ""
            }.replace(Regex("\\s+"), " ").trim()
            if (part.isNotEmpty()) parts += part
            if (parts.sumOf { it.length } >= maxChars) break
        }
        val joined = parts.joinToString(" · ")
        return if (joined.length > maxChars) joined.take(maxChars - 1).trimEnd() + "…" else joined
    }

    /** Returns true when [raw] contains block or inline Markdown formatting. */
    fun hasRichMarkdown(raw: String): Boolean {
        val blocks = parseBlocks(raw)
        if (blocks.size > 1) return true
        val only = blocks.firstOrNull() ?: return false
        if (only !is MarkdownBlock.Paragraph) return true
        val inline = parseInline(only.text)
        return inline.any { it !is MarkdownInline.Text }
    }

    private fun splitTableRow(row: String): List<String> {
        val clean = row.trim().removePrefix("|").removeSuffix("|")
        return clean.split('|').map { it.trim() }
    }
}
