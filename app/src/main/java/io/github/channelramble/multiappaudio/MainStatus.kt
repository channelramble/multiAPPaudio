package io.github.channelramble.multiappaudio

import io.github.channelramble.multiappaudio.core.AudioDump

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
     * Setup's status line: [commands] ADB commands still to run, and whether the App volume
     * notification is hidden. It carries the volume controls and the "media volume is 0" warning,
     * so with it off they're nowhere to be seen, though the helper runs on.
     */
    fun setup(commands: Int, notifications: Notifications): Status = when {
        commands == 1 -> Status(Level.WARN, "One command left to run")
        commands > 1 -> Status(Level.WARN, "${NUMBERS.getOrElse(commands) { "$commands" }} commands to run")
        notifications == Notifications.BLOCKED -> Status(Level.WARN, "Notifications are off")
        notifications == Notifications.CHANNEL_OFF -> Status(Level.WARN, "The App volume notification is off")
        else -> Status(Level.OK, "All set")
    }

    /**
     * The App volume card's status line. [canRead]: the helper's last look at the players worked
     * (null while it isn't running). [blocked]: apps whose audio refuses the volume effect right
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
     * helper isn't running). The helper watches the car for either car helper, [proxyOn] or
     * [guardOn] (the guard only with media control, [hasAccess]), and for automatic reports; when
     * it doesn't, this says what's missing.
     */
    fun car(car: String?, proxyOn: Boolean, guardOn: Boolean, hasAccess: Boolean): Status = when {
        car == null -> Status(Level.OFF, "Helper not running")
        car == NOT_WATCHED -> when {
            !proxyOn && !guardOn -> Status(Level.OFF, "Connection not watched: both car helpers below are off")
            !proxyOn && !hasAccess -> Status(Level.WARN, "Connection not watched: undoing source switches needs media control")
            else -> Status(Level.OFF, "Connection not watched")
        }
        else -> Status(if (connected(car)) Level.OK else Level.OFF, car.replaceFirstChar { it.uppercase() })
    }

    /**
     * The Android Auto card's second line while the car is connected: what the car helper is
     * doing, from [proxy] (FocusProxy.describe(), passed on in the helper's snapshot). [canSee]:
     * the helper can tell what plays, from the audio scans (app detection) or the media sessions
     * (media control). Null when there's nothing worth a line.
     */
    fun carHelper(proxy: String, proxyOn: Boolean, canSee: Boolean): Status? = when {
        !proxyOn -> Status(Level.OFF, "Car helper is off")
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
