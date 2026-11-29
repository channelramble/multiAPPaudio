package io.github.channelramble.multiappaudio

import io.github.channelramble.multiappaudio.core.ActiveApps.App
import io.github.channelramble.multiappaudio.core.ActiveApps.State.PAUSED
import io.github.channelramble.multiappaudio.core.ActiveApps.State.PLAYING
import io.github.channelramble.multiappaudio.core.ActiveApps.State.STOPPED
import io.github.channelramble.multiappaudio.core.AppVolumes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class MixerNotificationTest {

    private fun names(apps: List<App>) = apps.map { it.pkg }

    @Test
    fun everyAppGetsARowWhileTheyFit() {
        val apps = listOf(App("maps", PLAYING), App("music", STOPPED), App("youtube", PAUSED))
        assertEquals(apps, MixerNotification.rows(apps))
    }

    @Test
    fun playingAppsComeFirstWhenThereAreTooMany() {
        // In the car: Maps' prompts count, and alphabetically YouTube came fourth and had no row.
        val apps = listOf(
            App("maps", PLAYING), App("music", PAUSED), App("spotify", PLAYING), App("youtube", PLAYING),
        )
        assertEquals(listOf("maps", "spotify", "youtube"), names(MixerNotification.rows(apps)))
    }

    @Test
    fun rowsKeepTheListsOrder() {
        val apps = listOf(App("a", PAUSED), App("b", PLAYING), App("c", STOPPED), App("d", PLAYING))
        assertEquals(listOf("a", "b", "d"), names(MixerNotification.rows(apps)))
    }

    @Test
    fun theSummarySaysHowManyMoreThereAre() {
        val shown = listOf(App("maps", PLAYING), App("youtube", PLAYING))
        val text = { app: App -> MixerNotification.summaryText(app, app.pkg, if (app.pkg == "maps") 100 else 40) }
        assertEquals("maps 100% · youtube 40% · +2 more", MixerNotification.summary(shown, 2, text))
        assertEquals("maps 100% · youtube 40%", MixerNotification.summary(shown, 0, text))
    }

    @Test
    fun anAppAndroidMutesSaysSoWhateverItsLevelOrState() {
        // The Mute apps command: its level would read 40% and nothing of it would be heard.
        assertEquals("YouTube · Muted by Android", MixerNotification.rowName(App("yt", PLAYING, muted = true), "YouTube"))
        assertEquals("YouTube · Muted by Android", MixerNotification.rowName(App("yt", PAUSED, muted = true), "YouTube"))
        assertEquals(
            "YouTube · Muted by Android",
            MixerNotification.rowName(App("yt", PLAYING, blocked = true, muted = true), "YouTube"),
        )
        assertEquals("YouTube Muted by Android", MixerNotification.summaryText(App("yt", PLAYING, muted = true), "YouTube", 40))
    }

    @Test
    fun anAppTheLevelCantReachSaysSo() {
        val blocked = App("game", PLAYING, blocked = true, blockReason = AppVolumes.Block.REFUSED)
        assertEquals("Asphalt · Can't adjust", MixerNotification.rowName(blocked, "Asphalt"))
        assertEquals("Asphalt · Can't adjust", MixerNotification.rowName(blocked.copy(state = STOPPED), "Asphalt"))
        assertEquals("Asphalt Can't adjust", MixerNotification.summaryText(blocked, "Asphalt", 40))
    }

    @Test
    fun otherwiseARowSaysWhetherItPlaysAndTheSummaryGivesTheLevel() {
        assertEquals("YouTube", MixerNotification.rowName(App("yt", PLAYING), "YouTube"))
        assertEquals("YouTube · Paused", MixerNotification.rowName(App("yt", PAUSED), "YouTube"))
        assertEquals("YouTube · Stopped", MixerNotification.rowName(App("yt", STOPPED), "YouTube"))
        assertEquals("YouTube 40%", MixerNotification.summaryText(App("yt", PLAYING), "YouTube", 40))
        assertEquals("its own level at 0%", "YouTube Muted", MixerNotification.summaryText(App("yt", PAUSED), "YouTube", 0))
    }

    @Test
    fun theExpandedHintWarnsOfAMediaVolumeAtZero() {
        assertEquals("Tap for sliders", MixerNotification.hint(silentOutput = false, more = 0))
        assertEquals("+1 more · Tap for sliders", MixerNotification.hint(silentOutput = false, more = 1))
        assertEquals("${MixerNotification.SILENT_OUTPUT}\nTap for sliders", MixerNotification.hint(silentOutput = true, more = 0))
    }

    @Test
    fun aNameChangingAloneIsANewNotification() {
        // The phone's language changes: "Clock" becomes "Reloj", and nothing else does.
        val apps = listOf(App("com.android.deskclock", PLAYING), App("yt", PAUSED))
        fun key(clock: String) = MixerNotification.key(
            apps, emptyMap(), hasDump = true, readable = true, maxPercent = 100, silentOutput = false,
        ) { if (it == "yt") "YouTube" else clock }
        assertEquals(key("Clock"), key("Clock"))
        assertNotEquals(key("Clock"), key("Reloj"))
    }

    @Test
    fun thePlainNotificationSaysWhatTheHelperRunsFor() {
        assertEquals("Helper running", MixerNotification.helperText(levels = false, car = false, calls = false))
        assertEquals("Helper running for Android Auto", MixerNotification.helperText(levels = false, car = true, calls = false))
        assertEquals("Helper running for Android Auto and calls", MixerNotification.helperText(levels = false, car = true, calls = true))
        assertEquals(
            "Helper running for app levels, Android Auto and calls",
            MixerNotification.helperText(levels = true, car = true, calls = true),
        )
    }
}
