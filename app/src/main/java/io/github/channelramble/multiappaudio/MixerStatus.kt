package io.github.channelramble.multiappaudio

import android.media.AudioDeviceInfo
import io.github.channelramble.multiappaudio.MainStatus.Notifications

/**
 * The App volume panel's status text, worked out from plain values so it can be tested without a
 * phone. [MixerActivity] reads the values and shows the result.
 */
object MixerStatus {

    /** What the panel says when nothing needs saying. */
    const val HOW = "Changes apply as you drag. Tap a percentage to reset it."

    /**
     * The panel's status, most important first. Without DUMP ([grantDump]: its command), before
     * the helper runs, or while it can't read the players ([unreadable]: why), only that.
     * Otherwise where media plays ([output]) and whether the phone's media volume is 0 there
     * ([silentOutput]), then why apps can't be adjusted ([blocked]) or heard ([muted]), and
     * whether Music balance is stuck ([balanceTrouble]) or the notification's own controls are
     * hidden ([notifications]). With no warning, what Music balance does ([balance]) or, without
     * it, how the panel works. While it holds an app ([holding]) its line shows with the
     * warnings too: it says what the app's slider does right now.
     */
    fun text(
        grantDump: String?, running: Boolean, unreadable: String?, output: String?, silentOutput: Boolean,
        blocked: String?, muted: String?, notifications: String?,
        balance: String? = null, balanceTrouble: String? = null, holding: Boolean = false,
    ): String {
        if (grantDump != null) return "Grant DUMP once over ADB so playing apps show up here:\n$grantDump"
        if (!running) return "Starting…"
        if (unreadable != null) return "Can't see which apps are playing, so changes won't apply yet ($unreadable)."
        val warnings = listOfNotNull(MixerNotification.SILENT_OUTPUT.takeIf { silentOutput }, blocked, muted, balanceTrouble, notifications)
        val rest = if (warnings.isEmpty()) listOf(balance ?: HOW) else warnings + listOfNotNull(balance.takeIf { holding })
        return (listOfNotNull(output) + rest).joinToString("\n")
    }

    /**
     * What Music balance does right now, or null with no background app listed. [names]: the
     * background apps that are listed. [held]: the ones among them it has turned down under
     * something at this moment, whose sliders then show where, and set how far under.
     */
    fun balance(names: List<String>, held: List<String> = emptyList()): String? = when {
        names.isEmpty() -> null
        held.size == 1 -> "Music balance is holding ${held[0]} under the rest. Move its slider while both play to set how far under."
        held.isNotEmpty() -> "Music balance is holding ${MainStatus.join(held)} under the rest. Move their sliders while they play to set how far under."
        else -> "Music balance turns ${MainStatus.join(names)} down while something else plays."
    }

    /**
     * The line for apps Android itself mutes ([names]), whose levels do nothing until it stops.
     * [chosen]: all of them were picked under Mute apps, so it's that command; otherwise Do Not
     * Disturb can do it too. Null when there are none.
     */
    fun muted(names: List<String>, chosen: Boolean): String? {
        if (names.isEmpty()) return null
        val who = MainStatus.join(names)
        val one = names.size == 1
        val levels = if (one) "its level does" else "their levels do"
        val them = if (one) "it" else "them"
        return if (chosen) {
            "Android is muting $who (the Mute apps command), so $levels nothing here. " +
                "${if (one) "Its" else "Their"} undo command, under Mute apps in Settings, brings $them back."
        } else {
            "Android is muting $who (the Mute apps command, or Do Not Disturb), so $levels nothing here. " +
                "If it's the Mute apps command, its undo command brings $them back."
        }
    }

    /**
     * The line for when the App volume notification, and with it its - / +, doesn't show, from
     * what Android says ([state]); only while "Keep the App volume notification" is on
     * ([volumeNotification]). Null when it shows.
     */
    fun notifications(state: Notifications, volumeNotification: Boolean): String? = when {
        !volumeNotification -> null
        state == Notifications.BLOCKED ->
            "Notifications are off for this app, so the App volume notification and its - / + don't show."
        state == Notifications.CHANNEL_OFF ->
            "The App volume notification is turned off in Settings, so its - / + don't show."
        else -> null
    }

    /** An output media plays on: its AudioDeviceInfo type, and its product name. */
    data class Output(val type: Int, val name: String?)

    /**
     * Where media plays now, e.g. "Playing on Galaxy Buds", from AudioManager's devices for media
     * ([outputs]); null when Android doesn't say. A built-in output's product name is the phone's
     * [model], which says nothing, so those go by type. [androidAuto]: the car is connected, so
     * an output captured by another app is Android Auto taking the sound to the car.
     */
    fun output(outputs: List<Output>, model: String?, androidAuto: Boolean): String? {
        val names = outputs.map { name(it, model, androidAuto) }.distinct()
        return if (names.isEmpty()) null else "Playing on ${MainStatus.join(names)}"
    }

    private fun name(output: Output, model: String?, androidAuto: Boolean): String {
        val own = output.name?.trim()?.takeIf { it.isNotEmpty() && it != model }
        return when (output.type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> "the phone's speaker"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "the phone's earpiece"
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired headphones"
            // Android Auto takes the sound with a loopback mix, as screen mirroring does.
            AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> if (androidAuto) "Android Auto" else "a mirrored screen"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID -> own ?: "a Bluetooth device"
            AudioDeviceInfo.TYPE_BLE_BROADCAST -> own ?: "a Bluetooth broadcast"
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_USB_HEADSET ->
                own ?: "a USB device"
            AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC -> own ?: "HDMI"
            else -> own ?: "an output of type ${output.type}"
        }
    }
}
