package page.sharath.aato.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import page.sharath.aato.core.MarkdownBlock
import page.sharath.aato.core.MarkdownInline
import page.sharath.aato.core.MarkdownParser

/**
 * Shared Android Markdown renderer built on `:core`'s [MarkdownParser]:
 * - **Notifications** (`formatForNotification`, `formatNotificationMessage`, `formatNotificationPreview`):
 *   emits clean `SpannableStringBuilder` spans (`BOLD`, `ITALIC`, `BOLD_ITALIC`, strikethrough,
 *   monospace, clean link labels, bullets, numbered lists, readable tables, quotes, code blocks)
 *   rendered natively by Android `MessagingStyle` and `BigTextStyle`.
 * - **Native Overlays** (`buildOverlayMarkdownView`, `formatOverlaySpannable`, `formatOverlayInline`):
 *   matches Compose `AatoMarkdown` with hanging-indent lists, recessed copyable code cards,
 *   scrollable tables, blockquotes, dividers, and clickable links.
 */
object AndroidMarkdownFormatter {

    data class StyleColors(
        val ink: Int,
        val subInk: Int,
        val muted: Int,
        val link: Int,
        val codeBg: Int,
        val codeSurface: Int,
        val surface: Int,
        val surfaceRaised: Int,
        val surfaceBorder: Int,
        val emerald: Int,
    )

    val DARK_FALLBACK = StyleColors(
        ink = 0xFFF5F5F7.toInt(),
        subInk = 0xFFA1A1AA.toInt(),
        muted = 0xFF71717A.toInt(),
        link = 0xFF34D399.toInt(),
        codeBg = 0xFF23232C.toInt(),
        codeSurface = 0xFF101015.toInt(),
        surface = 0xFF16161C.toInt(),
        surfaceRaised = 0xFF202028.toInt(),
        surfaceBorder = 0x22FFFFFF,
        emerald = 0xFF34D399.toInt(),
    )

    // -------------------------------------------------------------------------
    // 1. Android Notifications (MessagingStyle / BigTextStyle / ContentText)
    // -------------------------------------------------------------------------

    fun formatNotificationPreview(raw: String, maxChars: Int = 180): String =
        MarkdownParser.toPlainSummary(raw, maxChars)

    fun formatNotificationInline(raw: String): CharSequence {
        val sb = SpannableStringBuilder()
        appendInlineToSpannable(
            sb = sb,
            tokens = MarkdownParser.parseInline(raw),
            colors = null,
            clickableLinks = false,
            ctx = null,
        )
        return sb
    }

    fun formatNotificationMessage(title: String, body: String): CharSequence {
        val cleanTitle = title.trim()
        val cleanBody = body.trim()
        val showTitle = cleanTitle.isNotEmpty() && !cleanTitle.equals("Done", ignoreCase = true)
        if (!showTitle) return formatForNotification(cleanBody.ifEmpty { cleanTitle })
        if (cleanBody.isEmpty()) {
            val sb = SpannableStringBuilder()
            val start = sb.length
            appendInlineToSpannable(sb, MarkdownParser.parseInline(cleanTitle), null, false, null)
            sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            return sb
        }
        val sb = SpannableStringBuilder()
        val start = sb.length
        appendInlineToSpannable(sb, MarkdownParser.parseInline(cleanTitle), null, false, null)
        sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append('\n')
        sb.append(formatForNotification(cleanBody))
        return sb
    }

