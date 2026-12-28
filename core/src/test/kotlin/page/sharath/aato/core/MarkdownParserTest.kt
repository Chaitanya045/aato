package page.sharath.aato.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {

    @Test
    fun parsesAllBlockTypesCleanly() {
        val md = """
            # Weekly Spend
            Here is your **summary** with `AED 420` total.

            - Food: **AED 250**
              - Coffee: *AED 40*
            1. Rent paid
            2) Utilities pending

            > Note: _All card alerts_ are up to date.

            | Category | Amount |
            | --- | ---: |
            | Dining | AED 250 |
            | Transit | AED 170 |

            ---

            ```kotlin
            val total = 250 + 170
            ```
        """.trimIndent()

        val blocks = MarkdownParser.parseBlocks(md)
        assertEquals(10, blocks.size)
        assertEquals(MarkdownBlock.Heading(1, "Weekly Spend"), blocks[0])
        assertEquals(MarkdownBlock.Paragraph("Here is your **summary** with `AED 420` total."), blocks[1])
        assertEquals(MarkdownBlock.BulletItem("Food: **AED 250**", indentLevel = 0), blocks[2])
        assertEquals(MarkdownBlock.BulletItem("Coffee: *AED 40*", indentLevel = 1), blocks[3])
        assertEquals(MarkdownBlock.NumberedItem("1", "Rent paid", indentLevel = 0), blocks[4])
        assertEquals(MarkdownBlock.NumberedItem("2", "Utilities pending", indentLevel = 0), blocks[5])
        assertEquals(MarkdownBlock.Quote("Note: _All card alerts_ are up to date."), blocks[6])
        assertEquals(
            MarkdownBlock.Table(
                headers = listOf("Category", "Amount"),
                rows = listOf(listOf("Dining", "AED 250"), listOf("Transit", "AED 170")),
            ),
            blocks[7],
        )
        assertEquals(MarkdownBlock.Divider, blocks[8])
        assertEquals(MarkdownBlock.CodeBlock("kotlin", "val total = 250 + 170"), blocks[9])
    }

    @Test
    fun parsesInlineTokensAndPreservesSnakeCase() {
        val raw = "Check **bold with `code`**, ***urgent***, ~~old~~, _italic_, foo_bar_baz, and [Docs](https://aato.sharath.page)."
        val tokens = MarkdownParser.parseInline(raw)

        assertTrue(tokens.any { it is MarkdownInline.Bold })
        assertTrue(tokens.any { it is MarkdownInline.BoldItalic })
        assertTrue(tokens.any { it is MarkdownInline.Strike })
        assertTrue(tokens.any { it is MarkdownInline.Italic })
        assertTrue(tokens.any { it is MarkdownInline.Link && it.url == "https://aato.sharath.page" })

        val plain = MarkdownParser.inlineToPlainText(tokens)
        assertEquals("Check bold with code, urgent, old, italic, foo_bar_baz, and Docs.", plain)
        assertFalse(plain.contains("**"))
        assertFalse(plain.contains("~~"))
        assertFalse(plain.contains("https://"))
    }

    @Test
    fun plainSummaryStripsMarkdownNoiseForNotificationsAndBanners() {
        val md = """
            ## Flight Confirmed
            - **Booking:** `EK-204`
            - See [Itinerary](https://emirates.com/trip)
        """.trimIndent()

        val summary = MarkdownParser.toPlainSummary(md)
        assertEquals("Flight Confirmed · • Booking: EK-204 · • See Itinerary", summary)
        assertTrue(MarkdownParser.hasRichMarkdown(md))
        assertFalse(MarkdownParser.hasRichMarkdown("Simple plain text confirmation"))
    }
}
