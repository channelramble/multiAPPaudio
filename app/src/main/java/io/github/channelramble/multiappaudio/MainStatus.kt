package io.github.channelramble.multiappaudio

import io.github.channelramble.multiappaudio.core.AppVolumes
import io.github.channelramble.multiappaudio.core.AudioDump
import io.github.channelramble.multiappaudio.core.Blocked
import io.github.channelramble.multiappaudio.core.Levels

/**
 * The main screen's status lines, worked out from plain values so they can be tested without a
 * phone. [MainActivity] reads the values and shows the results.
 */
object MainStatus {

    /** How a status pill looks: fine, needs attention, or off / nothing to do. */
    enum class Level { OK, WARN, OFF }

    data class Status(val level: Level, val text: String)

    /** Whether the App volume notification can show. */
    enum class Notifications {
        SHOWN,

        /** Notifications are off for the whole app (on Android 13+, the permission is denied). */
        BLOCKED,

        /** The user turned the App volume channel off. */
        CHANNEL_OFF,
    }

    /**
     * Setup's status line: [commands] ADB commands still to run, whether the App volume
     * notification is hidden, and [start], a reason the helper may not start by itself (see
     * [startProblem]). The notification carries the volume controls and the "media volume is 0"
     * warning, so with it off they're nowhere to be seen, though the helper runs on.
     */
    fun setup(commands: Int, notifications: Notifications, start: Status? = null): Status = when {
        commands == 1 -> Status(Level.WARN, "One command left to run")
        commands > 1 -> Status(Level.WARN, "${NUMBERS.getOrElse(commands) { "$commands" }} commands to run")
        notifications == Notifications.BLOCKED -> Status(Level.WARN, "Notifications are off")
        notifications == Notifications.CHANNEL_OFF -> Status(Level.WARN, "The App volume notification is off")
        start != null -> start
        else -> Status(Level.OK, "All set")
    }

    /**
     * Whether the notification is hidden in a way worth a warning, from what Android says ([now]).
     * Only while the helper has a reason to run ([helperRuns], Config.needsService), and the App
     * volume channel only while "Keep the App volume notification" is on ([volumeNotification]):
     * off, the helper's plain notification goes on its own channel instead.
     */
    fun notifications(now: Notifications, helperRuns: Boolean, volumeNotification: Boolean): Notifications = when {
        !helperRuns -> Notifications.SHOWN
        now == Notifications.CHANNEL_OFF && !volumeNotification -> Notifications.SHOWN
        else -> now
    }

    /** A reason the helper may not start by itself after a restart or an update: a short [status], and [why] at length. */
    data class StartProblem(val status: Status, val why: String)

    /**
     * Why the helper may not start by itself after a restart or an update, worst first, or null
     * when nothing says so. [restricted]: the app's battery use is Restricted (Android's background
     * restriction), which can stop a start from the background without any error. [startFailure]:
     * Config.startFailure, the last background start that failed. [missedBoot]: see [missedBoot].
     * Opening the app starts the helper, which would hide all of these.
     */
    fun startProblem(restricted: Boolean, startFailure: String?, missedBoot: Boolean): StartProblem? = when {
        restricted -> StartProblem(
            Status(Level.WARN, "Battery use is Restricted"),
            "This app's battery use is set to Restricted, so Android can keep the helper from starting by itself " +
                "after a restart or an update. App levels and the Android Auto and call helpers then only work once " +
                "you open the app.",
        )
        // These two are only known to be over once a restart or an update has started it again.
        startFailure != null -> StartProblem(
            Status(Level.WARN, "The helper couldn't start by itself"),
            "${startFailure.trimEnd('.')}. That's usually battery settings keeping it from starting in the " +
                "background, so app levels and the Android Auto and call helpers only came back once you opened " +
                "the app. This note goes once the helper starts by itself again.",
        )
        missedBoot -> StartProblem(
            Status(Level.WARN, "The helper didn't get the restart broadcast"),
            "After the last restart Android didn't tell the helper the phone had started, as battery restrictions, " +
                "app sleeping and Force stop do. App levels and the Android Auto and call helpers may only have come " +
                "back once you opened the app. This note goes after a restart that reaches the helper.",
        )
        else -> null
    }

