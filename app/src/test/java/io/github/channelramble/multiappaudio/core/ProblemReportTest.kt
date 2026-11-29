package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProblemReportTest {

    // Shape of `dumpsys activity service com.google.android.projection.gearhead` on a razr fold
    // (Android Auto 18.1): two services print the same audio log, and the session end is noisy.
    private val dump = """
        |SERVICE com.google.android.projection.gearhead/com.google.android.apps.auto.carservice.gmscorecompat.CarChimeraService ee2cdc3 pid=13760 user=0
        |  Client:
        |    [AUDIO] Dumping the last 3 logs.
        |    11-28 22:41:49.007 I CAR.AUDIO.AFM : Requesting initial Android audio focus
        |    11-28 22:41:49.008 I CAR.AUDIO.FOCUS : Sending AUDIO_FOCUS_RELEASE to HU for app null due to Android focus change: LOSS
        |    11-28 22:41:49.050 I CAR.GAL.AUDIO.LITE : Got audio focus state from car:AUDIO_FOCUS_STATE_LOSS
        |    11-28 22:41:49.221 I CAR.AUDIO.AFM : Received onAudioFocusGrant. gainRequest: GAIN_TR_MAY_DUCK, requestResult: GRANTED, clientId: android.media.AudioManager@7d0c6d4, packageName: com.android.systemui, clientUid: 10449
        |    11-28 22:41:49.371 I CAR.AUDIO.MEDIA : Requesting bottom half for stream
        |    11-28 22:41:49.871 I CAR.AUDIO.CHANNEL : Couldn't get bottom half for 0
        |    11-28 22:43:09.680 W CAR.AUDIO.FOCUS : Car audio focus handler didn't start or already stopped
        |SERVICE com.google.android.projection.gearhead/com.google.android.apps.auto.carservice.service.impl.GearheadCarStartupService 62db54d pid=13760 user=0
        |    [AUDIO] Dumping the last 3 logs.
        |    11-28 22:41:49.008 I CAR.AUDIO.FOCUS : Sending AUDIO_FOCUS_RELEASE to HU for app null due to Android focus change: LOSS
        |    11-28 22:41:49.007 I CAR.AUDIO.AFM : Requesting initial Android audio focus
        |    11-28 22:43:09.687 W CAR.SERVICE : Critical error 3 detail: 52 msg: io error
    """.trimMargin()

    @Test
    fun keepsWhatAndroidAutoAskedTheCarForInOrderWithoutDuplicates() {
        val lines = ProblemReport.androidAutoFocusLines(dump)
        assertEquals(
            listOf(
                "11-28 22:41:49.007 I CAR.AUDIO.AFM : Requesting initial Android audio focus",
                "11-28 22:41:49.008 I CAR.AUDIO.FOCUS : Sending AUDIO_FOCUS_RELEASE to HU for app null due to Android focus change: LOSS",
                "11-28 22:41:49.050 I CAR.GAL.AUDIO.LITE : Got audio focus state from car:AUDIO_FOCUS_STATE_LOSS",
                "11-28 22:41:49.371 I CAR.AUDIO.MEDIA : Requesting bottom half for stream",
                "11-28 22:41:49.871 I CAR.AUDIO.CHANNEL : Couldn't get bottom half for 0",
                "11-28 22:43:09.687 W CAR.SERVICE : Critical error 3 detail: 52 msg: io error",
            ),
            lines,
        )
    }

    @Test
    fun keepsOnlyTheNewestLines() {
        val lines = ProblemReport.androidAutoFocusLines(dump, max = 2)
        assertEquals(2, lines.size)
        assertTrue(lines.last().contains("Critical error"))
    }

    @Test
    fun anUnrelatedDumpGivesNothing() {
        assertTrue(ProblemReport.androidAutoFocusLines("Permission Denial: can't dump").isEmpty())
    }
}
