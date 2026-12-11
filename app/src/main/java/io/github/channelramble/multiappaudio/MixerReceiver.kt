package io.github.channelramble.multiappaudio

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri

/** The App volume notification's - / + buttons. */
class MixerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_STEP) return
        val data = intent.data ?: return
        val pkg = data.getQueryParameter(PARAM_PKG) ?: return
        val up = data.getQueryParameter(PARAM_DIR) == "up"
        // The same step as the panel's, from the level the notification shows (where Music
        // balance holds the app, if it does). A button greyed out at either end still sends
        // its tap; it changes nothing, so a saved boost survives a tap on + at 100% with boost off.
        AudioControlService.stepLevelByHand(context, pkg, up)
    }

    companion object {
        private const val ACTION_STEP = "io.github.channelramble.multiappaudio.STEP_VOLUME"
        private const val PARAM_PKG = "pkg"
        private const val PARAM_DIR = "dir"

        /** The package and direction go in the data URI so every button gets its own PendingIntent. */
        fun step(context: Context, pkg: String, up: Boolean): PendingIntent {
            val data = Uri.Builder().scheme("multiappaudio").authority("step")
                .appendQueryParameter(PARAM_PKG, pkg)
                .appendQueryParameter(PARAM_DIR, if (up) "up" else "down")
                .build()
            val intent = Intent(ACTION_STEP, data, context, MixerReceiver::class.java)
            return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        }
    }
}
