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

    @Test
    fun resolveSubmitPlanHandlesStrictImeActionsMultilineAndCustomActionId() {
        val search = TextInputHelper.resolveSubmitPlan(
            actionId = 0,
            imeOptions = TextInputHelper.IME_ACTION_SEARCH,
            inputType = 1,
        )
        assertEquals(TextInputHelper.SubmitStrategy.EDITOR_ACTION, search.strategy)
        assertEquals(TextInputHelper.IME_ACTION_SEARCH, search.actionId)
        assertEquals("SEARCH", search.label)

        val multiLine = TextInputHelper.resolveSubmitPlan(
            actionId = 0,
            imeOptions = TextInputHelper.IME_ACTION_SEND,
            inputType = TextInputHelper.TYPE_TEXT_FLAG_MULTI_LINE,
        )
        assertEquals(TextInputHelper.SubmitStrategy.KEY_ENTER, multiLine.strategy)

        val noEnter = TextInputHelper.resolveSubmitPlan(
            actionId = 0,
            imeOptions = TextInputHelper.IME_ACTION_DONE or TextInputHelper.IME_FLAG_NO_ENTER_ACTION,
            inputType = 1,
        )
        assertEquals(TextInputHelper.SubmitStrategy.KEY_ENTER, noEnter.strategy)

        val customId = TextInputHelper.resolveSubmitPlan(
            actionId = 42,
            imeOptions = TextInputHelper.IME_ACTION_NONE,
            inputType = TextInputHelper.TYPE_TEXT_FLAG_MULTI_LINE,
        )
        assertEquals(TextInputHelper.SubmitStrategy.EDITOR_ACTION, customId.strategy)
        assertEquals(42, customId.actionId)
    }

    @Test
    fun explicitTargetRefDoesNotMatchHandlesOrEmails() {
        assertTrue(TextInputHelper.isExplicitTargetRef("@e1"))
        assertTrue(TextInputHelper.isExplicitTargetRef("@e42"))
        assertTrue(TextInputHelper.isExplicitTargetRef("@focused"))
        assertTrue(TextInputHelper.isExplicitTargetRef("@FOCUSED"))
        assertFalse(TextInputHelper.isExplicitTargetRef("@alice"))
        assertFalse(TextInputHelper.isExplicitTargetRef("@everyone"))
        assertFalse(TextInputHelper.isExplicitTargetRef("@e"))
    }

    @Test
    fun shouldHideSoftKeyboardYieldsForOwnAppOverlayHoldProtectedAppAndLockscreen() {
        assertTrue(
            TextInputHelper.shouldHideSoftKeyboard(
                automationActive = true,
                inOwnApp = false,
                overlayInputHoldActive = false,
                inProtectedApp = false,
                deviceLocked = false,
            ),
        )
        assertFalse(
            TextInputHelper.shouldHideSoftKeyboard(
                automationActive = false,
                inOwnApp = false,
                overlayInputHoldActive = false,
                inProtectedApp = false,
                deviceLocked = false,
            ),
        )
        assertFalse(
            TextInputHelper.shouldHideSoftKeyboard(
                automationActive = true,
                inOwnApp = true,
                overlayInputHoldActive = false,
                inProtectedApp = false,
                deviceLocked = false,
            ),
        )
        assertFalse(
            TextInputHelper.shouldHideSoftKeyboard(
                automationActive = true,
                inOwnApp = false,
                overlayInputHoldActive = true,
                inProtectedApp = false,
                deviceLocked = false,
            ),
        )
        assertFalse(
            TextInputHelper.shouldHideSoftKeyboard(
                automationActive = true,
                inOwnApp = false,
                overlayInputHoldActive = false,
                inProtectedApp = true,
                deviceLocked = false,
            ),
        )
        assertFalse(
            TextInputHelper.shouldHideSoftKeyboard(
                automationActive = true,
                inOwnApp = false,
                overlayInputHoldActive = false,
                inProtectedApp = false,
                deviceLocked = true,
            ),
        )
    }
}