    /**
     * Whether the last restart's broadcast never reached the app: [lastBootSeen] (Config) is
     * behind [bootCount] (Settings.Global.BOOT_COUNT); -1 for either is unknown (a fresh install,
     * say). The broadcast comes a while after the phone starts, and later still when it's
     * unlocked late, so not within [BOOT_GRACE_MS] of [uptimeMs].
     */
    fun missedBoot(lastBootSeen: Int, bootCount: Int, uptimeMs: Long): Boolean =
        lastBootSeen >= 0 && bootCount > lastBootSeen && uptimeMs >= BOOT_GRACE_MS

    /** See [missedBoot]. */
    const val BOOT_GRACE_MS = 3 * 60_000L

    /**
     * The App volume card's status line. [canRead]: the helper's last look at the players worked
     * (null while it isn't running). [blocked]: apps whose level isn't reaching their audio right
     * now, by name. [levels]: the apps turned up or down, as shown ("YouTube 40%"); empty if none.
     * Levels only show as applied while the helper can see and adjust the apps.
     */
    fun volume(silentOutput: Boolean, hasDump: Boolean, canRead: Boolean?, blocked: List<String>, levels: List<String>): Status =
        when {
            silentOutput -> Status(Level.WARN, MixerNotification.SILENT_OUTPUT)
            !hasDump -> Status(Level.WARN, "Needs setup: app detection")
            canRead == false -> Status(Level.WARN, "Can't see which apps are playing")
            blocked.isNotEmpty() -> Status(Level.WARN, "Can't adjust ${blocked.joinToString(", ")} right now")
            levels.isEmpty() -> Status(Level.OFF, "All apps at 100%")
            else -> Status(Level.OK, levels.joinToString(" · "))
        }

    /**
     * The App volume card's detail line, under Read more. [unreadable]: why the helper can't see
     * which apps play, null while it can. [blocked]: the apps showing "Can't adjust", by name, with
     * why (ActiveApps.App.blockReason): the same advice as the panel's, since each cause needs a
     * different fix and some none the helper can make. [changed]: some app is turned up or down.
     * [running]: the helper runs. [appliedNow]: the turned apps playing with their level on, by name.
     * [held]: the apps Music balance holds under something right now, by name.
     */
    fun volumeDetail(
        hasDump: Boolean,
        unreadable: String?,
        blocked: List<Pair<String, AppVolumes.Block?>>,
        changed: Boolean,
        running: Boolean,
        appliedNow: List<String>,
        held: List<String> = emptyList(),
    ): String = when {
        !hasDump -> "Run the Setup command for app detection first."
        unreadable != null -> "Can't read which apps are playing: $unreadable"
        blocked.isNotEmpty() -> Blocked.advice(blocked).orEmpty()
        !changed && held.isEmpty() -> "No app is turned up or down right now."
        !running -> "Helper starting…"
        appliedNow.isEmpty() && held.isEmpty() -> "Waiting for those apps to play."
        else -> listOfNotNull(
            appliedNow.takeIf { it.isNotEmpty() }?.let { "Applied now to ${it.joinToString(", ")}." },
            held.takeIf { it.isNotEmpty() }?.let { "Music balance is holding ${join(it)} under what else plays." },
        ).joinToString(" ")
    }

    /**
     * How the App volume card's status line and the tile name one app's level: [own] is the
     * level the user gave it, [held] where Music balance holds it under something right now
     * (null while it doesn't), both in percent. A held app shows where it is, and says why.
     */
    fun levelText(name: String, own: Int, held: Int?): String {
        val shown = Levels.shown(own, held)
        return "$name ${MixerNotification.percentText(shown)}" + if (held != null && shown < own) " (held)" else ""
    }

    /** An app Motorola's Multi-volume turned down: its [name], its [level] there (0..1), and how long ago, if known. */
    data class TurnedDown(val name: String, val level: Float, val ageMs: Long?)

    /**
     * The App volume card's Multi-volume line (see MultiVolume.Seen): the apps it has
     * [turnedDown] lately, whether it [setsLevels] lately without turning any down, and the apps
     * it turned down [earlier] and hasn't set since. Such an old level stays in the audio server's
     * log until the phone restarts, even once Multi-volume is off, so it only gets a quiet line.
     */
    fun multiVolume(turnedDown: List<TurnedDown>, setsLevels: Boolean, earlier: List<TurnedDown>): Status = when {
        turnedDown.isNotEmpty() -> Status(
            Level.WARN,
            "Motorola's Multi-volume has turned down " + turnedDown.joinToString(", ") {
                "${it.name} (${Math.round(it.level * 100)}%" + (it.ageMs?.let { age -> ", ${ago(age)}" } ?: "") + ")"
            },
        )
        setsLevels -> Status(Level.WARN, "Motorola's Multi-volume is setting app volumes too")
        earlier.isNotEmpty() -> {
            val newest = earlier.mapNotNull { it.ageMs }.minOrNull()
            Status(
                Level.OFF,
                "Last seen turning down ${join(earlier.map { it.name })}" + (newest?.let { " ${ago(it)}" } ?: "") +
                    ". If you've turned Multi-volume off, restart the phone to clear this.",
            )
        }
        else -> Status(Level.OFF, "Keep Motorola's Multi-volume off")
    }

