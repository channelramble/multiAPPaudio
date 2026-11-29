package io.github.channelramble.multiappaudio.core

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.provider.Settings
import java.time.LocalDateTime
import java.time.ZoneOffset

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
 * `AudioSystem.setParameters`, and AudioFlinger logs every setParameters call from an app in its
 * dump ("App setParameters:", readable with DUMP). Two kinds of entry, seen on a razr fold 2026:
 *
 * * `u1=<uid>;v1=<level>;` applies a level to an app as it plays and after each volume change.
 *   It only sends these while it's on.
 * * `uid=<uid>;app_volume=<level>` is an app's own Multi-volume setting changing: the user moving
 *   its slider, or putting it back to 100%. Switching Multi-volume off sends that reset for each
 *   app it had turned down, then nothing more. `uid=-1` is taken to mean every app.
 *
 * So the app can see that Multi-volume has been setting levels, when, for which apps and to what,
 * and say so. It can't read the switch itself: an entry proves Multi-volume was active then, and
 * no entry only means it hasn't set anything lately (the log is short, shared with other apps,
 * and only cleared by a restart).
 */
object MultiVolume {
    const val PACKAGE = "com.motorola.dynamicvolume"
    private const val SETTINGS_ACTIVITY = "$PACKAGE.ui.SettingsRouterActivity"

    /** A level set this recently is Multi-volume at work now, not an old entry left in the log. */
    const val RECENT_MS = 30 * 60_000L

    /** The uid in a reset meant for every app (`uid=-1;app_volume=1.0`). */
    const val ALL_APPS = -1

    /**
     * One command seen in the log: [uid]'s level set to [level], 0..1, where 1 leaves the app
     * alone. [applied]: applied as the app played (`u1=`/`v1=`); otherwise the app's own setting
     * changed (`uid=`/`app_volume=`).
     */
    data class Command(val atMs: Long, val uid: Int, val level: Float, val applied: Boolean = true) {
        /** An app put back to 100%, which is also what switching Multi-volume off sends. */
        val isReset: Boolean get() = !applied && level >= 1f
    }

    /** What the audio server's log shows. [nowMs] is the dump's own clock, on the same scale as [Command.atMs]. */
    data class Seen(val commands: List<Command>, val nowMs: Long?) {
        private val ordered get() = commands.sortedBy { it.atMs }

        /** Each app's latest level and the command that set it; a reset for [ALL_APPS] counts for every app. */
        val latest: Map<Int, Command> get() {
            val out = LinkedHashMap<Int, Command>()
            for (c in ordered) {
                if (c.uid == ALL_APPS) out.replaceAll { uid, _ -> c.copy(uid = uid) } else out[c.uid] = c
            }
            return out
        }

        /** How long before the dump [command] was sent, or null without the dump's clock. */
        fun ageMs(command: Command): Long? = nowMs?.let { (it - command.atMs).coerceAtLeast(0) }

        /**
         * How long ago Multi-volume last showed it's on (a level applied as an app played, or an
         * app turned down in it), or null if it hasn't. Also null when a reset came after that:
         * switching it off puts the apps it had changed back to 100% and then sends nothing.
         */
        val lastAgeMs: Long? get() {
            val sorted = ordered
            val active = sorted.lastOrNull { it.applied || it.level < 1f } ?: return null
            if (sorted.any { it.isReset && it.atMs > active.atMs }) return null
            return ageMs(active)
        }

        /** The apps it has turned down or muted (latest level by uid) as set within [RECENT_MS]: Multi-volume at work now. */
        val turnedDown: Map<Int, Float> get() = downBy(recent = true)

        /**
         * Apps it turned down longer ago than [RECENT_MS] and hasn't set since. Turned off without a
         * reset reaching the log, or not played since; the log only clears when the phone restarts.
         */
        val turnedDownEarlier: Map<Int, Float> get() = downBy(recent = false)

        private fun downBy(recent: Boolean): Map<Int, Float> = latest.values
            .filter { it.level < 1f && isRecent(it) == recent }
            .associate { it.uid to it.level }