    fun formatForNotification(raw: String): CharSequence {
        val blocks = MarkdownParser.parseBlocks(raw)
        if (blocks.isEmpty()) return raw.trim()
        val sb = SpannableStringBuilder()
        blocks.forEachIndexed { idx, block ->
            if (idx > 0) sb.append('\n')
            when (block) {
                is MarkdownBlock.Heading -> {
                    val start = sb.length
                    appendInlineToSpannable(sb, MarkdownParser.parseInline(block.text), null, false, null)
                    sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MarkdownBlock.Paragraph -> {
                    appendInlineToSpannable(sb, MarkdownParser.parseInline(block.text), null, false, null)
                }
                is MarkdownBlock.BulletItem -> {
                    if (block.indentLevel > 0) sb.append("  ".repeat(block.indentLevel))
                    sb.append("• ")
                    appendInlineToSpannable(sb, MarkdownParser.parseInline(block.text), null, false, null)
                }
                is MarkdownBlock.NumberedItem -> {
                    if (block.indentLevel > 0) sb.append("  ".repeat(block.indentLevel))
                    val numStart = sb.length
                    sb.append("${block.number}. ")
                    sb.setSpan(StyleSpan(Typeface.BOLD), numStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    appendInlineToSpannable(sb, MarkdownParser.parseInline(block.text), null, false, null)
                }
                is MarkdownBlock.Quote -> {
                    val lines = block.text.lines()
                    lines.forEachIndexed { lIdx, line ->
                        if (lIdx > 0) sb.append('\n')
                        sb.append("│ ")
                        val start = sb.length
                        appendInlineToSpannable(sb, MarkdownParser.parseInline(line), null, false, null)
                        sb.setSpan(StyleSpan(Typeface.ITALIC), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                is MarkdownBlock.CodeBlock -> {
                    val lang = block.language.trim()
                    if (lang.isNotEmpty()) {
                        val lStart = sb.length
                        sb.append(lang.lowercase()).append('\n')
                        sb.setSpan(StyleSpan(Typeface.BOLD), lStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    val cStart = sb.length
                    sb.append(block.code.trimEnd())
                    sb.setSpan(TypefaceSpan("monospace"), cStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MarkdownBlock.Table -> {
                    appendTableToSpannable(sb, block, colors = null)
                }
                MarkdownBlock.Divider -> {
                    sb.append("────────")
                }
            }
        }
        return sb
    }

    // -------------------------------------------------------------------------
    // 2. Compact Overlay Spannable Formatter (Ask Cards, Banners, Titles)
    // -------------------------------------------------------------------------

    fun formatOverlayInline(
        raw: String,
        colors: StyleColors,
        ctx: Context? = null,
        clickableLinks: Boolean = false,
    ): CharSequence {
        val sb = SpannableStringBuilder()
        appendInlineToSpannable(
            sb = sb,
            tokens = MarkdownParser.parseInline(raw),
            colors = colors,
            clickableLinks = clickableLinks,
            ctx = ctx,
        )
        return sb
    }

    fun formatOverlaySpannable(
        raw: String,
        colors: StyleColors,
        ctx: Context? = null,
        clickableLinks: Boolean = false,
    ): CharSequence {
        val blocks = MarkdownParser.parseBlocks(raw)
        if (blocks.isEmpty()) return raw.trim()
        val sb = SpannableStringBuilder()
        blocks.forEachIndexed { idx, block ->
            if (idx > 0) sb.append('\n')
            when (block) {
                is MarkdownBlock.Heading -> {
                    val start = sb.length
                    appendInlineToSpannable(sb, MarkdownParser.parseInline(block.text), colors, clickableLinks, ctx)
                    sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(ForegroundColorSpan(colors.ink), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    val scale = when (block.level) {
                        1 -> 1.18f
                        2 -> 1.10f
                        else -> 1.04f
                    }
                    sb.setSpan(RelativeSizeSpan(scale), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MarkdownBlock.Paragraph -> {
                    appendInlineToSpannable(sb, MarkdownParser.parseInline(block.text), colors, clickableLinks, ctx)
                }
                is MarkdownBlock.BulletItem -> {
                    val bStart = sb.length
                    if (block.indentLevel > 0) sb.append("  ".repeat(block.indentLevel))
                    sb.append("•  ")
                    sb.setSpan(ForegroundColorSpan(colors.muted), bStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    appendInlineToSpannable(sb, MarkdownParser.parseInline(block.text), colors, clickableLinks, ctx)
                }
                is MarkdownBlock.NumberedItem -> {
                    val nStart = sb.length
                    if (block.indentLevel > 0) sb.append("  ".repeat(block.indentLevel))
                    sb.append("${block.number}. ")
                    sb.setSpan(ForegroundColorSpan(colors.subInk), nStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(StyleSpan(Typeface.BOLD), nStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    appendInlineToSpannable(sb, MarkdownParser.parseInline(block.text), colors, clickableLinks, ctx)
                }
                is MarkdownBlock.Quote -> {
                    val lines = block.text.lines()
                    lines.forEachIndexed { lIdx, line ->
                        if (lIdx > 0) sb.append('\n')
                        val barStart = sb.length
                        sb.append("│ ")
                        sb.setSpan(ForegroundColorSpan(colors.muted), barStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        val qStart = sb.length
                        appendInlineToSpannable(sb, MarkdownParser.parseInline(line), colors, clickableLinks, ctx)
                        sb.setSpan(ForegroundColorSpan(colors.subInk), qStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                is MarkdownBlock.CodeBlock -> {
                    val cStart = sb.length
                    sb.append(block.code.trimEnd())
                    sb.setSpan(TypefaceSpan("monospace"), cStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(RelativeSizeSpan(0.90f), cStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(BackgroundColorSpan(colors.codeBg), cStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(ForegroundColorSpan(colors.ink), cStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MarkdownBlock.Table -> {
                    appendTableToSpannable(sb, block, colors = colors)
                }
                MarkdownBlock.Divider -> {
                    val dStart = sb.length
                    sb.append("──────────")
                    sb.setSpan(ForegroundColorSpan(colors.muted), dStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        return sb
    }

    // -------------------------------------------------------------------------
    // 3. Full Native Block-Level Markdown View (Answer Cards & Floating Drawer)
    // -------------------------------------------------------------------------

    fun buildOverlayMarkdownView(
        ctx: Context,
        raw: String,
        colors: StyleColors,
        dp: Float,
        hairlinePx: Int,
        textSizeSp: Float = 14f,
        onLinkOpened: (() -> Unit)? = null,
    ): LinearLayout {
        fun px(v: Int): Int = (v * dp).toInt()
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        val blocks = MarkdownParser.parseBlocks(raw)
        if (blocks.isEmpty()) return container

        blocks.forEachIndexed { idx, block ->
            val topGap = if (idx == 0) 0 else when (block) {
                is MarkdownBlock.Heading -> px(9)
                is MarkdownBlock.BulletItem, is MarkdownBlock.NumberedItem -> {
                    val prev = blocks[idx - 1]
                    if (prev is MarkdownBlock.BulletItem || prev is MarkdownBlock.NumberedItem) px(3) else px(6)
                }
                is MarkdownBlock.CodeBlock, is MarkdownBlock.Table -> px(8)
                else -> px(6)
            }

            val view: View = when (block) {
                is MarkdownBlock.Heading -> {
                    val size = when (block.level) {
                        1 -> textSizeSp + 3f
                        2 -> textSizeSp + 1.5f
                        else -> textSizeSp + 0.5f
                    }
                    buildRichTextView(ctx, block.text, colors, size, colors.ink, dp, onLinkOpened).apply {
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    }
                }

                is MarkdownBlock.Paragraph -> {
                    buildRichTextView(ctx, block.text, colors, textSizeSp, colors.ink, dp, onLinkOpened)
                }

                is MarkdownBlock.BulletItem -> {
                    LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.TOP
                        setPadding(px(block.indentLevel * 12), 0, 0, 0)
                        addView(
                            TextView(ctx).apply {
                                text = "•"
                                setTextColor(colors.muted)
                                setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
                                typeface = Typeface.DEFAULT_BOLD
                            },
                            LinearLayout.LayoutParams(px(16), LinearLayout.LayoutParams.WRAP_CONTENT),
                        )
                        addView(
                            buildRichTextView(ctx, block.text, colors, textSizeSp, colors.ink, dp, onLinkOpened),
                            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                        )
                    }
                }

                is MarkdownBlock.NumberedItem -> {
                    LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.TOP
                        setPadding(px(block.indentLevel * 12), 0, 0, 0)
                        addView(
                            TextView(ctx).apply {
                                text = "${block.number}."
                                setTextColor(colors.subInk)
                                setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp - 0.5f)
                                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                                fontFeatureSettings = "tnum"
                            },
                            LinearLayout.LayoutParams(px(22), LinearLayout.LayoutParams.WRAP_CONTENT),
                        )
                        addView(
                            buildRichTextView(ctx, block.text, colors, textSizeSp, colors.ink, dp, onLinkOpened),
                            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                        )
                    }
                }

                is MarkdownBlock.Quote -> {
                    LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, px(2), 0, px(2))
                        val bar = View(ctx).apply {
                            background = GradientDrawable().apply {
                                setColor(colors.muted)
                                cornerRadius = 2f * dp
                            }
                        }
                        addView(
                            bar,
                            LinearLayout.LayoutParams(maxOf(2, (2.5f * dp).toInt()), LinearLayout.LayoutParams.MATCH_PARENT).apply {
                                marginEnd = px(10)
                            },
                        )
                        addView(
                            buildRichTextView(ctx, block.text, colors, textSizeSp - 0.5f, colors.subInk, dp, onLinkOpened),
                            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                        )
                    }
                }

                is MarkdownBlock.CodeBlock -> {
                    buildCodeCardView(ctx, block.language, block.code, colors, dp, hairlinePx)
                }

                is MarkdownBlock.Table -> {
                    buildTableCardView(ctx, block.headers, block.rows, colors, dp, hairlinePx, textSizeSp - 1.5f)
                }

                MarkdownBlock.Divider -> {
                    View(ctx).apply {
                        setBackgroundColor(colors.surfaceBorder)
                        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, hairlinePx)
                    }
                }
            }

            val lp = (view.layoutParams as? LinearLayout.LayoutParams)
                ?: LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = topGap
            container.addView(view, lp)
        }
        return container
    }

    private fun buildRichTextView(
        ctx: Context,
        raw: String,
        colors: StyleColors,
        textSizeSp: Float,
        baseTextColor: Int,
        dp: Float,
        onLinkOpened: (() -> Unit)?,
    ): TextView {
        val tokens = MarkdownParser.parseInline(raw)
        val hasLinks = containsLink(tokens)
        val sb = SpannableStringBuilder()
        appendInlineToSpannable(
            sb = sb,
            tokens = tokens,
            colors = colors,
            clickableLinks = hasLinks,
            ctx = ctx,
            onLinkOpened = onLinkOpened,
        )
        return TextView(ctx).apply {
            text = sb
            setTextColor(baseTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
            setLineSpacing(3f * dp, 1f)
            if (hasLinks) {
                movementMethod = LinkMovementMethod.getInstance()
                highlightColor = 0x00000000
            }
        }
    }

    private fun buildCodeCardView(
        ctx: Context,
        language: String,
        code: String,
        colors: StyleColors,
        dp: Float,
        hairlinePx: Int,
    ): LinearLayout {
        fun px(v: Int): Int = (v * dp).toInt()
        val label = language.trim().lowercase().ifBlank { "code" }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(colors.codeSurface)
                cornerRadius = 12f * dp
                setStroke(hairlinePx, colors.surfaceBorder)
            }
        }
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(11), px(6), px(9), px(6))
        }
        header.addView(
            TextView(ctx).apply {
                text = label
                setTextColor(colors.subInk)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.MONOSPACE
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        val copyBtn = TextView(ctx).apply {
            text = "Copy"
            setTextColor(colors.subInk)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(px(7), px(2), px(7), px(2))
            setOnClickListener { v ->
                AatoHaptics.confirm(v)
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText(label, code))
                text = "Copied"
                setTextColor(colors.emerald)
                v.postDelayed({
                    text = "Copy"
                    setTextColor(colors.subInk)
                }, 1500L)
            }
        }
        header.addView(copyBtn)
        card.addView(header)
        card.addView(
            View(ctx).apply { setBackgroundColor(colors.surfaceBorder) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, hairlinePx),
        )
        val hScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
        }
        hScroll.addView(
            TextView(ctx).apply {
                text = code.trimEnd()
                setTextColor(colors.ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.MONOSPACE
                setLineSpacing(2.5f * dp, 1f)
                setPadding(px(12), px(9), px(12), px(10))
            },
        )
        card.addView(hScroll)
        return card
    }

    private fun buildTableCardView(
        ctx: Context,
        headers: List<String>,
        rows: List<List<String>>,
        colors: StyleColors,
        dp: Float,
        hairlinePx: Int,
        cellTextSizeSp: Float,
    ): LinearLayout {
        fun px(v: Int): Int = (v * dp).toInt()
        val colCount = maxOf(headers.size, rows.maxOfOrNull { it.size } ?: 0)
        val wrapper = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(colors.surface)
                cornerRadius = 12f * dp
                setStroke(hairlinePx, colors.surfaceBorder)
            }
            clipToOutline = true
        }
        if (colCount == 0) return wrapper

        val colWidths = List(colCount) { col ->
            val hLen = MarkdownParser.stripInline(headers.getOrNull(col).orEmpty()).length
            val rLen = rows.maxOfOrNull { MarkdownParser.stripInline(it.getOrNull(col).orEmpty()).length } ?: 0
            ((maxOf(hLen, rLen) * 7.4f + 26f).coerceIn(82f, 200f) * dp).toInt()
        }

        val hScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
        }
        val tableCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Header row
        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(colors.surfaceRaised)
            setPadding(0, px(7), 0, px(7))
        }
        for (c in 0 until colCount) {
            headerRow.addView(
                TextView(ctx).apply {
                    text = formatOverlayInline(headers.getOrNull(c).orEmpty(), colors)
                    setTextColor(colors.ink)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, cellTextSizeSp)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    minWidth = colWidths[c]
                    setPadding(px(10), 0, px(10), 0)
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, colWidths[c].toFloat()),
            )
        }
        tableCol.addView(headerRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        rows.forEach { row ->
            tableCol.addView(
                View(ctx).apply { setBackgroundColor(colors.surfaceBorder) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, hairlinePx),
            )
            val dataRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, px(7), 0, px(7))
            }
            for (c in 0 until colCount) {
                dataRow.addView(
                    TextView(ctx).apply {
                        text = formatOverlayInline(row.getOrNull(c).orEmpty(), colors)
                        setTextColor(colors.subInk)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, cellTextSizeSp)
                        minWidth = colWidths[c]
                        setPadding(px(10), 0, px(10), 0)
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, colWidths[c].toFloat()),
                )
            }
            tableCol.addView(dataRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }

        hScroll.addView(tableCol)
        wrapper.addView(hScroll)
        return wrapper
    }

    private fun appendTableToSpannable(
        sb: SpannableStringBuilder,
        table: MarkdownBlock.Table,
        colors: StyleColors?,
    ) {
        val colCount = maxOf(table.headers.size, table.rows.maxOfOrNull { it.size } ?: 0)
        if (colCount == 0) return

        // For clean 2-column key/value tables in notifications/compact cards, render "Key: Value" lines
        if (colCount == 2 && table.rows.isNotEmpty()) {
            table.rows.forEachIndexed { rIdx, row ->
                if (rIdx > 0) sb.append('\n')
                val k = row.getOrNull(0).orEmpty()
                val v = row.getOrNull(1).orEmpty()
                val kStart = sb.length
                appendInlineToSpannable(sb, MarkdownParser.parseInline(k), colors, false, null)
                sb.setSpan(StyleSpan(Typeface.BOLD), kStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (colors != null) {
                    sb.setSpan(ForegroundColorSpan(colors.ink), kStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                if (v.isNotBlank()) {
                    sb.append(": ")
                    appendInlineToSpannable(sb, MarkdownParser.parseInline(v), colors, false, null)
                }
            }
            return
        }

        if (table.headers.isNotEmpty()) {
            val hStart = sb.length
            table.headers.forEachIndexed { idx, h ->
                if (idx > 0) sb.append(" · ")
                appendInlineToSpannable(sb, MarkdownParser.parseInline(h), colors, false, null)
            }
            sb.setSpan(StyleSpan(Typeface.BOLD), hStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (colors != null) {
                sb.setSpan(ForegroundColorSpan(colors.ink), hStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        table.rows.forEach { row ->
            if (sb.isNotEmpty()) sb.append('\n')
            row.forEachIndexed { idx, cell ->
                if (idx > 0) sb.append(" · ")
                appendInlineToSpannable(sb, MarkdownParser.parseInline(cell), colors, false, null)
            }
        }
    }

    private fun containsLink(tokens: List<MarkdownInline>): Boolean = tokens.any { tok ->
        when (tok) {
            is MarkdownInline.Link -> true
            is MarkdownInline.Bold -> containsLink(tok.children)
            is MarkdownInline.Italic -> containsLink(tok.children)
            is MarkdownInline.BoldItalic -> containsLink(tok.children)
            is MarkdownInline.Strike -> containsLink(tok.children)
            else -> false
        }
    }

    private fun appendInlineToSpannable(
        sb: SpannableStringBuilder,
        tokens: List<MarkdownInline>,
        colors: StyleColors?,
        clickableLinks: Boolean,
        ctx: Context?,
        onLinkOpened: (() -> Unit)? = null,
    ) {
        for (tok in tokens) {
            when (tok) {
                is MarkdownInline.Text -> sb.append(tok.text)
                is MarkdownInline.Bold -> {
                    val start = sb.length
                    appendInlineToSpannable(sb, tok.children, colors, clickableLinks, ctx, onLinkOpened)
                    sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (colors != null) {
                        sb.setSpan(ForegroundColorSpan(colors.ink), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                is MarkdownInline.Italic -> {
                    val start = sb.length
                    appendInlineToSpannable(sb, tok.children, colors, clickableLinks, ctx, onLinkOpened)
                    sb.setSpan(StyleSpan(Typeface.ITALIC), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MarkdownInline.BoldItalic -> {
                    val start = sb.length
                    appendInlineToSpannable(sb, tok.children, colors, clickableLinks, ctx, onLinkOpened)
                    sb.setSpan(StyleSpan(Typeface.BOLD_ITALIC), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (colors != null) {
                        sb.setSpan(ForegroundColorSpan(colors.ink), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                is MarkdownInline.Strike -> {
                    val start = sb.length
                    appendInlineToSpannable(sb, tok.children, colors, clickableLinks, ctx, onLinkOpened)
                    sb.setSpan(StrikethroughSpan(), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MarkdownInline.Code -> {
                    val start = sb.length
                    if (colors != null) sb.append(' ')
                    sb.append(tok.code)
                    if (colors != null) sb.append(' ')
                    sb.setSpan(TypefaceSpan("monospace"), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (colors != null) {
                        sb.setSpan(RelativeSizeSpan(0.90f), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        sb.setSpan(BackgroundColorSpan(colors.codeBg), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        sb.setSpan(ForegroundColorSpan(colors.ink), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                is MarkdownInline.Link -> {
                    val start = sb.length
                    if (tok.label.isEmpty()) {
                        sb.append(tok.url)
                    } else {
                        appendInlineToSpannable(sb, tok.label, colors, false, null)
                    }
                    val validUrl = tok.url.startsWith("http://") ||
                        tok.url.startsWith("https://") ||
                        tok.url.startsWith("mailto:")
                    if (clickableLinks && ctx != null && validUrl) {
                        val linkColor = colors?.link ?: DARK_FALLBACK.link
                        sb.setSpan(
                            object : ClickableSpan() {
                                override fun onClick(widget: View) {
                                    onLinkOpened?.invoke()
                                    runCatching {
                                        ctx.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse(tok.url))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    }
                                }

                                override fun updateDrawState(ds: TextPaint) {
                                    super.updateDrawState(ds)
                                    ds.color = linkColor
                                    ds.isUnderlineText = true
                                }
                            },
                            start,
                            sb.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                    } else {
                        sb.setSpan(UnderlineSpan(), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        if (colors != null) {
                            sb.setSpan(ForegroundColorSpan(colors.link), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                    }
                }
            }
        }
    }
}