    /** How long ago [ms] was, roughly: "just now", "5 min ago", "3 h ago", "2 days ago". */
    fun ago(ms: Long): String = when {
        ms < 60_000L -> "just now"
        ms < 3_600_000L -> "${ms / 60_000L} min ago"
        ms < 48 * 3_600_000L -> "${ms / 3_600_000L} h ago"
        else -> "${ms / 86_400_000L} days ago"
    }

    /** "A", "A and B", "A, B and C". */
    fun join(names: List<String>): String =
        if (names.size <= 1) names.joinToString() else names.dropLast(1).joinToString(", ") + " and " + names.last()

    /**
     * Whether Android Auto decides audio focus itself right now (an external focus policy), as
     * the card puts it. [policy]: what the last dump showed, null if it didn't say. [source]: the
     * service that dump came from, null if none was read. Only AudioService's dump shows the
     * policy, and from Android 17 apps can't read it (the players then come from AudioFlinger's),
     * so "unknown" says which of those it is.
     */
    fun focusPolicy(policy: Boolean?, hasDump: Boolean, source: String?, sdk: Int, readFailed: Boolean): String = when {
        policy != null -> if (policy) "yes" else "no"
        !hasDump -> "unknown (needs app detection)"
        source == AudioDump.AUDIO_FLINGER || sdk >= 37 -> "unknown (Android 17 doesn't let apps see this)"
        source == null -> if (readFailed) "unknown (Android's audio state can't be read)" else "not read yet"
        else -> "unknown (this phone's audio state doesn't say)"
    }

    /**
     * What Android has for the apps chosen on a card (pass-through or mute), sorted. An app whose
     * setting can't be read is never counted as set: it is [notInstalled], or [unreadable].
     */
    data class Chosen(
        val set: List<String>,
        val pending: List<String>,
        val notInstalled: List<String>,
        val unreadable: List<String>,
    )

    /** [isSet] reads an app's app-op back: true in effect, false not, null when it can't be read. */
    fun chosen(pkgs: Collection<String>, isSet: (String) -> Boolean?, installed: (String) -> Boolean): Chosen {
        val set = ArrayList<String>()
        val pending = ArrayList<String>()
        val notInstalled = ArrayList<String>()
        val unreadable = ArrayList<String>()
        for (pkg in pkgs.sorted()) {
            when (isSet(pkg)) {
                true -> set += pkg
                false -> pending += pkg
                null -> if (installed(pkg)) unreadable += pkg else notInstalled += pkg
            }
        }
        return Chosen(set, pending, notInstalled, unreadable)
    }

    /**
     * The Music balance card's status line. [apps]: the background apps, by name. [trouble]: why
     * the helper can't hold them right now, in its words, or null. [level]: how loud it keeps
     * them, where that isn't Normal (BalanceLevels.label).
     */
    fun balance(on: Boolean, canMeasure: Boolean, apps: List<String>, trouble: String?, level: String? = null): Status = when {
        !on -> Status(Level.OFF, "Off")
        !canMeasure -> Status(Level.WARN, "Needs the permission to measure sound")
        apps.isEmpty() -> Status(Level.WARN, "No background app chosen yet")
        trouble != null -> Status(Level.WARN, trouble)
        else -> Status(Level.OK, "On for ${join(apps)}" + if (level != null) ", $level" else "")
    }

    /**
     * The line under "Reset an app to 100% when it closes" while it's on. [kept] are the names of
     * the apps the user left out, which keep their level.
     */
    fun resetOnClose(kept: List<String>): String =
        if (kept.isEmpty()) "On for every app." else "On for every app except ${join(kept)}."