        /** Without the dump's clock nothing can be aged, so everything counts as recent. */
        private fun isRecent(c: Command): Boolean = ageMs(c)?.let { it <= RECENT_MS } ?: true
    }

    /**
     * Whether Motorola's Multi-volume is on this phone. Only a system app counts: any app can be
     * installed under that package name elsewhere, and its own setParameters calls would read as
     * Multi-volume's. The real one is in /product/priv-app.
     */
    fun isInstalled(packageManager: PackageManager): Boolean =
        runCatching { isGenuine(packageManager.getApplicationInfo(PACKAGE, 0)) }.getOrDefault(false)

    /** [info] is enabled and part of the system image. */
    fun isGenuine(info: ApplicationInfo): Boolean = info.enabled && (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0

    /** Reads the audio server's log. Blocking; null without DUMP or when Multi-volume isn't on this phone. */
    fun read(context: Context): Seen? {
        val info = runCatching { context.packageManager.getApplicationInfo(PACKAGE, 0) }.getOrNull() ?: return null
        if (!isGenuine(info)) return null
        val dump = AudioDump.raw(context, AudioDump.AUDIO_FLINGER) ?: return null
        return parse(dump, info.uid)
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
    private val TIME = Regex("""(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d)\.(\d{3})""")
    private val PAIR = Regex("""(?:^|;)\s*([uv])(\d+)=([^;]+)""")
    private val APP_VOLUME = Regex("""(?:^|;)\s*uid=(-?\d+);\s*app_volume=([^;]+)""")

    /**
     * [senderUid]: Multi-volume's own uid; setParameters calls from anyone else are ignored.
     * [deviceNow]: the phone's clock, for the year the log leaves out.
     */
    fun parse(audioFlingerDump: String, senderUid: Int, deviceNow: LocalDateTime = LocalDateTime.now()): Seen {
        // The log carries no year. "Now" is this year, unless the dump came from just before New
        // Year; an entry dated after "Now" is from the year before.
        val now = NOW.find(audioFlingerDump)?.let { at(it.groupValues[1], deviceNow.year) }
            ?.let { if (it.isAfter(deviceNow.plusDays(1))) it.minusYears(1) else it }
            ?: deviceNow
        fun time(text: String): Long? {
            val at = at(text, now.year) ?: return null
            return millis(if (at.isAfter(now.plusDays(1))) at.minusYears(1) else at)
        }

        val commands = ArrayList<Command>()
        for (line in audioFlingerDump.lineSequence()) {
            val m = LINE.find(line) ?: continue
            if (m.groupValues[2].toIntOrNull() != senderUid) continue
            val at = time(m.groupValues[1]) ?: continue
            val kvps = m.groupValues[3]
            val uids = HashMap<String, Int>()
            val levels = HashMap<String, Float>()
            for (pair in PAIR.findAll(kvps)) {
                val (kind, index, value) = pair.destructured
                if (kind == "u") value.toIntOrNull()?.let { uids[index] = it } else value.toFloatOrNull()?.let { levels[index] = it }
            }
            for ((index, uid) in uids) levels[index]?.let { commands += Command(at, uid, it) }
            for (set in APP_VOLUME.findAll(kvps)) {
                val uid = set.groupValues[1].toIntOrNull() ?: continue
                val level = set.groupValues[2].trim().toFloatOrNull() ?: continue
                commands += Command(at, if (uid < 0) ALL_APPS else uid, level, applied = false)
            }
        }
        return Seen(commands, millis(now))
    }

    /** "MM-dd HH:mm:ss.SSS" in [year]; null for a date that year doesn't have (Feb 29). */
    private fun at(text: String, year: Int): LocalDateTime? {
        val m = TIME.matchEntire(text.trim()) ?: return null
        val (month, day, hour, minute, second, ms) = m.destructured
        return runCatching {
            LocalDateTime.of(year, month.toInt(), day.toInt(), hour.toInt(), minute.toInt(), second.toInt(), ms.toInt() * 1_000_000)
        }.getOrNull()
    }

    /** Wall-clock milliseconds: entries and "Now" are both local time, so only their difference matters. */
    private fun millis(at: LocalDateTime): Long = at.toInstant(ZoneOffset.UTC).toEpochMilli()
}
