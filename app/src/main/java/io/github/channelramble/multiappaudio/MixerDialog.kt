package io.github.channelramble.multiappaudio

import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.view.WindowManager

/**
 * The App volume panel in a dialog, for the Quick Settings tile (TileService.showDialog).
 *
 * A tile that opens a screen gets Android's launch animation, which the app can't turn off: the
 * tile's own background, the accent colour while the tile is lit, grows from the tile to fill the
 * screen over half a second before the new window shows (SystemUI's ActivityTransitionAnimator;
 * CustomTile hands it the tile that was tapped). For a full, opaque screen that reads as the tile
 * opening up. For this see-through panel it was a flash of colour across the whole screen. A
 * tile's dialog is simply shown, by the app itself, as the shade closes.
 *
 * A dialog isn't tied to the app in front the way a screen is (it sits above every app, under
 * the status bar and the shade), so it takes itself down when it loses the user's attention:
 * another window takes over (Home, Recents, the shade pulled down, a screen it opened itself),
 * the screen turns off, or the screen is folded, turned or re-themed (the panel is built for one
 * layout). [launch] opens another screen; from a tile that has to go through the tile itself.
 */
class MixerDialog(context: Context, private val launch: (Intent) -> Unit) :
    Dialog(context, R.style.Theme_MultiAppAudio_Mixer) {

    private lateinit var panel: MixerPanel
    private var hasFocusNow = false
    private var hadFocus = false
    private val main = Handler(Looper.getMainLooper())

    /** Focus that hasn't come back after a moment: something else has the screen. */
    private val focusGone = Runnable { if (!hasFocusNow) dismiss() }

    private val leaving = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) = dismiss()
    }

    private val reshaped = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) = dismiss()

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val window = window ?: return
        // The whole screen, under the bars too, with nothing of the dialog's own: the panel draws
        // its scrim, and pads its sheet from the insets.
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDecorFitsSystemWindows(false)
        window.attributes = window.attributes.apply {
            // A window that isn't a screen's is otherwise laid out between the bars.
            fitInsetsTypes = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        panel = MixerPanel(context, window, object : MixerPanel.Host {
            override fun dismiss() = this@MixerDialog.dismiss()

            override fun startActivity(intent: Intent) = launch(intent)
        })
        setContentView(panel.view)
        panel.attached()
    }

    override fun onStart() {
        super.onStart()
        if (!::panel.isInitialized) return
        panel.start()
        panel.resume()
        context.registerReceiver(
            leaving,
            // Not ACTION_CLOSE_SYSTEM_DIALOGS: the shade closing as this dialog shows may send it.
            IntentFilter(Intent.ACTION_SCREEN_OFF),
            Context.RECEIVER_NOT_EXPORTED,
        )
        context.applicationContext.registerComponentCallbacks(reshaped)
    }

    override fun onStop() {
        main.removeCallbacks(focusGone)
        runCatching { context.unregisterReceiver(leaving) }
        context.applicationContext.unregisterComponentCallbacks(reshaped)
        if (::panel.isInitialized) {
            panel.pause()
            panel.stop()
        }
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        hasFocusNow = hasFocus
        main.removeCallbacks(focusGone)
        // Only once it has had it: it is shown while the shade, which has the focus, still closes.
        // And not for a blink: focus can pass through another window on its way back.
        if (hasFocus) hadFocus = true else if (hadFocus) main.postDelayed(focusGone, FOCUS_GONE_MS)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::panel.isInitialized) panel.close() else dismiss()
    }

    private companion object {
        const val FOCUS_GONE_MS = 300L
    }
}