    /**
     * A card's status line for its [chosen] apps: [none] when there are none, [done] before the
     * apps that are set ("Pass-through: "), [notYet] before the ones still waiting for their
     * command ("Not set yet for "). [names] turns packages into what the user reads.
     */
    fun chosenStatus(
        chosen: Chosen, none: String, done: String, notYet: String, names: (List<String>) -> String,
    ): Status {
        if (chosen.pending.isNotEmpty()) return Status(Level.WARN, notYet + names(chosen.pending))
        val parts = listOfNotNull(
            chosen.set.takeIf { it.isNotEmpty() }?.let { done + names(it) },
            chosen.notInstalled.takeIf { it.isNotEmpty() }?.let { "not installed: " + names(it) },
            chosen.unreadable.takeIf { it.isNotEmpty() }?.let { "can't check: " + names(it) },
        )
        return when {
            parts.isEmpty() -> Status(Level.OFF, none)
            chosen.notInstalled.isEmpty() && chosen.unreadable.isEmpty() -> Status(Level.OK, parts.single())
            else -> Status(Level.WARN, parts.joinToString(" · ").replaceFirstChar { it.uppercase() })
        }
    }

    /** AudioControlService.Snapshot.car while the car connection isn't being watched. */
    const val NOT_WATCHED = "not watched"

    /** Whether [car] (AudioControlService.Snapshot.car) means the car helpers are acting. */
    fun connected(car: String?): Boolean = car == "Android Auto connected" || car == "car mode"

    /**
     * The Android Auto card's first line, from [car] as the helper reports it (null while the
     * helper isn't running). The helper watches the car for the car helpers, [proxyOn], [guardOn]
     * and [pauseOnExitOn] (the last two only with media control, [hasAccess]), and for automatic
     * reports; when it doesn't, this says what's missing.
     */
    fun car(car: String?, proxyOn: Boolean, guardOn: Boolean, pauseOnExitOn: Boolean, hasAccess: Boolean): Status = when {
        car == null -> Status(Level.OFF, "Helper not running")
        car == NOT_WATCHED -> when {
            !proxyOn && !guardOn && !pauseOnExitOn -> Status(Level.OFF, "Connection not watched: the car helpers below are off")
            !proxyOn && !hasAccess -> Status(
                Level.WARN, "Connection not watched: undoing source switches and pausing apps need media control",
            )
            else -> Status(Level.OFF, "Connection not watched")
        }
        else -> Status(if (connected(car)) Level.OK else Level.OFF, car.replaceFirstChar { it.uppercase() })
    }

    /**
     * The Android Auto card's second line while the car is connected: what the car helper is
     * doing, from [proxy] (FocusProxy.describe(), passed on in the helper's snapshot). [canSee]:
     * the helper can tell what plays, from the audio scans (app detection) or the media sessions
     * (media control). [refused]: why Android refused the helper's last request for focus, and
     * what helps (Snapshot.proxyRefused), null if it wasn't; FocusProxy then reads as if the car
     * had taken its audio back, which this line must not say. Null when there's nothing worth a
     * line.
     */
    fun carHelper(proxy: String, proxyOn: Boolean, canSee: Boolean, refused: String? = null): Status? = when {
        !proxyOn -> Status(Level.OFF, "Car helper is off")
        refused != null -> Status(Level.WARN, "Car helper: $refused")
        !canSee -> Status(Level.WARN, "Car helper can't see what's playing: needs app detection or media control")
        // Just switched on: the helper catches up on its next look.
        proxy == "off" -> null
        proxy.startsWith("holding focus a moment") ->
            Status(Level.OK, "Car helper is keeping the car a moment after the app stopped")
        proxy.startsWith("holding focus") ->
            Status(Level.OK, "Car helper holds audio focus, so the car plays the pass-through app")
        proxy == "waiting for focus" -> Status(Level.OFF, "Car helper is waiting for a call or prompt to end")
        proxy == "idle" -> Status(Level.OFF, "Car helper idle: no pass-through app is playing")
        proxy.startsWith("not needed") -> Status(Level.OFF, "Car helper not needed: another app has the car")
        proxy.startsWith("about to ask") || proxy == "asking again shortly" ->
            Status(Level.OFF, "Car helper is about to ask the car to play the pass-through app")
        // It lost focus to the car (the radio, say) or another app, and won't fight it for focus.
        proxy == "left the car's choice alone" -> Status(
            Level.WARN,
            "The car took its audio back. To hear the pass-through app again, pause it for a few seconds, then play",
        )
        else -> Status(Level.OFF, "Car helper: $proxy")
    }

    private val NUMBERS = listOf("No", "One", "Two", "Three", "Four")
}
