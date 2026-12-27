package page.sharath.aato.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextInputHelperTest {

    @Test
    fun resolveTextAppendsWhenClearFalseAndIgnoresHintOrPassword() {
        assertEquals(
            "dark theme",
            TextInputHelper.resolveTextForSetText(
                existingText = "dark",
                hintText = "Search settings",
                isShowingHintText = false,
                newText = " theme",
                clear = false,
                isPassword = false,
            ),
        )
        assertEquals(
            "fresh",
            TextInputHelper.resolveTextForSetText(
                existingText = "dark",
                hintText = "Search settings",
                isShowingHintText = false,
                newText = "fresh",
                clear = true,
                isPassword = false,
            ),
        )
        assertEquals(
            "hello",
            TextInputHelper.resolveTextForSetText(
                existingText = "Search settings",
                hintText = "Search settings",
                isShowingHintText = true,
                newText = "hello",
                clear = false,
                isPassword = false,
            ),
        )
        assertEquals(
            "hello",
            TextInputHelper.resolveTextForSetText(
                existingText = "Search settings",
                hintText = "Search settings",
                isShowingHintText = false,
                newText = "hello",
                clear = false,
                isPassword = false,
            ),
        )
        assertEquals(
            "s3cr3t",
            TextInputHelper.resolveTextForSetText(
                existingText = "••••",
                hintText = "Password",
                isShowingHintText = false,
                newText = "s3cr3t",
                clear = false,
                isPassword = true,
            ),
        )
    }

    @Test
    fun didSetTextApplyDetectsSilentComposeWebViewNoOpsAndAcceptsFormattedText() {
        assertFalse(
            TextInputHelper.didSetTextApply(
                beforeText = "Type here",
                beforeShowingHint = true,
                afterText = "Type here",
                afterShowingHint = true,
                requestedText = "hello_webview",
                clear = true,
                isPassword = false,
            ),
        )
        assertFalse(
            TextInputHelper.didSetTextApply(
                beforeText = "dark",
                beforeShowingHint = false,
                afterText = "dark",
                afterShowingHint = false,
                requestedText = "dark theme",
                clear = false,
                isPassword = false,
            ),
        )
        assertTrue(
            TextInputHelper.didSetTextApply(
                beforeText = "dark",
                beforeShowingHint = false,
                afterText = "dark theme",
                afterShowingHint = false,
                requestedText = "dark theme",
                clear = false,
                isPassword = false,
            ),
        )
        assertTrue(
            TextInputHelper.didSetTextApply(
                beforeText = "",
                beforeShowingHint = false,
                afterText = "(415) 555-1234",
                afterShowingHint = false,
                requestedText = "4155551234",
                clear = true,
                isPassword = false,
            ),
        )
        assertTrue(
            TextInputHelper.didSetTextApply(
                beforeText = "dark",
                beforeShowingHint = false,
                afterText = "dark",
                afterShowingHint = false,
                requestedText = "dark",
                clear = true,
                isPassword = false,
            ),
        )
        assertTrue(
            TextInputHelper.didSetTextApply(
                beforeText = "••••",
                beforeShowingHint = false,
                afterText = "••••",
                afterShowingHint = false,
                requestedText = "pass",
                clear = true,
                isPassword = true,
            ),
        )
        assertFalse(
            TextInputHelper.didSetTextApply(
                beforeText = "dark",
                beforeShowingHint = false,
                afterText = "dark",
                afterShowingHint = false,
                requestedText = "dark ",
                clear = false,
                isPassword = false,
            ),
        )
        assertTrue(
            TextInputHelper.didSetTextApply(
                beforeText = "dark",
                beforeShowingHint = false,
                afterText = "Search settings",
                afterShowingHint = false,
                requestedText = "",
                clear = true,
                isPassword = false,
                hintText = "Search settings",
            ),
        )
        assertFalse(
            TextInputHelper.didSetTextApply(
                beforeText = "dark",
                beforeShowingHint = false,
                afterText = "dark",
                afterShowingHint = false,
                requestedText = "",
                clear = true,
                isPassword = false,
                hintText = "Search settings",
            ),
        )
        assertEquals(0, TextInputHelper.effectiveTextLength("Search settings", "Search settings", false))
        assertEquals(4, TextInputHelper.effectiveTextLength("dark", "Search settings", false))
    }
}
