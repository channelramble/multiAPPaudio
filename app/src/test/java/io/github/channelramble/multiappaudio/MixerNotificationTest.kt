package io.github.channelramble.multiappaudio

import io.github.channelramble.multiappaudio.core.ActiveApps.App
import io.github.channelramble.multiappaudio.core.ActiveApps.State.PAUSED
import io.github.channelramble.multiappaudio.core.ActiveApps.State.PLAYING
import io.github.channelramble.multiappaudio.core.ActiveApps.State.STOPPED
import org.junit.Assert.assertEquals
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
        assertEquals("maps 100% · youtube 40% · +2 more", MixerNotification.summary(shown, 2) { "$it ${if (it == "maps") 100 else 40}%" })
        assertEquals("maps 100% · youtube 40%", MixerNotification.summary(shown, 0) { "$it ${if (it == "maps") 100 else 40}%" })
    }

    @Test
    fun theExpandedHintWarnsOfAMediaVolumeAtZero() {
        assertEquals("Tap for sliders", MixerNotification.hint(silentOutput = false, more = 0))
        assertEquals("+1 more · Tap for sliders", MixerNotification.hint(silentOutput = false, more = 1))
        assertEquals("${MixerNotification.SILENT_OUTPUT}\nTap for sliders", MixerNotification.hint(silentOutput = true, more = 0))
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
