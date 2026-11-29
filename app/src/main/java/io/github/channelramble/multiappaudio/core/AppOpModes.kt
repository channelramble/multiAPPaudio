package io.github.channelramble.multiappaudio.core

import android.app.AppOpsManager
import android.content.Context

/**
 * Reads back the app-ops the ADB commands set, so the app can show whether a command took effect
 * instead of assuming it did. Checking another app's op needs no permission (AppOpsService only
 * requires that the caller can see the package).
 *
 * One blind spot, on Android 15 and newer: TAKE_AUDIO_FOCUS defaults to "foreground" there, and
 * for an app that has never asked for audio focus Android answers with that default as it applies
 * right now, which is "ignored" while the app is in the background. Such an app can read as
 * already set. Any app that has played something has a stored mode and reads correctly.
 */
object AppOpModes {
    const val TAKE_AUDIO_FOCUS = "android:take_audio_focus"
    const val PLAY_AUDIO = "android:play_audio"

    /** The stored mode (an AppOpsManager.MODE_ constant), or null if it can't be read. */
    fun rawMode(context: Context, pkg: String, op: String): Int? = try {
        val uid = context.packageManager.getApplicationInfo(pkg, 0).uid
        context.getSystemService(AppOpsManager::class.java).unsafeCheckOpRawNoThrow(op, uid, pkg)
    } catch (t: Throwable) {
        null
    }

    /** True once `cmd appops set <pkg> <op> ignore` is in effect; null if it can't be read. */
    fun isIgnored(context: Context, pkg: String, op: String): Boolean? =
        rawMode(context, pkg, op)?.let { it == AppOpsManager.MODE_IGNORED }

    fun modeName(mode: Int?): String = when (mode) {
        null -> "unreadable"
        AppOpsManager.MODE_ALLOWED -> "allow"
        AppOpsManager.MODE_IGNORED -> "ignore"
        AppOpsManager.MODE_ERRORED -> "deny"
        AppOpsManager.MODE_DEFAULT -> "default"
        AppOpsManager.MODE_FOREGROUND -> "foreground"
        else -> "mode $mode"
    }
}
