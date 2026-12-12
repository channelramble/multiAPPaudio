package io.github.channelramble.multiappaudio

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.ContextThemeWrapper
import io.github.channelramble.multiappaudio.core.AppLabels
import io.github.channelramble.multiappaudio.core.EventLog

/** Quick Settings tile that opens the App volume panel; lit while any app isn't at 100%. */
class MixerTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val config = Config.of(this)
        val changed = config.volumes.filterValues { it != 0f }
        // Music balance looks after an app whatever its level: lit for that too.
        val balancing = config.balancing.isNotEmpty() && Config.canMeasure(this)
        tile.state = if (changed.isEmpty() && !balancing) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        // An app Music balance holds under something right now plays at another level too.
        val held = if (balancing) AudioControlService.instance?.balanceLevels.orEmpty().filter { (pkg, level) -> level < config.level(pkg) } else emptyMap()
        val apps = changed.keys + held.keys
        tile.subtitle = when (apps.size) {
            0 -> if (balancing) "Music balance on" else "All at 100%"
            1 -> apps.first().let { pkg -> MainStatus.levelText(AppLabels(packageManager).label(pkg), config.level(pkg), held[pkg]) }
            else -> "${apps.size} apps changed"
        }
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun { openPanel() } else openPanel()
    }

    /**
     * Shows the panel as the tile's dialog (see [MixerDialog] for why not as a screen). Should a
     * phone refuse the dialog, the panel opens as a screen, as it did before.
     */
    private fun openPanel() {
        try {
            showDialog(MixerDialog(ContextThemeWrapper(this, R.style.Theme_MultiAppAudio_Mixer), ::launch))
        } catch (t: Throwable) {
            AudioControlService.log.add("tile", "couldn't show the panel as a dialog (${EventLog.brief(t)}): opening it as a screen")
            launch(Intent(this, MixerActivity::class.java))
        }
    }

    /**
     * Opens a screen the way a tile may: through the tile, which closes the shade. The panel's
     * dialog calls this too, maybe after Android has let go of this service; if the tile can't do
     * it any more, the app tries by itself, which Android allows while its dialog is showing.
     */
    private fun launch(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(
                    PendingIntent.getActivity(this, intent.filterHashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                )
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        } catch (t: Throwable) {
            runCatching { applicationContext.startActivity(intent) }
        }
    }
}
