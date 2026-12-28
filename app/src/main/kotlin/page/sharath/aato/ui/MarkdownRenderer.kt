package page.sharath.aato.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import page.sharath.aato.core.MarkdownBlock
import page.sharath.aato.core.MarkdownInline
import page.sharath.aato.core.MarkdownParser
import page.sharath.aato.ui.theme.AatoColors
import page.sharath.aato.ui.theme.TABULAR_NUMS

private const val STREAM_CARET_ID = "aato_stream_caret"

/**
 * Bruv-caliber block-level Markdown renderer with hanging-indent lists, recessed copyable code cards,
 * blockquotes, horizontally scrollable tables, real clickable `LinkAnnotation.Url` links, and
 * an optional inline blinking 2dp streaming caret.
 */
@Composable
fun AatoMarkdown(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = AatoColors.Ink,
    fontSize: TextUnit = 15.5.sp,
    lineHeight: TextUnit = 24.sp,
    streaming: Boolean = false,
) {
    val blocks = remember(text) { parseMarkdownBlocks(text) }
    val linkColor = if (AatoColors.IsDark) AatoColors.Emerald else AatoColors.Blue
    val codeBg = AatoColors.SurfaceRaised
    val inkColor = AatoColors.Ink
    val caretColor = AatoColors.Primary

    val inlineCaretMap: Map<String, InlineTextContent> = if (streaming) {
        remember(caretColor, fontSize) {
            mapOf(
                STREAM_CARET_ID to InlineTextContent(
                    placeholder = Placeholder(
                        width = 6.sp,
                        height = fontSize,
                        placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
                    ),
                ) {
                    StreamingCaret(color = caretColor)
                },
            )
        }
    } else {
        emptyMap()
    }

    if (blocks.isEmpty()) {
        if (streaming) {
            Box(modifier = modifier.height(lineHeight.value.dp), contentAlignment = Alignment.CenterStart) {
                StreamingCaret(color = caretColor)
            }
        }
        return
    }

    val lastIndex = blocks.lastIndex

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        blocks.forEachIndexed { idx, block ->
            val attachCaret = streaming && idx == lastIndex
            when (block) {
                is MarkdownBlock.Heading -> {
                    val (hSize, hLine, tracking, topPad) = when (block.level) {
                        1 -> HeadingMetrics(19.sp, 25.sp, (-0.35).sp, 4.dp)
                        2 -> HeadingMetrics(17.sp, 23.sp, (-0.25).sp, 3.dp)
                        else -> HeadingMetrics(15.5.sp, 22.sp, (-0.15).sp, 2.dp)
                    }
                    val annotated = remember(block.text, attachCaret, inkColor, linkColor, codeBg) {
                        buildInlineMarkdown(
                            raw = block.text,
                            inkColor = inkColor,
                            linkColor = linkColor,
                            codeBg = codeBg,
                            appendCaret = attachCaret,
                        )
                    }
                    Text(
                        text = annotated,
                        inlineContent = inlineCaretMap,
                        style = TextStyle(
                            color = inkColor,
                            fontSize = hSize,
                            lineHeight = hLine,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = tracking,
                        ),
                        modifier = Modifier.padding(top = topPad),
                    )
                }

                is MarkdownBlock.Paragraph -> {
                    val annotated = remember(block.text, attachCaret, inkColor, linkColor, codeBg) {
                        buildInlineMarkdown(
                            raw = block.text,
                            inkColor = inkColor,
                            linkColor = linkColor,
                            codeBg = codeBg,
                            appendCaret = attachCaret,
                        )
                    }
                    Text(
                        text = annotated,
                        inlineContent = inlineCaretMap,
                        style = TextStyle(
                            color = color,
                            fontSize = fontSize,
                            lineHeight = lineHeight,
                        ),
                    )
                }

                is MarkdownBlock.BulletItem -> {
                    val annotated = remember(block.text, attachCaret, inkColor, linkColor, codeBg) {
                        buildInlineMarkdown(
                            raw = block.text,
                            inkColor = inkColor,
                            linkColor = linkColor,
                            codeBg = codeBg,
                            appendCaret = attachCaret,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (block.indentLevel * 14).dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier.width(18.dp),
                            contentAlignment = Alignment.TopStart,
                        ) {
                            Text(
                                text = "•",
                                color = AatoColors.Muted,
                                fontSize = fontSize,
                                lineHeight = lineHeight,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Text(
                            text = annotated,
                            inlineContent = inlineCaretMap,
                            style = TextStyle(
                                color = color,
                                fontSize = fontSize,
                                lineHeight = lineHeight,
                            ),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                is MarkdownBlock.NumberedItem -> {
                    val annotated = remember(block.text, attachCaret, inkColor, linkColor, codeBg) {
                        buildInlineMarkdown(
                            raw = block.text,
                            inkColor = inkColor,
                            linkColor = linkColor,
                            codeBg = codeBg,
                            appendCaret = attachCaret,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (block.indentLevel * 14).dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier.width(24.dp),
                            contentAlignment = Alignment.TopStart,
                        ) {
                            Text(
                                text = "${block.number}.",
                                style = TextStyle(
                                    color = AatoColors.SubInk,
                                    fontSize = (fontSize.value - 0.5f).sp,
                                    lineHeight = lineHeight,
                                    fontWeight = FontWeight.Medium,
                                    fontFeatureSettings = TABULAR_NUMS,
                                ),
                            )
                        }
                        Text(
                            text = annotated,
                            inlineContent = inlineCaretMap,
                            style = TextStyle(
                                color = color,
                                fontSize = fontSize,
                                lineHeight = lineHeight,
                            ),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                is MarkdownBlock.CodeBlock -> {
                    MarkdownCodeCard(
                        language = block.language,
                        code = block.code,
                        streaming = attachCaret,
                    )
                }

                is MarkdownBlock.Quote -> {
                    val annotated = remember(block.text, attachCaret, inkColor, linkColor, codeBg) {
                        buildInlineMarkdown(
                            raw = block.text,
                            inkColor = inkColor,
                            linkColor = linkColor,
                            codeBg = codeBg,
                            appendCaret = attachCaret,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min)
                            .padding(vertical = 2.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(2.5.dp)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(2.dp))
                                .background(AatoColors.Muted.copy(alpha = 0.72f)),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = annotated,
                            inlineContent = inlineCaretMap,
                            style = TextStyle(
                                color = AatoColors.SubInk,
                                fontSize = (fontSize.value - 0.5f).sp,
                                lineHeight = (lineHeight.value - 1f).sp,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .padding(vertical = 1.dp),
                        )
                    }
                }

                is MarkdownBlock.Table -> {
                    MarkdownTableCard(
                        headers = block.headers,
                        rows = block.rows,
                        inkColor = inkColor,
                        linkColor = linkColor,
                        codeBg = codeBg,
                    )
                    if (attachCaret) {
                        StreamingCaret(color = caretColor)
                    }
                }

                MarkdownBlock.Divider -> {
                    AatoHairlineDivider(
                        startInset = 0.dp,
                        endInset = 0.dp,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
            }
        }
    }
}

private data class HeadingMetrics(
    val fontSize: TextUnit,
    val lineHeight: TextUnit,
    val tracking: TextUnit,
    val topPadding: androidx.compose.ui.unit.Dp,
)

@Composable
private fun StreamingCaret(color: Color) {
    val transition = rememberInfiniteTransition(label = "aato_stream_caret")
    val alpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 520),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "caret_alpha",
    )
    Box(
        modifier = Modifier
            .padding(start = 2.dp)
            .width(2.dp)
            .height(15.dp)
            .clip(RoundedCornerShape(1.dp))
            .background(color.copy(alpha = alpha)),
    )
}

@Composable
private fun MarkdownCodeCard(
    language: String,
    code: String,
    streaming: Boolean,
) {
    val context = LocalContext.current
    val view = LocalView.current
    var copied by remember(code) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    val shape = RoundedCornerShape(14.dp)
    val label = language.trim().lowercase().ifBlank { "code" }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .boneSurface(
                shape = shape,
                background = AatoColors.CodeSurface,
                border = AatoColors.SurfaceBorder,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                color = AatoColors.SubInk,
                fontSize = 11.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.3.sp,
            )
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .aatoPress(pressedScale = 0.94f) {
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        cm?.setPrimaryClip(ClipData.newPlainText(label, code))
                        AatoHaptics.confirm(view)
                        copied = true
                    }
                    .padding(horizontal = 7.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (copied) {
                    CheckIcon(color = AatoColors.Emerald, size = 12.dp)
                    Text(
                        text = "Copied",
                        color = AatoColors.Emerald,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                } else {
                    CopyIcon(color = AatoColors.SubInk, size = 12.dp)
                    Text(
                        text = "Copy",
                        color = AatoColors.SubInk,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
        AatoHairlineDivider(startInset = 0.dp, endInset = 0.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                text = code,
                style = TextStyle(
                    color = AatoColors.Ink,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.5.sp,
                    lineHeight = 19.sp,
                ),
            )
            if (streaming) {
                StreamingCaret(color = AatoColors.Primary)
            }
        }
    }
}

@Composable
private fun MarkdownTableCard(
    headers: List<String>,
    rows: List<List<String>>,
    inkColor: Color,
    linkColor: Color,
    codeBg: Color,
) {
    val colCount = maxOf(headers.size, rows.maxOfOrNull { it.size } ?: 0)
    if (colCount == 0) return

    val colWidths = remember(headers, rows, colCount) {
        List(colCount) { col ->
            val headerLen = headers.getOrNull(col)?.length ?: 0
            val maxRowLen = rows.maxOfOrNull { it.getOrNull(col)?.length ?: 0 } ?: 0
            val chars = maxOf(headerLen, maxRowLen)
            (chars * 7.8f + 28f).coerceIn(88f, 220f).dp
        }
    }

    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .boneSurface(
                shape = shape,
                background = AatoColors.Surface,
                border = AatoColors.SurfaceBorder,
            )
            .horizontalScroll(rememberScrollState()),
    ) {
        Column {
            // Header row
            Row(
                modifier = Modifier
                    .background(AatoColors.SurfaceRaised)
                    .padding(vertical = 8.dp),
            ) {
                for (c in 0 until colCount) {
                    val cell = headers.getOrNull(c).orEmpty()
                    Text(
                        text = buildInlineMarkdown(cell, inkColor, linkColor, codeBg, appendCaret = false),
                        style = TextStyle(
                            color = AatoColors.Ink,
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        modifier = Modifier
                            .width(colWidths[c])
                            .padding(horizontal = 12.dp),
                    )
                }
            }
            rows.forEach { row ->
                AatoHairlineDivider(startInset = 0.dp, endInset = 0.dp)
                Row(modifier = Modifier.padding(vertical = 8.dp)) {
                    for (c in 0 until colCount) {
                        val cell = row.getOrNull(c).orEmpty()
                        Text(
                            text = buildInlineMarkdown(cell, inkColor, linkColor, codeBg, appendCaret = false),
                            style = TextStyle(
                                color = AatoColors.SubInk,
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp,
                            ),
                            modifier = Modifier
                                .width(colWidths[c])
                                .padding(horizontal = 12.dp),
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Block & Inline Markdown Delegation (powered by :core MarkdownParser)
// ---------------------------------------------------------------------------

fun parseMarkdownBlocks(raw: String): List<MarkdownBlock> = MarkdownParser.parseBlocks(raw)

private fun buildInlineMarkdown(
    raw: String,
    inkColor: Color,
    linkColor: Color,
    codeBg: Color,
    appendCaret: Boolean,
): AnnotatedString = buildAnnotatedString {
    appendInlineTokens(
        tokens = MarkdownParser.parseInline(raw),
        inkColor = inkColor,
        linkColor = linkColor,
        codeBg = codeBg,
    )
    if (appendCaret) {
        appendInlineContent(STREAM_CARET_ID, " ")
    }
}

private fun AnnotatedString.Builder.appendInlineTokens(
    tokens: List<MarkdownInline>,
    inkColor: Color,
    linkColor: Color,
    codeBg: Color,
) {
    val linkStyles = TextLinkStyles(
        style = SpanStyle(
            color = linkColor,
            textDecoration = TextDecoration.Underline,
        ),
    )

    for (tok in tokens) {
        when (tok) {
            is MarkdownInline.Text -> append(tok.text)
            is MarkdownInline.Bold -> {
                pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = inkColor))
                appendInlineTokens(tok.children, inkColor, linkColor, codeBg)
                pop()
            }
            is MarkdownInline.Italic -> {
                pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                appendInlineTokens(tok.children, inkColor, linkColor, codeBg)
                pop()
            }
            is MarkdownInline.BoldItalic -> {
                pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold, fontStyle = FontStyle.Italic, color = inkColor))
                appendInlineTokens(tok.children, inkColor, linkColor, codeBg)
                pop()
            }
            is MarkdownInline.Strike -> {
                pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                appendInlineTokens(tok.children, inkColor, linkColor, codeBg)
                pop()
            }
            is MarkdownInline.Code -> {
                pushStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = codeBg,
                        color = inkColor,
                        fontSize = 13.sp,
                    ),
                )
                append(" ${tok.code} ")
                pop()
            }
            is MarkdownInline.Link -> {
                val url = tok.url
                if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("mailto:")) {
                    pushLink(LinkAnnotation.Url(url = url, styles = linkStyles))
                    if (tok.label.isEmpty()) append(url) else appendInlineTokens(tok.label, inkColor, linkColor, codeBg)
                    pop()
                } else {
                    pushStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
                    if (tok.label.isEmpty()) append(url) else appendInlineTokens(tok.label, inkColor, linkColor, codeBg)
                    pop()
                }
            }
        }
    }
}
