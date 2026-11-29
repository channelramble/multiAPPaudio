package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioDumpTest {

    @Test
    fun readsPlayersFromAudioService() {
        val dump = AudioDump.parse(
            """
            |  players:
            |  AudioPlaybackConfiguration piid:215 deviceIds:[2] type:android.media.AudioTrack u/pid:10234/8812 state:started attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MOVIE flags=0x800 tags= bundle=null sessionId:1481 mutedState:none  format:FormatInfo{isSpatialized=false, channelMask=0x3, sampleRate=48000}
            |  AudioPlaybackConfiguration piid:231 deviceIds:[] type:android.media.AudioTrack u/pid:10301/9120 state:idle attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC flags=0x800 tags= bundle=null sessionId:1529 mutedState:streamVolume opPlayAudio  format:FormatInfo{isSpatialized=false, channelMask=0x0, sampleRate=0}
            |  AudioPlaybackConfiguration piid:7 deviceIds:[] type:android.media.SoundPool u/pid:1000/1830 state:released attr:AudioAttributes: usage=USAGE_ASSISTANCE_SONIFICATION content=CONTENT_TYPE_SONIFICATION flags=0x800 tags= bundle=null sessionId:0 mutedState:none
            |
            |Audio Focus stack entries (last is top of stack):
            |No external focus policy
            |Multi Audio Focus enabled :true
            """.trimMargin(),
            AudioDump.AUDIO_SERVICE,
        )
        assertEquals(3, dump.players.size)
        val playing = dump.players[0]
        assertEquals(10234, playing.uid)
        assertEquals(8812, playing.pid)
        assertEquals("started", playing.state)
        assertEquals("USAGE_MEDIA", playing.usage)
        assertEquals(1481, playing.sessionId)
        assertEquals("none", playing.muted)
        // A player that exists but hasn't started is listed too, which is what lets the volume
        // effect go on before the first sound.
        assertEquals("idle", dump.players[1].state)
        assertEquals(1529, dump.players[1].sessionId)
        assertEquals("streamVolume opPlayAudio", dump.players[1].muted)
        assertEquals("released", dump.players[2].state)
        assertEquals(true, dump.multiAudioFocusEnabled)
        assertEquals(false, dump.externalFocusPolicy)
    }

    @Test
    fun readsTheFocusStackTopLast() {
        // Lines as printed on the razr fold right after Android Auto connected and a notification sounded.
        val dump = AudioDump.parse(
            """
            |Audio Focus stack entries (last is top of stack):
            |  source:android.os.BinderProxy@a41588e -- pack: com.google.android.projection.gearhead -- client: android.media.AudioManager@e1795cajio@3ea833b -- gain: GAIN -- flags: DELAY_OK -- loss: none -- notified: false -- limbofalse -- uid: 10221 -- attr: AudioAttributes: usage=USAGE_UNKNOWN content=CONTENT_TYPE_UNKNOWN flags=0x800 tags= bundle=null -- sdk:37
            |  source:android.os.BinderProxy@7d0c6d4 -- pack: com.android.systemui -- client: android.media.AudioManager@7d0c6d4 -- gain: GAIN_TRANSIENT_MAY_DUCK -- flags:  -- loss: none -- notified: false -- limbofalse -- uid: 10449 -- attr: AudioAttributes: usage=USAGE_NOTIFICATION content=CONTENT_TYPE_SONIFICATION flags=0x800 tags= bundle=null -- sdk:36
            |
            |No external focus policy
            |
            |Multi Audio Focus enabled :false
            """.trimMargin(),
            AudioDump.AUDIO_SERVICE,
        )
        assertTrue(dump.focusReadable)
        assertEquals(listOf("com.google.android.projection.gearhead", "com.android.systemui"), dump.focusStack.map { it.pkg })
        val gearhead = dump.focusStack.first()
        assertEquals("GAIN", gearhead.gain)
        assertEquals("none", gearhead.loss)
        assertEquals(10221, gearhead.uid)
        assertEquals("USAGE_UNKNOWN", gearhead.usage)
        assertEquals("USAGE_NOTIFICATION", dump.focusStack.last().usage)
        assertTrue(dump.multiFocusList.isEmpty())
    }

    @Test
    fun anEmptyFocusStackIsReadableButEmpty() {
        val dump = AudioDump.parse(
            "Audio Focus stack entries (last is top of stack):\n\n\nNo external focus policy\n",
            AudioDump.AUDIO_SERVICE,
        )
        assertTrue(dump.focusReadable)
        assertTrue(dump.focusStack.isEmpty())
        // AudioFlinger's dump has no focus at all.
        assertEquals(false, AudioDump.parse("Notification Clients:", AudioDump.AUDIO_FLINGER).focusReadable)
    }

    @Test
    fun readsTheMultiFocusList() {
        val dump = AudioDump.parse(
            """
            |Audio Focus stack entries (last is top of stack):
            |
            |No external focus policy
            |
            |Multi Audio Focus enabled :true
            |Multi Audio Focus List:
            |------------------------------
            |  source:android.os.BinderProxy@2 -- pack: com.spotify.music -- client: y -- gain: GAIN -- flags:  -- loss: none -- notified: false -- limbofalse -- uid: 10301 -- attr: AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC flags=0x800 tags= bundle=null -- sdk:36
            |
            |Stream volumes (device: index)
            """.trimMargin(),
            AudioDump.AUDIO_SERVICE,
        )
        assertTrue(dump.focusStack.isEmpty())
        assertEquals(listOf("com.spotify.music"), dump.multiFocusList.map { it.pkg })
    }

    @Test
    fun noticesWhenMultiFocusIsOnButNotApplied() {
        // From a Motorola razr fold (Android 16): the mode reports enabled, yet a media app holds
        // plain GAIN in the ordinary stack, which stock Android would have put in the multi list.
        val ignored = AudioDump.parse(
            """
            |Audio Focus stack entries (last is top of stack):
            |  source:android.os.BinderProxy@3a509fa -- pack: com.apple.android.music -- client: android.media.AudioManager@8f2f402 -- gain: GAIN -- flags:  -- loss: none -- notified: false -- limbofalse -- uid: 10512 -- attr: AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_UNKNOWN flags=0x800 tags= bundle=null -- sdk:36
            |
            |No external focus policy
            |
            |Multi Audio Focus enabled :true
            """.trimMargin(),
            AudioDump.AUDIO_SERVICE,
        )
        assertTrue(ignored.mediaGainInFocusStack)

        // Transient requests (a navigation prompt, a notification) still use the stack when the
        // mode works, so they say nothing.
        val working = AudioDump.parse(
            """
            |Audio Focus stack entries (last is top of stack):
            |  source:android.os.BinderProxy@1 -- pack: com.google.android.apps.maps -- client: x -- gain: GAIN_TRANSIENT_MAY_DUCK -- flags:  -- loss: none -- uid: 10367 -- attr: AudioAttributes: usage=USAGE_ASSISTANCE_NAVIGATION_GUIDANCE content=CONTENT_TYPE_SPEECH flags=0x800 tags= bundle=null -- sdk:36
            |
            |No external focus policy
            |
            |Multi Audio Focus enabled :true
            |Multi Audio Focus List:
            |  source:android.os.BinderProxy@2 -- pack: com.spotify.music -- client: y -- gain: GAIN -- flags:  -- loss: none -- uid: 10301 -- attr: AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC flags=0x800 tags= bundle=null -- sdk:36
            """.trimMargin(),
            AudioDump.AUDIO_SERVICE,
        )
        assertEquals(false, working.mediaGainInFocusStack)
    }

    @Test
    fun readsTracksFromAudioFlinger() {
        // Track::appendDump on Android 16 QPR2 / 17, header from IAfTrack::getLogHeader.
        val dump = AudioDump.parse(
            """
            |  Stream volumes in dB: 0:-24, 1:-inf, 2:-inf, 3:-8.5
            |  2 Tracks of which 1 are active
            |    Type     Id Active Client(pid/uid) Session Port Id S  Flags   Format Chn mask  SRate ST Usg CT  G db  L dB  R dB  VS dB  PortVol dB  PortMuted   Server FrmCnt  FrmRdy F Underruns  Flushed BitPerfect InternalMute   Latency
            |             142    yes    8812/  10234    1481      77  A  0x000 00000001 00000003  48000  3   1  3  -8.5     0     0     0           0      false 0003A980  15376    7688 A         0        0      false        false   60.00 t
            |    F1       150     no    9120/  10301    1529      83  P  0x600 00000001 00000003  48000  3   e  2  -inf     0     0     0           0      false 00000000   3848       0 I         0        0      false        false        new
            |  Effect Chains
            |11-28 14:16:11.343 some log line 123/456 that isn't a track
            """.trimMargin(),
            AudioDump.AUDIO_FLINGER,
        )
        assertEquals(2, dump.players.size)
        val first = dump.players[0]
        assertEquals(10234, first.uid)
        assertEquals(8812, first.pid)
        assertEquals(1481, first.sessionId)
        assertEquals("started", first.state)
        assertEquals("USAGE_MEDIA", first.usage)
        val fast = dump.players[1]
        assertEquals(10301, fast.uid)
        assertEquals(1529, fast.sessionId)
        assertEquals("paused", fast.state)
        assertEquals("USAGE_GAME", fast.usage)
        // AudioFlinger knows nothing about audio focus.
        assertNull(dump.multiAudioFocusEnabled)
        assertNull(dump.externalFocusPolicy)
    }

    @Test
    fun findsTheUsageColumnFromTheHeader() {
        // The Pixel 10 Pro Fold's build prints an extra column after the sample rate.
        val dump = AudioDump.parse(
            """
            |    Type     Id Active Client(pid/uid) Session Port Id S  Flags   Format Chn mask  SRate x ST Usg CT  G db
            |             142    yes    8812/  10234    1481      77  A  0x000 00000001 00000003  48000 1  3   c  3  -8.5
            """.trimMargin(),
            AudioDump.AUDIO_FLINGER,
        )
        assertEquals("USAGE_ASSISTANCE_NAVIGATION_GUIDANCE", dump.players.single().usage)
    }

    @Test
    fun listsLowLatencyTracks() {
        // MmapTrack::appendDump: no id, active flag or state, and the usage sits after the flags.
        val dump = AudioDump.parse(
            """
            |    Client(pid/uid) Session Port Id   Format Chn mask  SRate Flags Usg/Src PortVol dB PortMuted
            |   7001/  10412    1601      91 00000005 00000003  48000 0x100    e  0          0       false
            |   7001/  10412    1609      92 00000005 0000000C  48000 0x000   6
            """.trimMargin(),
            AudioDump.AUDIO_FLINGER,
        )
        val track = dump.players.single() // the second line is a capture track
        assertEquals(10412, track.uid)
        assertEquals(1601, track.sessionId)
        assertEquals("USAGE_GAME", track.usage)
        assertEquals("started", track.state)
    }

    @Test
    fun anEmptyOrUnrelatedDumpHasNoPlayers() {
        assertTrue(AudioDump.parse("", AudioDump.AUDIO_SERVICE).players.isEmpty())
        assertTrue(AudioDump.parse("Permission Denial: can't dump", AudioDump.AUDIO_FLINGER).players.isEmpty())
    }
}
