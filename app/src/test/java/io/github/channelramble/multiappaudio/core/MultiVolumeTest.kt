package io.github.channelramble.multiappaudio.core

import android.content.pm.ApplicationInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class MultiVolumeTest {

    // The phone's clock when the dumps below were taken.
    private val deviceNow = LocalDateTime.of(2026, 11, 28, 22, 12, 0)

    // The shape of `dumpsys media.audio_flinger` on a Motorola razr fold 2026 (Android 16).
    private val dump = """
        |Start begin: 11-28 14:19:55.977
        |Start end:   11-28 14:19:59.315
        |Now:         11-28 22:11:49.674
        |Notification Clients:
        |   pid    uid  name
        |  8090  10285  com.motorola.dynamicvolume
        |
        | ## BEGIN setParameters dump
        |
        |  Rejected setParameters:
        |
        |  App setParameters:
        |    11-28 19:00:28.782 UID 10285, 2 KVP received: u1=10388;v1=1.0;
        |    11-28 21:54:16.228 UID 10258, 1 KVP received: game_mic_mode=1
        |    11-28 21:54:59.080 UID 10285, 2 KVP received: u1=10388;v1=0.4;
        |    11-28 22:04:32.958 UID 10512, 1 KVP received: satc_whitelist_app_mode=off
        |    11-28 22:10:56.815 UID 10285, 4 KVP received: u1=10388;v1=0.0;u2=10512;v2=1.0;
        |
        |  System setParameters:
        |    11-28 19:07:42.483 UID  1000, 1 KVP received: rotation=0
    """.trimMargin()

    // From the same phone later that evening (report-20261129-001055): Multi-volume's own slider
    // turned YouTube Music (uid 10387) down to 10%, then switching Multi-volume off reset it.
    private fun session(now: String, vararg extra: String) = (
        listOf(
            "Now:         $now",
            "  App setParameters:",
            "    11-28 22:20:18.325 UID 10285, 2 KVP received: uid=-1;app_volume=1.0",
            "    11-28 22:20:27.814 UID 10285, 2 KVP received: uid=10387;app_volume=0.630958",
            "    11-28 22:20:27.821 UID 10285, 2 KVP received: uid=10387;app_volume=0.0",
            "    11-28 22:20:28.426 UID 10285, 2 KVP received: uid=10387;app_volume=0.039810997",
            "    11-28 22:20:30.037 UID 10285, 2 KVP received: u1=10387;v1=0.06309611;",
            "    11-28 22:20:48.236 UID 10285, 2 KVP received: u1=10387;v1=0.10000052;",
        ) + extra
        ).joinToString("\n")

    private val reset = "    11-28 22:23:17.718 UID 10285, 2 KVP received: uid=10387;app_volume=1.0"
    private val sessionNow = LocalDateTime.of(2026, 11, 28, 22, 24, 0)

    @Test
    fun readsWhatMultiVolumeTellsTheAudioServer() {
        val seen = MultiVolume.parse(dump, senderUid = 10285, deviceNow = deviceNow)
        assertEquals(4, seen.commands.size)
        assertEquals(listOf(10388, 10388, 10388, 10512), seen.commands.map { it.uid })
        assertEquals(listOf(1.0f, 0.4f, 0.0f, 1.0f), seen.commands.map { it.level })
    }

    @Test
    fun reportsTheLatestLevelOfAppsItTurnedDown() {
        val seen = MultiVolume.parse(dump, senderUid = 10285, deviceNow = deviceNow)
        // YouTube went 100% -> 40% -> muted; Apple Music was left at 100%.
        assertEquals(mapOf(10388 to 0.0f), seen.turnedDown)
        assertTrue(seen.turnedDownEarlier.isEmpty())
    }

    @Test
    fun agesTheLastCommandAgainstTheDumpsOwnClock() {
        val seen = MultiVolume.parse(dump, senderUid = 10285, deviceNow = deviceNow)
        assertEquals(52_859L, seen.lastAgeMs) // 22:10:56.815 -> 22:11:49.674
    }

    @Test
    fun ignoresOtherAppsParameters() {
        val seen = MultiVolume.parse(dump, senderUid = 10999, deviceNow = deviceNow)
        assertTrue(seen.commands.isEmpty())
        assertNull(seen.lastAgeMs)
        assertTrue(seen.turnedDown.isEmpty())
    }

    @Test
    fun readsItsOwnSliderAsALevel() {
        val seen = MultiVolume.parse(session("11-28 22:21:00.000"), senderUid = 10285, deviceNow = sessionNow)
        val slider = seen.commands.filter { !it.applied && it.uid == 10387 }
        assertEquals(listOf(0.630958f, 0.0f, 0.039810997f), slider.map { it.level })
        assertEquals(mapOf(10387 to 0.10000052f), seen.turnedDown)
    }

    @Test
    fun switchingItOffClearsTheWarning() {
        // The reset that switching Multi-volume off sends puts YouTube Music back to 100%, and
        // nothing since says it's on.
        val seen = MultiVolume.parse(session("11-28 22:23:30.000", reset), senderUid = 10285, deviceNow = sessionNow)
        assertTrue(seen.turnedDown.isEmpty())
        assertTrue(seen.turnedDownEarlier.isEmpty())
        assertNull(seen.lastAgeMs)
    }

    @Test
    fun aLevelAppliedAfterAResetMeansItIsStillOn() {
        val again = "    11-28 22:23:40.000 UID 10285, 2 KVP received: u1=10387;v1=1.0;"
        val seen = MultiVolume.parse(session("11-28 22:24:00.000", reset, again), senderUid = 10285, deviceNow = sessionNow)
        assertTrue(seen.turnedDown.isEmpty())
        assertEquals(20_000L, seen.lastAgeMs)
    }

    @Test
    fun aResetForEveryAppClearsThemAll() {
        val text = listOf(
            "Now:         11-28 22:11:00.000",
            "    11-28 22:10:00.000 UID 10285, 4 KVP received: u1=10388;v1=0.0;u2=10512;v2=0.5;",
            "    11-28 22:10:30.000 UID 10285, 2 KVP received: uid=-1;app_volume=1.0",
        ).joinToString("\n")
        val seen = MultiVolume.parse(text, senderUid = 10285, deviceNow = deviceNow)
        assertTrue(seen.turnedDown.isEmpty())
        assertEquals(MultiVolume.ALL_APPS, seen.commands.last().uid)
    }

    @Test
    fun anOldLevelIsNoLongerTakenAsWorkingNow() {
        // YouTube Music turned down three hours before the dump, nothing since.
        val seen = MultiVolume.parse(session("11-29 01:20:48.236"), senderUid = 10285, deviceNow = sessionNow.plusHours(3))
        assertTrue(seen.turnedDown.isEmpty())
        assertEquals(mapOf(10387 to 0.10000052f), seen.turnedDownEarlier)
        assertEquals(3 * 3_600_000L, seen.lastAgeMs)
        assertFalse(seen.lastAgeMs!! <= MultiVolume.RECENT_MS)
    }

    @Test
    fun agesEntriesAcrossNewYear() {
        val text = listOf(
            "Now:         01-01 00:10:00.000",
            "    12-31 23:50:00.000 UID 10285, 2 KVP received: u1=10387;v1=0.25;",
        ).joinToString("\n")
        val seen = MultiVolume.parse(text, senderUid = 10285, deviceNow = LocalDateTime.of(2027, 1, 1, 0, 10, 5))
        assertEquals(20 * 60_000L, seen.lastAgeMs)
        assertEquals(mapOf(10387 to 0.25f), seen.turnedDown)
    }

    @Test
    fun aDumpTakenJustBeforeNewYearIsAgedInItsOwnYear() {
        val text = listOf(
            "Now:         12-31 23:59:59.000",
            "    12-31 23:59:00.000 UID 10285, 2 KVP received: u1=10387;v1=0.25;",
        ).joinToString("\n")
        val seen = MultiVolume.parse(text, senderUid = 10285, deviceNow = LocalDateTime.of(2027, 1, 1, 0, 0, 1))
        assertEquals(59_000L, seen.lastAgeMs)
    }

    @Test
    fun onlyASystemAppIsTakenForMultiVolume() {
        fun info(enabled: Boolean, flags: Int) = ApplicationInfo().also {
            it.enabled = enabled
            it.flags = flags
        }
        assertTrue(MultiVolume.isGenuine(info(enabled = true, flags = ApplicationInfo.FLAG_SYSTEM)))
        // Anyone can install an app under that package name.
        assertFalse(MultiVolume.isGenuine(info(enabled = true, flags = 0)))
        assertFalse(MultiVolume.isGenuine(info(enabled = false, flags = ApplicationInfo.FLAG_SYSTEM)))
    }
}
