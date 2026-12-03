package io.github.channelramble.multiappaudio

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.window.OnBackInvokedDispatcher

/**
 * The App volume panel as a screen of its own, over whatever app is open: how it opens from the
 * App volume notification and from the main screen. The panel itself is [MixerPanel]; the Quick
 * Settings tile shows the same panel in a dialog instead ([MixerDialog]).
 */
class MixerActivity : Activity() {

    private lateinit var panel: MixerPanel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        }
        // Edge-to-edge everywhere (Android 15+ enforces it anyway): the sheet runs under the
        // status or navigation bar and pads itself from the insets.
        if (Build.VERSION.SDK_INT < 35) {
            @Suppress("DEPRECATION")
            window.setDecorFitsSystemWindows(false)
        }
        panel = MixerPanel(this, window, object : MixerPanel.Host {
            override fun dismiss() = finish()

            override fun startActivity(intent: Intent) = this@MixerActivity.startActivity(intent)
        })
        setContentView(panel.view)
        panel.attached()
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { panel.close() }
        }
    }

    override fun onStart() {
        super.onStart()
        panel.start()
    }

    override fun onResume() {
        super.onResume()
        panel.resume()
    }

    override fun onPause() {
        super.onPause()
        panel.pause()
    }

    override fun onStop() {
        super.onStop()
        panel.stop()
        // A panel left behind (Home, screen off) would come back stale; start fresh next time.
        if (!isChangingConfigurations && !isFinishing) finish()
    }

    @Deprecated("Back before Android 13, and on 13-15 without predictive back")
    override fun onBackPressed() = panel.close()

    override fun finish() {
        super.finish()
        if (Build.VERSION.SDK_INT < 34) {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}
