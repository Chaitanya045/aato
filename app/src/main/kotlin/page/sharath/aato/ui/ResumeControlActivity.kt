package page.sharath.aato.ui

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import page.sharath.aato.service.AatoControlManager

/**
 * Lightweight transparent activity launched directly via `PendingIntent.getActivity` from the
 * "Control paused" notification. Using a real Activity instead of a BroadcastReceiver avoids
 * Android 12–16's notification trampoline block so zero-ADB / zero-Shizuku users can jump straight
 * to and highlight Aato Control in 1 tap from the notification shade.
 *
 * Waits off the main thread for `AccessibilityManagerService` to refresh its installed-service list
 * after Deep Banking Shield re-enables the component so Settings always finds & highlights Aato.
 */
class ResumeControlActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
        if (AatoControlManager.isDeviceLocked(this)) {
            finishWithoutTransition()
            return
        }

        val appCtx = applicationContext
        Thread {
            AatoControlManager.ensureAccessibilityComponentEnabled(appCtx, waitForAms = true)
            AatoControlManager.resumeNotificationListener(appCtx)
            val autoResumed = if (AatoControlManager.hasSecureSettingsPermission(appCtx)) {
                AatoControlManager.resumeControl(appCtx)
            } else {
                false
            }
            runOnUiThread {
                if (!autoResumed && !isFinishing && !isDestroyed) {
                    AatoControlManager.openAccessibilitySettingsForAato(this, waitForAms = false)
                    AatoControlManager.requestTileRefresh(appCtx)
                }
                if (!isFinishing && !isDestroyed) {
                    finishWithoutTransition()
                }
            }
        }.start()
    }

    private fun finishWithoutTransition() {
        finish()
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}
