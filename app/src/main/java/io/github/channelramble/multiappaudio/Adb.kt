package io.github.channelramble.multiappaudio

import android.content.Context
import io.github.channelramble.multiappaudio.core.AppOpModes

/**
 * The one-time ADB commands behind every feature. Each is "set and forget": Android persists the
 * result (Settings.System, AppOps, permission grants, notification-listener approvals) across
 * reboots and app updates, so nothing ever has to be run again. The app reads each one back and
 * shows the command again if it didn't stick.
 */
object Adb {
    const val MULTI_FOCUS_ON = "adb shell settings put system multi_audio_focus_enabled 1"
    const val MULTI_FOCUS_OFF = "adb shell settings put system multi_audio_focus_enabled 0"
    /**
     * A normal restart, asked for over ADB. Plain `adb reboot` cuts the system off without its
     * shutdown steps, and Android writes app-op and permission changes to disk a few seconds after
     * they're made, so `adb reboot` straight after the setup commands can lose them.
     */
    const val REBOOT = "adb shell svc power reboot"

    /** Google's own fix for the multi-focus restore bug; newer builds may refuse it without root. */
    const val FIX_FLAG_ON =
        "adb shell device_config override media_audio android.media.audio.audio_focus_desktop true"
    const val FIX_FLAG_OFF =
        "adb shell device_config clear_override media_audio android.media.audio.audio_focus_desktop"

    fun grantDump(context: Context) =
        "adb shell pm grant ${context.packageName} android.permission.DUMP"

    /** Optional: lets problem reports include Android Auto's own log (see ProblemReport). */
    fun grantUsageStats(context: Context) =
        "adb shell pm grant ${context.packageName} android.permission.PACKAGE_USAGE_STATS"

    fun allowListener(context: Context) =
        "adb shell cmd notification allow_listener ${Config.listenerComponent(context).flattenToString()}"

    /** Android 13+: turns notifications back on after "Don't allow", or after they were switched off. */
    fun grantNotifications(context: Context) =
        "adb shell pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS"

    /**
     * Puts the app on Android's battery allowlist, as battery use "Unrestricted" does, so the
     * helper may start by itself from the background. Android keeps it across restarts.
     */
    fun allowInBackground(context: Context) =
        "adb shell dumpsys deviceidle whitelist +${context.packageName}"

    /** Undoes battery use "Restricted", which denies the app this app-op. */
    fun unrestrict(context: Context) =
        "adb shell cmd appops set ${context.packageName} RUN_ANY_IN_BACKGROUND allow"

    /**
     * Undo puts the op back to Android's own default ("allow", or "foreground" for focus on
     * Android 16+). The shell's "default" would store MODE_DEFAULT instead, which audio treats as
     * not allowed, so the app would stay blocked or muted.
     */
    fun passThrough(pkg: String, on: Boolean) =
        "adb shell cmd appops set $pkg TAKE_AUDIO_FOCUS ${if (on) "ignore" else AppOpModes.defaultWord(AppOpModes.TAKE_AUDIO_FOCUS)}"

    fun mute(pkg: String, on: Boolean) =
        "adb shell cmd appops set $pkg PLAY_AUDIO ${if (on) "ignore" else AppOpModes.defaultWord(AppOpModes.PLAY_AUDIO)}"
}
