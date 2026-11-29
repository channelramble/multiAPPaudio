package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The parser against real dumps from a motorola razr fold 2026 (Android 16, API 36, build
 * W3WBS36.36-123-2-1), taken with `adb shell dumpsys` and by the app's own reports:
 *
 * * apple-music: Apple Music playing, multi-app audio mode on (but not applied, see
 *   [AudioDump.mediaGainInFocusStack]); `audio` and `audio_flinger` taken at the same moment.
 * * youtube: YouTube playing as a pass-through app, Android Auto's request at the bottom of the
 *   focus stack; both dumps from one report.
 * * android-auto: Android Auto connected, nothing playing, an empty focus stack.
 *
 * The files in resources/dumps are public, so they keep only what the parser reads. From
 * `dumpsys audio`: MediaFocusControl's stack and multi-focus lines and PlaybackActivityMonitor's
 * player list, with object hashes and each focus owner's listener class taken out. From
 * `dumpsys media.audio_flinger`: the thread dump, without the HAL's signal power history and with
 * each thread's local log cut to its first 8 entries. Nothing else was changed.
 *
 * Add a dump of each new Android version (and of other phones) the same way: a test that breaks
 * on a new dump is the point, since that format change would otherwise only show as apps keeping
 * full volume.
 */
class AudioDumpGoldenTest {

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/dumps/$name")) { "missing test resource dumps/$name" }.readText()

    private val androidAuto = "com.google.android.projection.gearhead"

    private fun audio(moment: String) = AudioDump.parse(fixture("razr-audio-$moment.txt"), AudioDump.AUDIO_SERVICE)

    private fun flinger(moment: String) = AudioDump.parse(fixture("razr-audio_flinger-$moment.txt"), AudioDump.AUDIO_FLINGER)

    /** uid, session, usage and state of every player, in dump order. */
    private fun summary(dump: AudioDump) = dump.players.map { "${it.uid} ${it.sessionId} ${it.usage} ${it.state}" }

    @Test
    fun appleMusicWithMultiFocusOn() {
        val dump = audio("apple-music")
        assertEquals(
            listOf(
                "1000 0 USAGE_ASSISTANCE_SONIFICATION idle",
                "10449 0 USAGE_ASSISTANCE_SONIFICATION idle",
                "10264 0 USAGE_NOTIFICATION_EVENT idle",
                "10515 673 USAGE_MEDIA idle",
                "10512 417 USAGE_MEDIA started",
            ),
            summary(dump),
        )
        assertEquals("none", dump.players.last().muted)
        assertNull(dump.unparsed)
        assertEquals(true, dump.multiAudioFocusEnabled)
        assertEquals(false, dump.externalFocusPolicy)
        assertTrue(dump.focusReadable)
        assertEquals(
            listOf(AudioDump.FocusEntry("com.apple.android.music", "GAIN", "none", 10512, "USAGE_MEDIA")),
            dump.focusStack,
        )
        assertTrue(dump.multiFocusList.isEmpty())
        // Motorola reports the mode on, yet the media app sits in the ordinary stack.
        assertTrue(dump.mediaGainInFocusStack)
        val focus = dump.focusSection()
        assertTrue(focus.contains("-- pack: com.apple.android.music --"))
        assertTrue(focus.contains("Multi Audio Focus enabled :true"))
    }

    @Test
    fun appleMusicTracks() {
        val dump = flinger("apple-music")
        assertEquals(
            listOf(
                "10449 1785 USAGE_ASSISTANCE_SONIFICATION stopped",
                "10515 673 USAGE_MEDIA idle",
                "10512 417 USAGE_MEDIA started",
            ),
            summary(dump),
        )
        assertNull(dump.unparsed)
        // AudioFlinger knows nothing about audio focus.
        assertNull(dump.multiAudioFocusEnabled)
        assertNull(dump.externalFocusPolicy)
        assertFalse(dump.focusReadable)
        assertTrue(dump.focusStack.isEmpty())
    }

