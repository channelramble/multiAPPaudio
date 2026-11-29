package io.github.channelramble.multiappaudio.core

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Motorola's own per-app volume, "Multi-volume" (package com.motorola.dynamicvolume). It sets a
 * level per app inside the audio server, underneath the effect this app uses, so with both in
 * play an app's volume is the two multiplied and neither shows the other's part. On a razr fold
 * 2026 with it on, apps went silent over Bluetooth, over Android Auto and with the phone's own
 * volume. The advice is to turn it off and set app volumes here.
 *
 * Nothing about it is open to another app: its settings provider only answers system apps, its
 * service needs a privileged permission to bind, and its switch isn't in Settings.System, Secure
 * or Global. What can be read is what it does. It talks to the audio server with
 * `AudioSystem.setParameters("u1=<uid>;v1=<level>;")`, and AudioFlinger logs every setParameters
 * call from an app in its dump ("App setParameters:", readable with DUMP). So the app can see
 * that Multi-volume has been setting levels, when, for which apps and to what, and say so.
 *
 * It can't read the switch itself. A log entry proves Multi-volume was active then; no entry
 * only means it hasn't set anything lately (the log is short and shared with other apps).
 */
object MultiVolume {
    const val PACKAGE = "com.motorola.dynamicvolume"
    private const val SETTINGS_ACTIVITY = "$PACKAGE.ui.SettingsRouterActivity"

    /** One "set this app to this level" seen in the log; [level] is 0..1 and 1 leaves the app alone. */
    data class Command(val atMs: Long, val uid: Int, val level: Float)

    /** What the audio server's log shows. [nowMs] is the dump's own clock, on the same scale as [Command.atMs]. */
    data class Seen(val commands: List<Command>, val nowMs: Long?) {
        /** How long ago the last command was, or null if there is none. */
        val lastAgeMs: Long? get() {
            val last = commands.maxOfOrNull { it.atMs } ?: return null
            return nowMs?.let { (it - last).coerceAtLeast(0) }
        }

        /** The latest level per app uid, for the apps it has turned down or muted. */
        val turnedDown: Map<Int, Float> get() =
            commands.sortedBy { it.atMs }.associate { it.uid to it.level }.filterValues { it < 1f }
    }

    fun isInstalled(packageManager: PackageManager): Boolean =
        runCatching { packageManager.getApplicationInfo(PACKAGE, 0).enabled }.getOrDefault(false)

    /** Reads the audio server's log. Blocking; null without DUMP or when Multi-volume isn't on this phone. */
    fun read(context: Context): Seen? {
        if (!isInstalled(context.packageManager)) return null
        val uid = runCatching { context.packageManager.getApplicationInfo(PACKAGE, 0).uid }.getOrNull() ?: return null
        val dump = AudioDump.raw(context, AudioDump.AUDIO_FLINGER) ?: return null
        return parse(dump, uid)
    }

    /** Opens Multi-volume's own settings screen, or Sound settings if that can't be reached. */
    fun openSettings(context: Context) {
        val direct = Intent().setComponent(ComponentName(PACKAGE, SETTINGS_ACTIVITY)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(direct) }.onFailure {
            runCatching { context.startActivity(Intent(Settings.ACTION_SOUND_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    // "    11-28 22:10:56.815 UID 10285, 2 KVP received: u1=10388;v1=1.0;"
    private val LINE = Regex("""^\s*(\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}) UID\s+(\d+), \d+ KVP received: (.*)$""")
    private val NOW = Regex("""^Now:\s+(\d\d-\d\d \d\d:\d\d:\d\d\.\d{3})""", RegexOption.MULTILINE)
    private val PAIR = Regex("""([uv])(\d+)=([^;]+)""")

    /** [senderUid]: Multi-volume's own uid; setParameters calls from anyone else are ignored. */
    fun parse(audioFlingerDump: String, senderUid: Int): Seen {
        // The log carries no year. Entries and "Now" come from the same clock, so only their
        // difference is used.
        val format = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
        fun time(text: String): Long? = runCatching { format.parse(text)?.time }.getOrNull()

        val commands = ArrayList<Command>()
        for (line in audioFlingerDump.lineSequence()) {
            val m = LINE.find(line) ?: continue
            if (m.groupValues[2].toIntOrNull() != senderUid) continue
            val at = time(m.groupValues[1]) ?: continue
            val uids = HashMap<String, Int>()
            val levels = HashMap<String, Float>()
            for (pair in PAIR.findAll(m.groupValues[3])) {
                val (kind, index, value) = pair.destructured
                if (kind == "u") value.toIntOrNull()?.let { uids[index] = it } else value.toFloatOrNull()?.let { levels[index] = it }
            }
            for ((index, uid) in uids) levels[index]?.let { commands += Command(at, uid, it) }
        }
        return Seen(commands, NOW.find(audioFlingerDump)?.let { time(it.groupValues[1]) })
    }
}
