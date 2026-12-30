package page.sharath.aato.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.os.SystemClock
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import androidx.annotation.RequiresApi
import page.sharath.aato.core.TextInputHelper

/**
 * API 33+ Accessibility InputMethod bridge (`FLAG_INPUT_METHOD_EDITOR`).
 *
 * Activated dynamically only during active agent/MCP sessions so idle banking/RASP
 * profiles stay clean and the user's system keyboard is never switched or modified.
 */
@RequiresApi(33)
class AatoAccessibilityIme(
    service: AccessibilityService,
) : InputMethod(service) {

    private val ownPackageName: String = service.packageName

    @Volatile
    var currentEditor: EditorInfo? = null
        private set

    @Volatile
    var inputStarted: Boolean = false
        private set

    @Volatile
    var inputGeneration: Long = 0L
        private set

    data class SubmitResult(
        val dispatched: Boolean,
        val label: String,
    )

    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        currentEditor = attribute
        inputStarted = true
        inputGeneration++
    }

    override fun onFinishInput() {
        super.onFinishInput()
        inputStarted = false
        currentEditor = null
    }

    fun hasLiveConnectionFor(expectedPackage: String?): Boolean {
        val ic = currentInputConnection ?: return false
        val ed = currentEditor ?: return false
        if (!inputStarted) return false
        if (ed.packageName == ownPackageName && expectedPackage != ownPackageName) {
            return false
        }
        if (!expectedPackage.isNullOrBlank() && !ed.packageName.isNullOrBlank() && ed.packageName != expectedPackage) {
            return false
        }
        return true
    }

    fun currentSurroundingText(): String? {
        val ic = currentInputConnection ?: return null
        return runCatching { ic.getSurroundingText(256, 256, 0)?.text?.toString() }.getOrNull()
    }

    /**
     * Commits [text] (optionally clearing first via `selectAll` + `commitText`) through the
     * active `AccessibilityInputConnection`. Returns `true` when dispatched to a verified live
     * connection for [expectedPackage].
     */
    fun commitTextToFocused(text: String, clear: Boolean, expectedPackage: String?): Boolean {
        if (!hasLiveConnectionFor(expectedPackage)) return false
        val ic = currentInputConnection ?: return false
        if (clear) {
            ic.performContextMenuAction(android.R.id.selectAll)
            runCatching { Thread.sleep(35L) }
            ic.commitText(text, 1, null)
            if (text.isEmpty()) {
                runCatching { Thread.sleep(45L) }
                val rem = currentSurroundingText()
                if (!rem.isNullOrEmpty()) {
                    sendKey(ic, KeyEvent.KEYCODE_DEL)
                    runCatching { Thread.sleep(30L) }
                    val rem2 = currentSurroundingText()
                    if (!rem2.isNullOrEmpty()) {
                        ic.setSelection(rem2.length, rem2.length)
                        ic.deleteSurroundingText(rem2.length, 0)
                    }
                }
            }
        } else {
            // Move caret to end before appending if surrounding text exists after cursor
            val surr = runCatching { ic.getSurroundingText(256, 256, 0) }.getOrNull()
            if (surr != null) {
                val fullLen = surr.text.length
                val endPos = surr.offset + fullLen
                if (surr.selectionEnd < fullLen) {
                    ic.setSelection(endPos, endPos)
                }
            }
            ic.commitText(text, 1, null)
        }
        return true
    }

    /**
     * Dispatches the exact `EditorInfo` IME action (`SEARCH`/`GO`/`SEND`/`DONE`/`NEXT`) when
     * single-line and configured, or synthesizes a soft-keyboard `KEYCODE_ENTER` otherwise.
     */
    fun submitFocused(expectedPackage: String?): SubmitResult {
        if (!hasLiveConnectionFor(expectedPackage)) return SubmitResult(false, "NO_IC")
        val ic = currentInputConnection ?: return SubmitResult(false, "NO_IC")
        val ed = currentEditor ?: return SubmitResult(false, "NO_EDITOR")
        val plan = TextInputHelper.resolveSubmitPlan(
            actionId = ed.actionId,
            imeOptions = ed.imeOptions,
            inputType = ed.inputType,
        )
        return when (plan.strategy) {
            TextInputHelper.SubmitStrategy.EDITOR_ACTION -> {
                ic.performEditorAction(plan.actionId)
                SubmitResult(true, plan.label)
            }
            TextInputHelper.SubmitStrategy.KEY_ENTER -> {
                sendKey(
                    ic,
                    KeyEvent.KEYCODE_ENTER,
                    flags = KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE or KeyEvent.FLAG_EDITOR_ACTION,
                )
                SubmitResult(true, "ENTER")
            }
        }
    }

    private fun sendKey(ic: AccessibilityInputConnection, keyCode: Int, flags: Int = KeyEvent.FLAG_SOFT_KEYBOARD) {
        val now = SystemClock.uptimeMillis()
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0, -1, 0, flags))
        ic.sendKeyEvent(KeyEvent(now, now + 10L, KeyEvent.ACTION_UP, keyCode, 0, 0, -1, 0, flags))
    }
}
