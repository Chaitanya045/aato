package page.sharath.aato.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ShellCommandParserTest {

    @Test
    fun quotedCurrencyAndMetacharsStayOnFastPathWithoutExpansion() {
        val parsed = ShellCommandParser.parseFastPathChain(
            """phone type @e3 "Sushi under $25; tip | 10%" --clear --submit && phone tap_text "Apply Filter"""",
        )
        assertNotNull(parsed)
        assertEquals(2, parsed!!.tokens.size)
        assertEquals(
            listOf("phone", "type", "@e3", "Sushi under $25; tip | 10%", "--clear", "--submit"),
            parsed.tokens[0],
        )
        assertEquals(listOf("phone", "tap_text", "Apply Filter"), parsed.tokens[1])
    }

    @Test
    fun preservesEmptyQuotedStringAndEscapedQuotesAndPosixApostrophe() {
        val emptyClear = ShellCommandParser.parseFastPathChain("""phone type @e4 "" --clear""")
        assertNotNull(emptyClear)
        assertEquals(listOf("phone", "type", "@e4", "", "--clear"), emptyClear!!.tokens[0])

        val escaped = ShellCommandParser.parseFastPathChain("""phone type @e1 "Say \"hi\"" --submit""")
        assertNotNull(escaped)
        assertEquals(listOf("phone", "type", "@e1", """Say "hi"""", "--submit"), escaped!!.tokens[0])

        val posix = ShellCommandParser.parseFastPathChain("""phone type @e1 'it'\''s $50' --clear""")
        assertNotNull(posix)
        assertEquals(listOf("phone", "type", "@e1", "it's $50", "--clear"), posix!!.tokens[0])
    }

    @Test
    fun unquotedPipesRedirectsSubshellsAndNonFastCommandsFallBackToSh() {
        assertNull(ShellCommandParser.parseFastPathChain("phone snap | grep Settings"))
        assertNull(ShellCommandParser.parseFastPathChain("phone snap; phone state"))
        assertNull(ShellCommandParser.parseFastPathChain("phone type @e1 \"\$(date)\""))
        assertNull(ShellCommandParser.parseFastPathChain("phone type @e1 \$HOME"))
        assertNull(ShellCommandParser.parseFastPathChain("ls /memory && phone snap"))
        assertNull(ShellCommandParser.parseFastPathChain("phone type @e1 \"unterminated"))
    }
}
