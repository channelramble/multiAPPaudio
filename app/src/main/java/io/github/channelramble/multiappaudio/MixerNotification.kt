package io.github.channelramble.multiappaudio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.widget.RemoteViews
import io.github.channelramble.multiappaudio.core.ActiveApps
import io.github.channelramble.multiappaudio.core.AppLabels
import io.github.channelramble.multiappaudio.core.AppVolumes

/**
 * The helper's foreground notification, which doubles as the quick volume control. Collapsed, it
 * lists what's playing with each app's level; expanded, each app gets - / + buttons; tapping it
 * opens the slider panel ([MixerActivity]). With the App volume notification switched off it is a
 * plain one instead ([buildHelper]): a running helper must show a notification.
 */
class MixerNotification(private val context: Context, private val labels: AppLabels) {

    private val icons = HashMap<String, Bitmap?>()

    /** Drops the icons loaded so far, so an updated app's new icon shows. Service thread only: icons are only loaded there. */
    fun forgetIcons() = icons.clear()

    fun createChannel() {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.mixer_title), NotificationManager.IMPORTANCE_LOW).apply {
                description = "Per-app volume controls. Also keeps the per-app volume and Android Auto helpers running."
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(HELPER_CHANNEL, "Background helper", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Shown instead of the App volume controls when they're switched off and a helper still runs " +
                    "(app levels, Android Auto, calls)."
                setShowBadge(false)
            }
        )
        // 0.2.0's minimized "Background helper" channel; this one replaces it.
        nm.deleteNotificationChannel(OLD_CHANNEL)
        // The 0.6.0-rc3 test build's plain helper channel.
        nm.deleteNotificationChannel("background_helper")
    }

    /**
     * [readable]: whether the last `dumpsys audio` read worked (see AudioDump.lastFailure).
     * [maxPercent]: top of the range, 100 or 200 (Config.maxPercent).
     */
    fun build(
        apps: List<ActiveApps.App>, volumes: Map<String, Float>, hasDump: Boolean, readable: Boolean, maxPercent: Int,
        silentOutput: Boolean = false,
    ): Notification {
        val shown = rows(apps)
        val more = apps.size - shown.size
        val summary = when {
            !hasDump -> "Grant DUMP over ADB to see which apps are playing"
            !readable -> "Can't see which apps are playing. Open the app for details"
            shown.isEmpty() -> "Nothing playing right now"
            // The phone's own media volume, which a car without volume sync never raises for you.
            silentOutput -> SILENT_OUTPUT
            else -> summary(shown, more) { summaryText(it, labels.label(it.pkg), percent(volumes, it.pkg)) }
        }
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_mixer)
            .setContentTitle(context.getString(R.string.mixer_title))
            .setContentText(summary)
            .setContentIntent(openPanel(context))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (shown.isNotEmpty()) {
            // Only the expanded view is custom; collapsed keeps the standard title + summary.
            builder.setStyle(Notification.DecoratedCustomViewStyle())
                .setCustomBigContentView(expanded(shown, volumes, maxPercent, hint(silentOutput, more)))
        }
        return builder.build()
    }

    /**
     * The notification while the App volume notification is switched off but a helper still
     * needs to run. [text] says which helpers (see [helperText]), or warns of a silent output.
     * No list and no buttons, so nothing in it can go stale. Tapping it opens the app.
     */
    fun buildHelper(text: String): Notification = Notification.Builder(context, HELPER_CHANNEL)
        .setSmallIcon(R.drawable.ic_mixer)
        .setContentTitle(context.getString(R.string.app_name))
        .setContentText(text)
        .setContentIntent(
            PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        )
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .build()

    private fun expanded(apps: List<ActiveApps.App>, volumes: Map<String, Float>, maxPercent: Int, hint: String): RemoteViews {
        val root = RemoteViews(context.packageName, R.layout.mixer_notification)
        for (app in apps) {
            val name = labels.label(app.pkg)
            val percent = percent(volumes, app.pkg)
            val row = RemoteViews(context.packageName, R.layout.mixer_notification_row)
            icon(app.pkg)?.let { row.setImageViewBitmap(R.id.icon, it) }
            row.setTextViewText(R.id.name, rowName(app, name))
            row.setTextViewText(R.id.percent, percentText(percent))
            row.setProgressBar(R.id.level, maxPercent, percent, false)
            row.setOnClickPendingIntent(R.id.down, MixerReceiver.step(context, app.pkg, up = false))
            row.setOnClickPendingIntent(R.id.up, MixerReceiver.step(context, app.pkg, up = true))
            row.setContentDescription(R.id.down, "$name quieter")
            row.setContentDescription(R.id.up, "$name louder")
            row.setFloat(R.id.down, "setAlpha", if (percent > 0) 1f else DISABLED_ALPHA)
            row.setFloat(R.id.up, "setAlpha", if (percent < maxPercent) 1f else DISABLED_ALPHA)
            root.addView(R.id.rows, row)
        }
        root.setTextViewText(R.id.hint, hint)
        return root
    }

    private fun icon(pkg: String): Bitmap? = icons.getOrPut(pkg) {
        runCatching {
            val drawable = context.packageManager.getApplicationIcon(pkg)
            val px = (ICON_DP * context.resources.displayMetrics.density).toInt()
            Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).also {
                drawable.setBounds(0, 0, px, px)
                drawable.draw(Canvas(it))
            }
        }.getOrNull()
    }

    companion object {
        const val CHANNEL = "app_volume"
        const val HELPER_CHANNEL = "helper_running"
        const val SILENT_OUTPUT = "Phone media volume is at 0 on this output. Turn it up on the phone"

        /**
         * An app Android silences (the Mute apps command): nothing it plays is heard at any level.
         * Not "Muted" alone, which is what an app's own level at 0% reads as.
         */
        const val MUTED_BY_ANDROID = "Muted by Android"

        /** An app whose level can't reach its audio (see ActiveApps.App.blockReason). */
        const val CANT_ADJUST = "Can't adjust"
        private const val OLD_CHANNEL = "helper"
        const val MAX_ROWS = 3
        private const val ICON_DP = 28
        private const val DISABLED_ALPHA = 0.38f

        fun percent(volumes: Map<String, Float>, pkg: String) = AppVolumes.dbToPercent(volumes[pkg] ?: 0f)

        /**
         * What [build] shows from the same values, as one string: the notification is posted again
         * only when it changes (see NotificationPacer). [label] gives the names, which change with
         * the phone's language or an app's update while nothing else does.
         */
        fun key(
            apps: List<ActiveApps.App>, volumes: Map<String, Float>, hasDump: Boolean, readable: Boolean, maxPercent: Int,
            silentOutput: Boolean, label: (String) -> String,
        ): String = "apps|$hasDump|$readable|$maxPercent|$silentOutput|" + apps.joinToString {
            "${it.pkg}:${label(it.pkg)}:${it.state}:${it.blocked}:${it.blockReason}:${it.muted}:${percent(volumes, it.pkg)}"
        }

        fun percentText(percent: Int) = if (percent == 0) "Muted" else "$percent%"

        /**
         * The apps that get a row: all of them while they fit; otherwise the playing ones first,
         * then the paused, then the stopped. They keep the list's own order, so rows don't jump.
         */
        fun rows(apps: List<ActiveApps.App>, max: Int = MAX_ROWS): List<ActiveApps.App> {
            if (apps.size <= max) return apps
            val chosen = apps.sortedBy {
                when (it.state) {
                    ActiveApps.State.PLAYING -> 0
                    ActiveApps.State.PAUSED -> 1
                    ActiveApps.State.STOPPED -> 2
                }
            }.take(max).map { it.pkg }.toSet()
            return apps.filter { it.pkg in chosen }
        }

        /** The collapsed text: each shown app as [text] gives it, and how many more there are. */
        fun summary(shown: List<ActiveApps.App>, more: Int, text: (ActiveApps.App) -> String): String =
            shown.joinToString(" · ") { text(it) } + if (more > 0) " · +$more more" else ""

        /**
         * One app in the collapsed text, called [name]: its level, or why that level isn't what
         * is heard. Android muting it comes first: then nothing is heard whatever the level.
         */
        fun summaryText(app: ActiveApps.App, name: String, percent: Int): String = when {
            app.muted -> "$name $MUTED_BY_ANDROID"
            app.blocked -> "$name $CANT_ADJUST"
            else -> "$name ${percentText(percent)}"
        }

        /** An app's name in its expanded row, with what sets it apart, in the order [summaryText] uses. */
        fun rowName(app: ActiveApps.App, name: String): String = when {
            app.muted -> "$name · $MUTED_BY_ANDROID"
            app.blocked -> "$name · $CANT_ADJUST"
            app.state == ActiveApps.State.PAUSED -> "$name · Paused"
            app.state == ActiveApps.State.STOPPED -> "$name · Stopped"
            else -> name
        }

        /** The line under the expanded rows: the media volume warning first, it explains a silence. */
        fun hint(silentOutput: Boolean, more: Int): String {
            val tap = (if (more > 0) "+$more more · " else "") + "Tap for sliders"
            return if (silentOutput) "$SILENT_OUTPUT\n$tap" else tap
        }

        /** What [buildHelper] says is running: [levels] app levels, the [car] helpers, the [calls] helpers. */
        fun helperText(levels: Boolean, car: Boolean, calls: Boolean): String {
            val parts = listOfNotNull("app levels".takeIf { levels }, "Android Auto".takeIf { car }, "calls".takeIf { calls })
            return when (parts.size) {
                0 -> "Helper running"
                1 -> "Helper running for ${parts[0]}"
                else -> "Helper running for ${parts.dropLast(1).joinToString(", ")} and ${parts.last()}"
            }
        }

        fun openPanel(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 0,
            Intent(context, MixerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
