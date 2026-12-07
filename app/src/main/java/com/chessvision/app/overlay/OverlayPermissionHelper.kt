package com.chessvision.app.overlay

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/**
 * Dynamically inspects `SYSTEM_ALERT_WINDOW` permission and creates the Android settings intent
 * guiding the user to grant overlay drawing permission.
 */
object OverlayPermissionHelper {

    fun canDrawOverlays(context: Context): Boolean {
        return Settings.canDrawOverlays(context)
    }

    fun createOverlaySettingsIntent(context: Context): Intent {
        val packageUri = Uri.parse("package:${context.packageName}")
        val overlayIntent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri)
        return if (overlayIntent.resolveActivity(context.packageManager) != null) {
            overlayIntent
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        }
    }
}
