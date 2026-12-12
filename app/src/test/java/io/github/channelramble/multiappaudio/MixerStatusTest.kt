package io.github.channelramble.multiappaudio

import android.media.AudioDeviceInfo
import io.github.channelramble.multiappaudio.MainStatus.Notifications
import io.github.channelramble.multiappaudio.MixerStatus.Output
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MixerStatusTest {

    private fun text(
        grantDump: String? = null, running: Boolean = true, unreadable: String? = null, output: String? = null,
        silentOutput: Boolean = false, blocked: String? = null, muted: String? = null, notifications: String? = null,
    ) = MixerStatus.text(grantDump, running, unreadable, output, silentOutput, blocked, muted, notifications)

    // ------------------------------------------------------------------ the status text

    @Test
    fun whatKeepsThePanelFromWorkingIsAllItSays() {
        val grant = "adb shell pm grant pkg android.permission.DUMP"
        assertEquals("Grant DUMP once over ADB so playing apps show up here:\n$grant", text(grantDump = grant, running = false))
        assertEquals("Starting…", text(running = false, output = "Playing on Galaxy Buds"))
        assertEquals(
            "Can't see which apps are playing, so changes won't apply yet (DUMP not granted).",
            text(unreadable = "DUMP not granted", output = "Playing on Galaxy Buds", silentOutput = true),
        )
    }

    @Test
    fun withNothingWrongItSaysHowThePanelWorks() {
        assertEquals(MixerStatus.HOW, text())
        assertEquals("Playing on Galaxy Buds\n${MixerStatus.HOW}", text(output = "Playing on Galaxy Buds"))
    }

    @Test
    fun theOutputComesFirstSoTheMediaVolumeWarningSaysWhichOne() {
        // In the car: which output is silent, the car's or the earbuds that took over.
        assertEquals(
            "Playing on Uconnect\n${MixerNotification.SILENT_OUTPUT}",
            text(output = "Playing on Uconnect", silentOutput = true),
        )
    }

    @Test
    fun everyWarningIsShownInOrder() {
        val all = text(output = "Playing on the phone's speaker", silentOutput = true, blocked = "B.", muted = "M.", notifications = "N.")
        assertEquals("Playing on the phone's speaker\n${MixerNotification.SILENT_OUTPUT}\nB.\nM.\nN.", all)
        assertFalse(all.contains(MixerStatus.HOW))
        assertEquals("N.", text(notifications = "N."))
    }

    // ------------------------------------------------------------------ apps Android mutes

    @Test
    fun musicBalanceSaysWhatItHoldsUnlessSomethingNeedsSaying() {
        // Nothing else plays: what it will do.
        assertEquals("Music balance turns YouTube Music down while something else plays.", MixerStatus.balance(listOf("YouTube Music")))
        assertEquals(
            "Music balance turns Spotify and YouTube Music down while something else plays.",
            MixerStatus.balance(listOf("Spotify", "YouTube Music")),
        )
        // Something does: what it is doing, and what the slider now means.
        val one = MixerStatus.balance(listOf("Spotify", "YouTube Music"), held = listOf("YouTube Music"))
        assertEquals("Music balance is holding YouTube Music under the rest. Move its slider while both play to set how far under.", one)
        assertEquals(
            "Music balance is holding Spotify and YouTube Music under the rest. Move their sliders while they play to set how far under.",
            MixerStatus.balance(listOf("Spotify", "YouTube Music"), held = listOf("Spotify", "YouTube Music")),
        )
        assertEquals(null, MixerStatus.balance(emptyList()))
        fun text(balance: String?, trouble: String? = null, blocked: String? = null, holding: Boolean = false) =
            MixerStatus.text(null, true, null, "Playing on the phone's speaker", false, blocked, null, null, balance, trouble, holding)
        // In place of how the panel works: that needs saying least once the balance is in use.
        assertEquals("Playing on the phone's speaker\n$one", text(one))
        // A warning comes first, and its own trouble is one.
        val idle = MixerStatus.balance(listOf("YouTube Music"))
        assertEquals("Playing on the phone's speaker\nCan't adjust it.", text(idle, blocked = "Can't adjust it."))
        assertEquals("Playing on the phone's speaker\nMusic balance can't measure it.", text(idle, trouble = "Music balance can't measure it."))
        // While it holds an app its line stays under the warning: it says what that app's slider does now.
        assertEquals("Playing on the phone's speaker\nCan't adjust it.\n$one", text(one, blocked = "Can't adjust it.", holding = true))
    }

    @Test
    fun appsMutedWithTheMuteAppsCommandAreToldHowToUndoIt() {
        assertNull(MixerStatus.muted(emptyList(), chosen = true))
        assertEquals(
            "Android is muting YouTube (the Mute apps command), so its level does nothing here. " +
                "Its undo command, under Mute apps in Settings, brings it back.",
            MixerStatus.muted(listOf("YouTube"), chosen = true),
        )
        assertEquals(
            "Android is muting Spotify and YouTube (the Mute apps command), so their levels do nothing here. " +
                "Their undo command, under Mute apps in Settings, brings them back.",
            MixerStatus.muted(listOf("Spotify", "YouTube"), chosen = true),
        )
    }

    @Test
    fun anAppNotChosenHereMayBeDoNotDisturbsDoing() {
        val line = MixerStatus.muted(listOf("YouTube"), chosen = false)!!
        assertTrue(line, line.contains("Do Not Disturb"))
        assertTrue(line, line.endsWith("If it's the Mute apps command, its undo command brings it back."))
    }

    // ------------------------------------------------------------------ a hidden notification

    @Test
    fun aHiddenNotificationIsOnlyWorthALineWhileItsWanted() {
        assertNull(MixerStatus.notifications(Notifications.SHOWN, volumeNotification = true))
        assertTrue(MixerStatus.notifications(Notifications.BLOCKED, volumeNotification = true)!!.startsWith("Notifications are off"))
        assertTrue(MixerStatus.notifications(Notifications.CHANNEL_OFF, volumeNotification = true)!!.contains("turned off in Settings"))
        // "Keep the App volume notification" is off: there are no - / + to miss.
        assertNull(MixerStatus.notifications(Notifications.BLOCKED, volumeNotification = false))
        assertNull(MixerStatus.notifications(Notifications.CHANNEL_OFF, volumeNotification = false))
    }

    // ------------------------------------------------------------------ where media plays

    private val model = "motorola razr fold 2026"

    private fun output(vararg outputs: Output, androidAuto: Boolean = false) = MixerStatus.output(outputs.toList(), model, androidAuto)

    @Test
    fun builtInOutputsGoByTypeNotByThePhonesName() {
        assertEquals("Playing on the phone's speaker", output(Output(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, model)))
        assertEquals("Playing on wired headphones", output(Output(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, model)))
    }

    @Test
    fun bluetoothDevicesGoByTheirName() {
        assertEquals("Playing on Galaxy Buds", output(Output(AudioDeviceInfo.TYPE_BLE_HEADSET, "Galaxy Buds")))
        assertEquals("Playing on Uconnect", output(Output(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, " Uconnect ")))
        // No name of its own.
        assertEquals("Playing on a Bluetooth device", output(Output(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "")))
        assertEquals("Playing on a Bluetooth device", output(Output(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, model)))
    }

    @Test
    fun soundTakenByAnotherAppIsAndroidAutoInTheCar() {
        val captured = Output(AudioDeviceInfo.TYPE_REMOTE_SUBMIX, model)
        assertEquals("Playing on Android Auto", output(captured, androidAuto = true))
        assertEquals("Playing on a mirrored screen", output(captured, androidAuto = false))
    }

    @Test
    fun severalOutputsAreAllNamedOnce() {
        val buds = Output(AudioDeviceInfo.TYPE_BLE_HEADSET, "Galaxy Buds")
        assertEquals(
            "Playing on Galaxy Buds and the phone's speaker",
            output(buds, buds, Output(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, model)),
        )
        assertNull(output())
        assertEquals("Playing on an output of type 99", output(Output(99, null)))
    }
}
