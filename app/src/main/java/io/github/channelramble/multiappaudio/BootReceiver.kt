package io.github.channelramble.multiappaudio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings

/**
 * Brings the helper back after a reboot or an app update, so per-app volume and the call /
 * Android Auto helpers keep working with nothing to re-run. (The ADB settings themselves are
 * persisted by Android and need no process at all.)
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // The receiver is exported so the system can reach it, and so can any app. Both of these
        // are protected broadcasts, which only the system can send.
        val after = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                Config.of(context).lastBootSeen = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
                "after a restart"
            }
            Intent.ACTION_MY_PACKAGE_REPLACED -> "after an update"
            else -> return
        }
        AudioControlService.refresh(context, background = after)
    }
}
