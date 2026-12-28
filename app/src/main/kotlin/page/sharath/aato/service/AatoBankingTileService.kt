package page.sharath.aato.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import page.sharath.aato.AatoApp

/**
 * Dedicated Quick Settings tile for one-tap Banking Safe Mode:
 * - While Screen Control is active: pauses Accessibility immediately (`disableSelf()` or
 *   `WRITE_SECURE_SETTINGS`) so banking apps open cleanly without digging into Settings.
 * - While paused: re-enables immediately if `WRITE_SECURE_SETTINGS` is granted, or opens
 *   Android's Accessibility Settings directly in one tap.
 */
class AatoBankingTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked || AatoControlManager.isDeviceLocked(this)) {
            unlockAndRun { handleClickUnlocked() }
            return
        }
        handleClickUnlocked()
    }

    private fun handleClickUnlocked() {
        val connected = AatoAccessibilityService.connected.value
        val enabledInSettings = AatoControlManager.isServiceEnabledInSettings(this)
        val a11yCompEnabled = AatoControlManager.isAccessibilityComponentEnabled(this)
        if (connected || enabledInSettings || (a11yCompEnabled && !AatoApp.instance.prefs.bankingPausedByUser)) {
            AatoControlManager.pauseForBanking(this)
            refreshTile()
            return
        }

        if (AatoControlManager.hasSecureSettingsPermission(this)) {
            AatoControlManager.resumeControl(this)
            refreshTile()
            return
        }

        // Launch ResumeControlActivity so AMS finishes refreshing before Settings opens & highlights Aato Control
        val resumeIntent = Intent(this, page.sharath.aato.ui.ResumeControlActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        if (Build.VERSION.SDK_INT >= 34) {
            val pi = PendingIntent.getActivity(this, 4195, resumeIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            @SuppressLint("StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(resumeIntent)
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val prefs = AatoApp.instance.prefs
        val connected = AatoAccessibilityService.connected.value
        val compEnabled = AatoControlManager.isAccessibilityComponentEnabled(this)
        val onDemand = prefs.onDemandControlEnabled && AatoControlManager.hasSecureSettingsPermission(this)
        val bankingSafe = !connected && (!prefs.deepBankingShieldEnabled || !compEnabled)

        tile.state = if (bankingSafe) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = when {
            onDemand && !connected -> "On-demand"
            bankingSafe -> "Hidden & safe"
            !connected -> "Paused"
            else -> "Tap to hide"
        }
        tile.updateTile()
    }
}
