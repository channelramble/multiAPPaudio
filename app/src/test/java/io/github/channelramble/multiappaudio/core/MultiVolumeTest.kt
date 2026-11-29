package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiVolumeTest {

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

    @Test
    fun readsWhatMultiVolumeTellsTheAudioServer() {
        val seen = MultiVolume.parse(dump, senderUid = 10285)
        assertEquals(4, seen.commands.size)
        assertEquals(listOf(10388, 10388, 10388, 10512), seen.commands.map { it.uid })
        assertEquals(listOf(1.0f, 0.4f, 0.0f, 1.0f), seen.commands.map { it.level })
    }

    @Test
    fun reportsTheLatestLevelOfAppsItTurnedDown() {
        val seen = MultiVolume.parse(dump, senderUid = 10285)
        // YouTube went 100% -> 40% -> muted; Apple Music was left at 100%.
        assertEquals(mapOf(10388 to 0.0f), seen.turnedDown)
    }

    @Test
    fun agesTheLastCommandAgainstTheDumpsOwnClock() {
        val seen = MultiVolume.parse(dump, senderUid = 10285)
        assertEquals(52_859L, seen.lastAgeMs) // 22:10:56.815 -> 22:11:49.674
    }

    @Test
    fun ignoresOtherAppsParameters() {
        val seen = MultiVolume.parse(dump, senderUid = 10999)
        assertTrue(seen.commands.isEmpty())
        assertNull(seen.lastAgeMs)
        assertTrue(seen.turnedDown.isEmpty())
    }
}
