package io.github.channelramble.multiappaudio

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import io.github.channelramble.multiappaudio.core.AppOpModes
import io.github.channelramble.multiappaudio.core.AppVolumes
import io.github.channelramble.multiappaudio.core.AudioDump
import io.github.channelramble.multiappaudio.core.MultiVolume

/**
 * User settings, persisted in SharedPreferences. [nativeAppVolume]: the phone has its own per-app
 * volume (Motorola's Multi-volume), which changes what's on by default.
 */
class Config(private val prefs: SharedPreferences, private val nativeAppVolume: Boolean = false) {

    /** True on phones with their own per-app volume; see [volumeControls]. */
    val hasNativeAppVolume: Boolean get() = nativeAppVolume

    /**
     * This app's own per-app volume: its levels, the controls in the notification, the slider
     * panel and the Quick Settings tile. Off by default where the phone has its own, so that only
     * one of the two sets levels; the phone's is then used from the system volume panel.
     * Saved levels are kept while it's off and come back when it's turned on.
     */
    var volumeControls: Boolean
        get() = prefs.getBoolean(KEY_VOLUME_CONTROLS, !nativeAppVolume)
        set(v) = prefs.edit().putBoolean(KEY_VOLUME_CONTROLS, v).apply()

    /** package -> gain in dB as saved (0 = unchanged). */
    private var savedVolumes: Map<String, Float>
        get() = prefs.getStringSet(KEY_VOLUMES, emptySet()).orEmpty().mapNotNull { entry ->
            val pkg = entry.substringBefore('=')
            entry.substringAfter('=', "").toFloatOrNull()?.let { pkg to it }
        }.toMap()
        set(v) = prefs.edit().putStringSet(KEY_VOLUMES, v.map { "${it.key}=${it.value}" }.toSet()).apply()

    /**
     * The levels in effect: none while [volumeControls] is off; otherwise the saved ones, capped
     * at 100% (0 dB) while boost is off. Saved boosts are kept, so they come back when boost is
     * turned on again.
     */
    val volumes: Map<String, Float>
        get() = when {
            !volumeControls -> emptyMap()
            allowBoost -> savedVolumes
            else -> savedVolumes.mapValues { it.value.coerceAtMost(0f) }
        }

    fun setVolume(pkg: String, db: Float) {
        savedVolumes = savedVolumes + (pkg to db)
    }

    /** Every app back to 100%, boosts included. */
    fun resetVolumes() {
        savedVolumes = emptyMap()
    }

    /** Let App volume go above 100%, up to 200% (a boost, with a limiter). */
    var allowBoost: Boolean
        get() = prefs.getBoolean(KEY_ALLOW_BOOST, false)
        set(v) = prefs.edit().putBoolean(KEY_ALLOW_BOOST, v).apply()

    /** Top of the App volume controls: 100%, or 200% with boost on. */
    val maxPercent: Int get() = if (allowBoost) AppVolumes.MAX_PERCENT else 100

    /** How much each tap on the - / + buttons (notification and panel) changes an app's level, in percent. */
    var volumeStep: Int
        get() = prefs.getInt(KEY_VOLUME_STEP, DEFAULT_VOLUME_STEP).takeIf { it in VOLUME_STEPS } ?: DEFAULT_VOLUME_STEP
        set(v) = prefs.edit().putInt(KEY_VOLUME_STEP, v).apply()

    /** Keep the helper, and with it the App volume notification, running even when idle. */
    var volumeNotification: Boolean
        get() = prefs.getBoolean(KEY_VOLUME_NOTIFICATION, true)
        set(v) = prefs.edit().putBoolean(KEY_VOLUME_NOTIFICATION, v).apply()

    /** Apps set to "never take audio focus" (the ADB AppOps command); also protected by the guard. */
    var passThroughPackages: Set<String>
        get() = prefs.getStringSet(KEY_PASS_THROUGH, null)?.toSet() ?: DEFAULT_PASS_THROUGH
        set(v) = prefs.edit().putStringSet(KEY_PASS_THROUGH, v.toSet())
            .putStringSet(KEY_PASS_THROUGH_KNOWN, knownPassThrough + v).apply()

    /**
     * Every app ever chosen as pass-through. Unticking an app here doesn't change Android's
     * setting, so the app keeps track of it to offer the undo command while it's still set.
     */
    var knownPassThrough: Set<String>
        get() = prefs.getStringSet(KEY_PASS_THROUGH_KNOWN, null)?.toSet() ?: passThroughPackages
        set(v) = prefs.edit().putStringSet(KEY_PASS_THROUGH_KNOWN, v.toSet()).apply()

    /** Apps the user wants muted completely (the ADB PLAY_AUDIO command). */
    var mutedPackages: Set<String>
        get() = prefs.getStringSet(KEY_MUTED, emptySet()).orEmpty().toSet()
        set(v) = prefs.edit().putStringSet(KEY_MUTED, v.toSet())
            .putStringSet(KEY_MUTED_KNOWN, knownMuted + v).apply()

