package page.sharath.aato.core

/**
 * Pure-JVM text-input semantics shared by [AatoAccessibilityService.typeInto] and unit tests.
 *
 * Handles:
 * - Preserving existing text on `clear = false` (append) while avoiding placeholder hint text
 * - Skipping verification on masked password fields
 * - Detecting silent `ACTION_SET_TEXT` no-ops on Compose `BasicTextField` / WebView / Flutter
 */
object TextInputHelper {

    fun effectiveText(text: String?, hintText: String?, isShowingHintText: Boolean): String {
        if (isShowingHintText) return ""
        val raw = text.orEmpty()
        if (!hintText.isNullOrEmpty() && raw == hintText) return ""
        return raw
    }

    fun effectiveTextLength(text: String?, hintText: String?, isShowingHintText: Boolean): Int {
        return effectiveText(text, hintText, isShowingHintText).length
    }

    fun resolveTextForSetText(
        existingText: String?,
        hintText: String?,
        isShowingHintText: Boolean,
        newText: String,
        clear: Boolean,
        isPassword: Boolean,
    ): String {
        if (clear || isPassword) return newText
        val current = effectiveText(existingText, hintText, isShowingHintText)
        if (current.isEmpty()) return newText
        return current + newText
    }

    fun didSetTextApply(
        beforeText: String?,
        beforeShowingHint: Boolean,
        afterText: String?,
        afterShowingHint: Boolean,
        requestedText: String,
        clear: Boolean,
        isPassword: Boolean,
        hintText: String? = null,
    ): Boolean {
        if (isPassword) return true
        val before = effectiveText(beforeText, hintText, beforeShowingHint)
        val after = effectiveText(afterText, hintText, afterShowingHint)

        if (requestedText.isEmpty()) {
            return if (clear) after.isEmpty() else true
        }
        if (after == requestedText) return true
        // Accept trimmed equality only when text genuinely changed (or already matched before),
        // so appending whitespace ("dark" -> "dark ") that silently no-ops ("dark") returns false.
        if (after.trim() == requestedText.trim() && (after != before || requestedText == before)) return true
        // Accept formatted / trimmed / max-length-clamped fields when text genuinely mutated
        if (after != before && after.isNotEmpty()) return true
        return false
    }
}
