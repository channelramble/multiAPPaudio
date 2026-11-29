package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppAudioTest {

    @Test
    fun appAudioIsWhatThePanelLists() {
        for (usage in listOf("USAGE_MEDIA", "USAGE_GAME", "USAGE_UNKNOWN", "USAGE_ASSISTANCE_NAVIGATION_GUIDANCE", "USAGE_ASSISTANT")) {
            assertTrue(usage, AppAudio.isAppUsage(usage))
        }
    }

    @Test
    fun callsRingtonesAlarmsNotificationsAndSystemSoundsAreNot() {
        for (usage in listOf(
            "USAGE_VOICE_COMMUNICATION", "USAGE_VOICE_COMMUNICATION_SIGNALLING", "USAGE_ALARM",
            "USAGE_NOTIFICATION", "USAGE_NOTIFICATION_RINGTONE", "USAGE_NOTIFICATION_EVENT",
            "USAGE_NOTIFICATION_COMMUNICATION_REQUEST", "USAGE_ASSISTANCE_ACCESSIBILITY",
            "USAGE_ASSISTANCE_SONIFICATION", "USAGE_CALL_ASSISTANT", "USAGE_EMERGENCY", "USAGE_SAFETY",
            "USAGE_VEHICLE_STATUS", "USAGE_ANNOUNCEMENT", "USAGE_SPEAKER_CLEANUP",
        )) {
            assertFalse(usage, AppAudio.isAppUsage(usage))
        }
    }

    @Test
    fun numbersAreDecidedByWhatTheyAre() {
        // AudioDump names AudioFlinger's hex values it knows and writes the rest as numbers.
        assertTrue(AppAudio.isAppUsage("USAGE_1"))
        assertTrue(AppAudio.isAppUsage("USAGE_14"))
        assertFalse(AppAudio.isAppUsage("USAGE_6")) // ringtone
        assertFalse(AppAudio.isAppUsage("USAGE_17")) // call assistant
        assertFalse(AppAudio.isAppUsage("USAGE_1000")) // emergency
        // AudioService's text for a usage AudioAttributes can't name (USAGE_VIRTUAL_SOURCE is one).
        assertFalse(AppAudio.isAppUsage("unknown usage 15"))
        assertFalse(AppAudio.isAppUsage("unknown"))
    }

    @Test
    fun aUsageTheDumpCouldNotReadCountsAsAppAudio() {
        for (usage in listOf("USAGE_-1", "?", "", "USAGE_UNREADABLE")) {
            assertTrue("'$usage'", AppAudio.isAppUsage(usage))
        }
    }

    @Test
    fun systemUidsAreNoAppsInAnyUser() {
        assertTrue(AppAudio.isAppUid(10_234))
        assertTrue(AppAudio.isAppUid(10 * 100_000 + 10_234)) // a work profile's copy
        assertFalse(AppAudio.isAppUid(1_000))
        assertFalse(AppAudio.isAppUid(10 * 100_000 + 1_000))
        assertFalse(AppAudio.isAppUid(1_041)) // audioserver
    }

    @Test
    fun readsTheMuteAppsCommandFromTheMutedState() {
        assertTrue(AppAudio.isMutedByAppOps("opPlayAudio"))
        assertTrue(AppAudio.isMutedByAppOps("streamVolume opPlayAudio"))
        assertTrue(AppAudio.isMutedByAppOps("appOps")) // Android 14's name
        assertFalse(AppAudio.isMutedByAppOps("streamVolume portVolume"))
        assertFalse(AppAudio.isMutedByAppOps("none"))
        assertFalse(AppAudio.isMutedByAppOps(""))
    }
}
