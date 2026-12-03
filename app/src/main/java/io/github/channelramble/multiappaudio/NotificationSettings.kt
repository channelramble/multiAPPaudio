package io.github.channelramble.multiappaudio

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import io.github.channelramble.multiappaudio.MainStatus.Notifications

/**
 * Whether the App volume notification can show, for the main screen's Setup card and the App
 * volume panel, and the way to the settings that turn it back on.
 */
object NotificationSettings {

    /** What Android allows right now: notifications for the app, and the App volume channel. */
    fun state(context: Context): Notifications {
        val nm = context.getSystemService(NotificationManager::class.java)
        return when {
            !nm.areNotificationsEnabled() -> Notifications.BLOCKED
            nm.getNotificationChannel(MixerNotification.CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE ->
                Notifications.CHANNEL_OFF
            else -> Notifications.SHOWN
        }
    }

    /**
     * Opens the app's notification settings, or the App volume channel's when only that is off.
     * [newTask]: from a screen in a task of its own (the panel), which shouldn't host Settings.
     * [start] opens a screen, for a caller that can't do it through [context] (a tile's dialog).
     */
    fun open(context: Context, newTask: Boolean = false, start: (Intent) -> Unit = context::startActivity) {
        val intent = if (state(context) == Notifications.CHANNEL_OFF) {
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_CHANNEL_ID, MixerNotification.CHANNEL)
        } else {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        }
        intent.putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        val appInfo = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        if (newTask) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            appInfo.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { start(intent) }.onFailure { runCatching { start(appInfo) } }
    }
}