    /** Every app ever chosen to be muted; see [knownPassThrough]. */
    var knownMuted: Set<String>
        get() = prefs.getStringSet(KEY_MUTED_KNOWN, null)?.toSet() ?: mutedPackages
        set(v) = prefs.edit().putStringSet(KEY_MUTED_KNOWN, v.toSet()).apply()

    var aaGuard: Boolean
        get() = prefs.getBoolean(KEY_GUARD, true)
        set(v) = prefs.edit().putBoolean(KEY_GUARD, v).apply()

    var pauseOnCall: Boolean
        get() = prefs.getBoolean(KEY_PAUSE_ON_CALL, true)
        set(v) = prefs.edit().putBoolean(KEY_PAUSE_ON_CALL, v).apply()

    var resumeAfterCall: Boolean
        get() = prefs.getBoolean(KEY_RESUME_AFTER_CALL, true)
        set(v) = prefs.edit().putBoolean(KEY_RESUME_AFTER_CALL, v).apply()

    val guardWindowSeconds: Int get() = 15

    /**
     * Save a problem report (see ProblemReport) shortly after a car or Bluetooth output connects.
     * Files stay in the app's folder on the phone.
     */
    var autoReports: Boolean
        get() = prefs.getBoolean(KEY_AUTO_REPORTS, true)
        set(v) = prefs.edit().putBoolean(KEY_AUTO_REPORTS, v).apply()

    /** Whether the background service has anything to do. */
    fun needsService(context: Context): Boolean {
        if (volumeControls && (volumeNotification || volumes.values.any { it != 0f })) return true
        val sessionFeatures = aaGuard || pauseOnCall || resumeAfterCall
        return sessionFeatures && hasNotificationAccess(context)
    }

    /** The settings and what Android reports for them, for problem reports. */
    fun describe(context: Context): String = buildString {
        appendLine("DUMP=${AudioDump.hasPermission(context)} notificationAccess=${hasNotificationAccess(context)}")
        appendLine("volumes=$volumes passThrough=$passThroughPackages muted=$mutedPackages")
        appendLine("app-ops: " + (knownPassThrough.map { it to AppOpModes.TAKE_AUDIO_FOCUS } +
            knownMuted.map { it to AppOpModes.PLAY_AUDIO }).joinToString {
            "${it.first} ${it.second.removePrefix("android:")}=${AppOpModes.modeName(AppOpModes.rawMode(context, it.first, it.second))}"
        }.ifEmpty { "none tracked" })
        appendLine("volumeControls=$volumeControls nativeAppVolume=$nativeAppVolume")
        append("guard=$aaGuard pauseOnCall=$pauseOnCall resumeAfterCall=$resumeAfterCall volumeNotification=$volumeNotification autoReports=$autoReports")
    }

    companion object {
        private const val KEY_VOLUMES = "volumes"
        private const val KEY_VOLUME_NOTIFICATION = "volume_notification"
        private const val KEY_VOLUME_CONTROLS = "volume_controls"
        private const val KEY_ALLOW_BOOST = "allow_boost"
        private const val KEY_VOLUME_STEP = "volume_step"
        const val DEFAULT_VOLUME_STEP = 1
        val VOLUME_STEPS = listOf(1, 2, 5, 10, 20, 25)
        private const val KEY_PASS_THROUGH = "pass_through_pkgs"
        private const val KEY_MUTED = "muted_pkgs"
        private const val KEY_PASS_THROUGH_KNOWN = "pass_through_known"
        private const val KEY_MUTED_KNOWN = "muted_known"
        private const val KEY_GUARD = "aa_guard"
        private const val KEY_PAUSE_ON_CALL = "pause_on_call"
        private const val KEY_RESUME_AFTER_CALL = "resume_after_call"
        private const val KEY_AUTO_REPORTS = "auto_reports"

        const val YOUTUBE = "com.google.android.youtube"
        val DEFAULT_PASS_THROUGH = setOf(YOUTUBE)

        /** Whether this phone has its own per-app volume; looked up once per process. */
        @Volatile
        private var nativeAppVolume: Boolean? = null

        fun of(context: Context): Config {
            val native = nativeAppVolume
                ?: MultiVolume.isInstalled(context.packageManager).also { nativeAppVolume = it }
            return Config(context.getSharedPreferences("config", Context.MODE_PRIVATE), native)
        }

        /**
         * The Quick Settings tile exists only while this app's volume controls are on. With them
         * off its component is disabled, which also takes the tile out of Quick Settings if the
         * setup command had already put it there.
         */
        fun syncTile(context: Context) {
            val component = ComponentName(context, MixerTileService::class.java)
            val want = if (of(context).volumeControls) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            runCatching {
                val pm = context.packageManager
                if (pm.getComponentEnabledSetting(component) != want) {
                    pm.setComponentEnabledSetting(component, want, PackageManager.DONT_KILL_APP)
                }
            }
        }

        fun listenerComponent(context: Context) = ComponentName(context, MediaListener::class.java)

        fun hasNotificationAccess(context: Context): Boolean =
            context.getSystemService(NotificationManager::class.java)
                .isNotificationListenerAccessGranted(listenerComponent(context))
    }
}
