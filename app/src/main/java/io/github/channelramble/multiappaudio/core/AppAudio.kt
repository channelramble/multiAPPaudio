package io.github.channelramble.multiappaudio.core

/**
 * Which players are an app's own audio: what the App volume controls list ([ActiveApps]) and what
 * an app's level applies to ([AppVolumes]). One rule for both, so a level can only ever reach audio
 * the panel shows. Calls, ringtones, alarms, notifications, accessibility and system sounds are left
 * alone: turning an app down must never silence its ringtone, an alarm or the other side of a call.
 */
object AppAudio {
    /** App ids start here in every user (Process.FIRST_APPLICATION_UID); below are system uids. */
    private const val FIRST_APP_ID = 10_000
    private const val PER_USER_RANGE = 100_000

    /** App audio worth a volume control, by AudioAttributes name and by audio_usage_t number. */
    private val APP_USAGES = mapOf(
        "USAGE_UNKNOWN" to 0, "USAGE_MEDIA" to 1, "USAGE_ASSISTANCE_NAVIGATION_GUIDANCE" to 12,
        "USAGE_GAME" to 14, "USAGE_ASSISTANT" to 16,
    )

    /** Every other usage Android has (AudioAttributes.usageToString), so none is taken for an unreadable one. */
    private val OTHER_USAGES = setOf(
        "USAGE_VOICE_COMMUNICATION", "USAGE_VOICE_COMMUNICATION_SIGNALLING", "USAGE_ALARM",
        "USAGE_NOTIFICATION", "USAGE_NOTIFICATION_RINGTONE", "USAGE_NOTIFICATION_COMMUNICATION_REQUEST",
        "USAGE_NOTIFICATION_COMMUNICATION_INSTANT", "USAGE_NOTIFICATION_COMMUNICATION_DELAYED",
        "USAGE_NOTIFICATION_EVENT", "USAGE_ASSISTANCE_ACCESSIBILITY", "USAGE_ASSISTANCE_SONIFICATION",
        "USAGE_VIRTUAL_SOURCE", "USAGE_CALL_ASSISTANT",
        // System usages (1000 and up).
        "USAGE_EMERGENCY", "USAGE_SAFETY", "USAGE_VEHICLE_STATUS", "USAGE_ANNOUNCEMENT", "USAGE_SPEAKER_CLEANUP",
    )

    /**
     * A usage as a number: AudioDump writes "USAGE_<n>" for an AudioFlinger value it has no name
     * for (and "USAGE_-1" for a cell it couldn't read), and AudioService prints "unknown usage <n>"
     * for a value AudioAttributes can't name.
     */
    private val NUMBERED = Regex("""^(?:USAGE_|unknown usage )(-?\d+)$""")

    /** AudioDump's AudioService pattern keeps only the first word of "unknown usage <n>". */
    private const val UNNAMED = "unknown"

    /** False for system uids, in every user: another profile's system uid (1001000) is no app either. */
    fun isAppUid(uid: Int): Boolean = uid % PER_USER_RANGE >= FIRST_APP_ID

    /**
     * Whether a player with [usage] (as [AudioDump.Player.usage] gives it) is app audio. Every usage
     * Android names, by name or number, is decided by what it is; one the dump couldn't read at all
     * counts as app audio, so a dump format change can't hide every app from the controls.
     */
    fun isAppUsage(usage: String): Boolean {
        if (usage in APP_USAGES) return true
        if (usage in OTHER_USAGES || usage == UNNAMED) return false
        val number = NUMBERED.find(usage)?.groupValues?.get(1)?.toIntOrNull() ?: return true
        // A negative number is a cell that couldn't be read; any other is a real usage.
        return number < 0 || number in APP_USAGES.values
    }

    /**
     * Whether a player's muted state ([AudioDump.Player.muted]) says Android silences it through the
     * PLAY_AUDIO app-op: the Mute apps command, or Do Not Disturb muting that kind of sound. It is
     * "opPlayAudio" from Android 15 and "appOps" on Android 14; older versions don't report it.
     */
    fun isMutedByAppOps(muted: String): Boolean = muted.split(' ').any { it == "opPlayAudio" || it == "appOps" }
}