    @Test
    fun youtubePassThroughWithAndroidAutosRequestInTheStack() {
        val dump = audio("youtube")
        assertEquals(
            listOf(
                "1000 0 USAGE_ASSISTANCE_SONIFICATION idle",
                "10449 0 USAGE_ASSISTANCE_SONIFICATION idle",
                "10264 0 USAGE_NOTIFICATION_EVENT idle",
                "10515 673 USAGE_MEDIA idle",
                "10512 417 USAGE_MEDIA paused",
                "10387 401 USAGE_MEDIA paused",
                "10388 113 USAGE_MEDIA started",
            ),
            summary(dump),
        )
        assertEquals("streamVolume portVolume", dump.players.last().muted)
        assertNull(dump.unparsed)
        assertEquals(false, dump.multiAudioFocusEnabled)
        assertEquals(false, dump.externalFocusPolicy)
        assertEquals(
            listOf(AudioDump.FocusEntry(androidAuto, "GAIN", "none", 10221, "USAGE_UNKNOWN")),
            dump.focusStack,
        )
        assertFalse(dump.mediaGainInFocusStack)
    }

    @Test
    fun youtubeTracksLeaveClosedThreadsOut() {
        // The dump also lists threads closed in the last minutes, some still showing YouTube's
        // old track; only the live ones count.
        val dump = flinger("youtube")
        assertEquals(
            listOf(
                "10449 1873 USAGE_ASSISTANCE_SONIFICATION stopped",
                "10515 673 USAGE_MEDIA idle",
                "10388 113 USAGE_MEDIA started",
                "10512 417 USAGE_MEDIA idle",
                "10387 401 USAGE_MEDIA idle",
            ),
            summary(dump),
        )
        assertEquals(listOf(339, 167, 385, 386, 387), dump.players.map { it.piid })
        assertNull(dump.unparsed)
    }

    @Test
    fun androidAutoConnectedWithNothingPlaying() {
        val dump = audio("android-auto")
        assertEquals(
            listOf(
                "1000 0 USAGE_ASSISTANCE_SONIFICATION idle",
                "10449 0 USAGE_ASSISTANCE_SONIFICATION idle",
                "10264 0 USAGE_NOTIFICATION_EVENT idle",
                "10515 673 USAGE_MEDIA idle",
                "10512 417 USAGE_MEDIA paused",
                "10387 401 USAGE_MEDIA paused",
                "10449 2689 USAGE_VOICE_COMMUNICATION stopped",
            ),
            summary(dump),
        )
        assertNull(dump.unparsed)
        assertEquals(false, dump.multiAudioFocusEnabled)
        assertEquals(false, dump.externalFocusPolicy)
        assertTrue(dump.focusReadable)
        assertTrue(dump.focusStack.isEmpty())
        assertFalse(dump.mediaGainInFocusStack)
    }

    @Test
    fun bothSourcesAgreeOnWhatPlays() {
        for (moment in listOf("apple-music", "youtube")) {
            fun playing(dump: AudioDump) = dump.players.filter { it.state == "started" }.map { it.uid to it.sessionId }
            assertEquals(moment, playing(audio(moment)), playing(flinger(moment)))
        }
    }

    @Test
    fun aTrackFormatChangeIsReportedNotTakenForSilence() {
        // As if a new build printed the client column without the uid.
        val changed = fixture("razr-audio_flinger-youtube.txt").replace(Regex("""(\d+)/\s*(\d+)"""), "$1")
        val dump = AudioDump.parse(changed, AudioDump.AUDIO_FLINGER)
        assertTrue(dump.players.isEmpty())
        assertTrue(dump.unparsed!!, dump.unparsed!!.startsWith("S 339 no 4930 1873 526 S"))
    }

    @Test
    fun aPlayerFormatChangeIsReportedNotTakenForSilence() {
        val changed = fixture("razr-audio-youtube.txt").replace("u/pid:", "uid/pid=")
        val dump = AudioDump.parse(changed, AudioDump.AUDIO_SERVICE)
        assertTrue(dump.players.isEmpty())
        assertTrue(dump.unparsed!!, dump.unparsed!!.contains("AudioPlaybackConfiguration piid:71"))
        // The focus details don't depend on the player list.
        assertEquals(listOf(androidAuto), dump.focusStack.map { it.pkg })
    }
}
