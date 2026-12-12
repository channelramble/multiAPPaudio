package io.github.channelramble.multiappaudio.core

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun tracksWithoutTheirUidAreReportedNotTakenForSilence() {
        // Older builds print only the client's pid, so no track can be tied to an app.
        val dump = AudioDump.parse(
            """
            |Output thread 0xb4000076936df750, name AudioOut_25, tid 3734, type 0 (MIXER):
            |  2 Tracks of which 1 are active
            |    Type     Id Active Client Session Port Id S  Flags   Format Chn mask  SRate ST Usg CT  G db  L dB  R dB  VS dB   Server FrmCnt  FrmRdy F Underruns  Flushed   Latency
            |             167     no   10782     673     282 I  0x000 00000001 00000003  44100  3   1  0  -inf   -60   -60     0  00000000  21216   21216 I         0        0       new
            |             292    yes   19517     417     453 A  0x000 00000001 00000003  44100  3   1  0   -30    -1    -1     0  0151DB20  21216   21216 A         0        0  645.07 t
            |  0 Effect Chains
            """.trimMargin(),
            AudioDump.AUDIO_FLINGER,
        )
        assertTrue(dump.players.isEmpty())
        assertTrue(dump.unparsed!!.startsWith("167 no 10782 673 282 I 0x000"))
    }

    @Test
    fun recordAndClosedThreadsAreNotPlayers() {
        // A record thread counts its tracks the same way; closed threads, listed for a while after,
        // have "- " in front of every line. Neither means a player went unread.
        val dump = AudioDump.parse(
            """
            |Output thread 0xb400007698e1d750, name AudioOut_D, tid 3721, type 0 (MIXER):
            |  0 Tracks
            |  0 Effect Chains
            |Input thread 0xb4000076809eda88, name AudioIn_3E, tid 14395, type 3 (RECORD):
            |  1 Tracks of which 1 are active
            |    Active     Id Client(pid/uid) Session Port Id  S  Flags   Format Chn mask  SRate Source   Server FrmCnt FrmRdy Sil   Latency
            |       yes    326    9641/  99000     105     510  A 0x000 00000001 00000010  16000    7CF 00000000 160000      0   n       new
            |Historical Thread Log 11-28 22:43:27.594 -
            |- Output thread 0xb400007680604750, name AudioOut_26D, tid 4414, type 0 (MIXER):
            |-   1 Tracks of which 1 are active
            |-     Type     Id Active Client(pid/uid) Session Port Id S  Flags   Format Chn mask  SRate ST Usg CT  G db
            |-             379    yes   14601/  10388     113     630 A  0x004 00000001 00000003  48000  3   1  2     0
            """.trimMargin(),
            AudioDump.AUDIO_FLINGER,
        )
        assertTrue(dump.players.isEmpty())
        assertNull(dump.unparsed)
    }

    @Test
    fun aDumpWithoutItsPlayerSectionIsUnreadable() {
        assertEquals("no playback threads", AudioDump.parse("Notification Clients:", AudioDump.AUDIO_FLINGER).unparsed)
        assertEquals(
            "no player list",
            AudioDump.parse("Audio Focus stack entries (last is top of stack):\n", AudioDump.AUDIO_SERVICE).unparsed,
        )
        // A list that is there and empty is just nothing playing.
        assertNull(AudioDump.parse("  players:\n\n  ducked players piids:\n", AudioDump.AUDIO_SERVICE).unparsed)
    }

    @Test
    fun aChangedPlayerLineIsReported() {
        val dump = AudioDump.parse(
            "  players:\n  AudioPlaybackConfiguration{piid=215, uid=10234, state=started}\n\n  ducked players piids:\n",
            AudioDump.AUDIO_SERVICE,
        )
        assertTrue(dump.players.isEmpty())
        assertEquals("AudioPlaybackConfiguration{piid=215, uid=10234, state=started}", dump.unparsed)
        assertEquals(
            "unknown format in audio: AudioPlaybackConfiguration{piid=215, uid=10234, state=started}",
            AudioDump.Capture(dump, null, 12).problem,
        )
    }

    @Test
    fun aNumberTooBigForAnIntSkipsOnlyItsLine() {
        // These used to throw out of the parser, failing every scan.
        val dump = AudioDump.parse(
            """
            |Audio Focus stack entries (last is top of stack):
            |  source:android.os.BinderProxy -- pack: com.spotify.music -- client: y -- gain: GAIN -- flags:  -- loss: none -- uid: 99999999999 -- attr: AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC flags=0x800 tags= bundle=null -- sdk:36
            |
            |No external focus policy
            |
            |  players:
            |  AudioPlaybackConfiguration piid:215 deviceIds:[2] type:android.media.AudioTrack u/pid:99999999999/8812 state:started attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MOVIE flags=0x800 tags= bundle=null sessionId:1481 mutedState:none
            |  AudioPlaybackConfiguration piid:231 deviceIds:[] type:android.media.AudioTrack u/pid:10301/9120 state:idle attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC flags=0x800 tags= bundle=null sessionId:1529 mutedState:none
            """.trimMargin(),
            AudioDump.AUDIO_SERVICE,
        )
        assertEquals(listOf(10301), dump.players.map { it.uid })
        assertTrue(dump.focusStack.isEmpty())

        val tracks = AudioDump.parse(
            """
            |    Type     Id Active Client(pid/uid) Session Port Id S  Flags   Format Chn mask  SRate ST Usg CT  G db
            |             142    yes    8812/  10234 4294967295      77  A  0x000 00000001 00000003  48000  3   1  3  -8.5
            |             150     no    9120/  10301    1529      83  P  0x600 00000001 00000003  48000  3   1  2  -inf
            """.trimMargin(),
            AudioDump.AUDIO_FLINGER,
        )
        assertEquals(listOf(1529), tracks.players.map { it.sessionId })
    }

    @Test
    fun anUnreadableUsageIsMarkedSoItCanFailOpen() {
        // The usage cell isn't hex (a misread column), and AudioService's line has no usage at all.
        val track = AudioDump.parse(
            """
            |    Type     Id Active Client(pid/uid) Session Port Id S  Flags   Format Chn mask  SRate ST Usg CT  G db
            |             142    yes    8812/  10234    1481      77  A  0x000 00000001 00000003  48000  3   -  3  -8.5
            """.trimMargin(),
            AudioDump.AUDIO_FLINGER,
        ).players.single()
        assertEquals(AudioDump.UNREADABLE_USAGE, track.usage)
        val player = AudioDump.parse(
            "  AudioPlaybackConfiguration piid:215 u/pid:10234/8812 state:started sessionId:1481",
            AudioDump.AUDIO_SERVICE,
        ).players.single()
        assertEquals(AudioDump.UNREADABLE_USAGE, player.usage)
    }

    @Test
    fun usagesAreNamedLikeAudioService() {
        val names = AudioDump.parse(
            """
            |    Type     Id Active Client(pid/uid) Session Port Id S  Flags   Format Chn mask  SRate ST Usg CT  G db
            |             142    yes    8812/  10234    1481      77  A  0x000 00000001 00000003  48000  0  11  1  -8.5
            |             143    yes    8812/  10234    1482      78  A  0x000 00000001 00000003  48000  0 3e8  1  -8.5
            |             144    yes    8812/  10234    1483      79  A  0x000 00000001 00000003  48000  0  63  1  -8.5
            """.trimMargin(),
            AudioDump.AUDIO_FLINGER,
        ).players.map { it.usage }
        assertEquals(listOf("USAGE_CALL_ASSISTANT", "USAGE_EMERGENCY", "USAGE_99"), names)
    }

    @Test
    fun onlyARefusalAtTheTopRejectsADump() {
        assertEquals(
            "Permission Denial: can't dump AudioFlinger from pid=8812, uid=10234",
            AudioDump.dumpProblem("Permission Denial: can't dump AudioFlinger from pid=8812, uid=10234\n"),
        )
        // The same words in an event log further down are just text.
        val quoted = """
            |Events log: audio services lifecycle
            |11-28 14:19:59:929 AudioService()
            |11-28 14:19:59:959 Controller start task complete
            |
            |Events log: Hardening enforcement
            |11-28 17:23:55:589 something failed: Permission Denial: requires android.permission.X
            |
            |  players:
            """.trimMargin()
        assertNull(AudioDump.dumpProblem(quoted))
        assertEquals("empty dump", AudioDump.dumpProblem("\n\n"))
        assertEquals("dumpService failed", AudioDump.dumpProblem(null))
    }

    @Test
    fun aSecurityExceptionIsARefusalForGood() {
        var pipeTried = false
        val got = AudioDump.firstUsable(
            AudioDump.AUDIO_SERVICE,
            listOf(
                "file" to { throw SecurityException("Access denied, requires: anyOf={MODIFY_AUDIO_ROUTING}") },
                "pipe" to { pipeTried = true; "players:" },
            ),
        )
        assertTrue(got.refused)
        assertNull(got.text)
        assertEquals(false, pipeTried)
        assertEquals(listOf("audio via file: SecurityException: Access denied, requires: anyOf={MODIFY_AUDIO_ROUTING}"), got.failures)
    }

    @Test
    fun aPermissionDenialLineEndsTheTryWithoutLockingTheServiceOut() {
        var pipeTried = false
        val got = AudioDump.firstUsable(
            AudioDump.AUDIO_SERVICE,
            listOf(
                "file" to { "Permission Denial: can't dump AudioService from from pid=1, uid=2 due to missing android.permission.DUMP permission\n" },
                "pipe" to { pipeTried = true; "players:" },
            ),
        )
        assertEquals(false, got.refused)
        assertNull(got.text)
        // How the dump is delivered can't change a refusal.
        assertEquals(false, pipeTried)
    }

    @Test
    fun aFileThatCantBeTrustedFallsBackToThePipe() {
        // What dumpToFile throws when the disk filled up while the service wrote.
        val got = AudioDump.firstUsable(
            AudioDump.AUDIO_FLINGER,
            listOf(
                "file" to { throw IOException("storage full, the dump may be cut short") },
                "pipe" to { "Output thread 0x1, name AudioOut_D, tid 1, type 0 (MIXER):\n" },
            ),
        )
        assertEquals("pipe", got.how)
        assertEquals("Output thread 0x1, name AudioOut_D, tid 1, type 0 (MIXER):\n", got.text)
        assertEquals(false, got.refused)
    }

    @Test
    fun bluetoothManagerComesThroughThePipe() {
        // The Bluetooth app writes most of it after the call returns, when a file was already read.
        val plenty = Long.MAX_VALUE
        assertTrue(AudioDump.pipeFirst("bluetooth_manager", lastViaPipe = false, freeBytes = plenty))
        // The scans still try a file first, unless the pipe worked last time or storage is low.
        assertFalse(AudioDump.pipeFirst(AudioDump.AUDIO_SERVICE, lastViaPipe = false, freeBytes = plenty))
        assertFalse(AudioDump.pipeFirst(AudioDump.AUDIO_FLINGER, lastViaPipe = false, freeBytes = 1L shl 30))
        assertTrue(AudioDump.pipeFirst(AudioDump.AUDIO_FLINGER, lastViaPipe = true, freeBytes = plenty))
        assertTrue(AudioDump.pipeFirst(AudioDump.AUDIO_SERVICE, lastViaPipe = false, freeBytes = 1_000_000))
    }

    @Test
    fun bothWaysFailingSaysWhyForEach() {
        val got = AudioDump.firstUsable(AudioDump.AUDIO_SERVICE, listOf("file" to { null }, "pipe" to { " \n" }))
        assertNull(got.text)
        assertEquals(listOf("audio via file: dumpService failed", "audio via pipe: empty dump"), got.failures)
    }

    @Test
    fun aCaptureCarriesItsOwnFailure() {
        assertEquals("DUMP not granted", AudioDump.Capture(null, "DUMP not granted", -1).problem)
        val readable = AudioDump.Capture(AudioDump.parse("  players:\n\n", AudioDump.AUDIO_SERVICE), null, 12)
        assertNull(readable.problem)
    }

    @Test
    fun readsTheProcessesThatUseAudio() {
        // As the razr (Android 16) and the Pixel 10 Pro Fold (Android 17) print it.
        val dump = """
            Start begin: 11-28 14:19:55.977
            Notification Clients:
               pid    uid  name
              2439   1041  audioserver
              3808   1000  android.uid.system
             31079  10387  com.google.android.apps.youtube.music
            Global session refs:
              session  cnt     pid    uid  name
                  401    1   31079  10387  com.google.android.apps.youtube.music
        """.trimIndent()
        assertEquals(setOf(2439, 3808, 31079), AudioDump.clientPidsOf(dump))
        assertEquals(setOf(2439, 3808, 31079), AudioDump.parse(dump, AudioDump.AUDIO_FLINGER).clientPids)
        assertNull("AudioService's dump has no such list", AudioDump.parse(dump, AudioDump.AUDIO_SERVICE).clientPids)
    }

    @Test
    fun readsWhoseProcessesTheyAre() {
        val list = "Notification Clients:\n   pid    uid  name\n  2439   1041  audioserver\n  3808   1000  android.uid.system\n" +
            " 31079  10387  com.google.android.apps.youtube.music\n 31502  10387  com.google.android.apps.youtube.music\nGlobal session refs:\n"
        val clients = AudioDump.clientsOf(list)!!
        assertEquals(setOf(2439, 3808, 31079, 31502), clients.pids)
        assertEquals(setOf(1041, 1000, 10387), clients.uids)
        assertEquals("the audio server's own process", 2439, clients.server)
        assertEquals(setOf(1041, 1000, 10387), AudioDump.parse(list, AudioDump.AUDIO_FLINGER).clients?.uids)
    }

    @Test
    fun aSecondNumberIsOnlyAUidUnderThatHeading() {
        // No heading, or one without the column: the numbers after the pid could be anything.
        assertNull(AudioDump.clientsOf("Notification Clients:\n   612   1041\n  1873  10200\nGlobal session refs:\n")!!.uids)
        assertNull(AudioDump.clientsOf("Notification Clients:\n   pid  heap\n   612   1041\nGlobal session refs:\n")!!.uids)
        // A line without one under the heading: the list isn't what it's taken for.
        val ragged = AudioDump.clientsOf("Notification Clients:\n   pid    uid  name\n   612   1041  audioserver\n  1873\nGlobal session refs:\n")!!
        assertEquals(setOf(612, 1873), ragged.pids)
        assertNull(ragged.uids)
        assertNull(ragged.server)
    }

    @Test
    fun readsAnOlderListWithPidsAlone() {
        assertNull(AudioDump.clientsOf("Notification Clients:\n     pid\n     612\n    1873\nGlobal session refs:\n")!!.uids)
        assertEquals(setOf(612, 1873), AudioDump.clientPidsOf("Notification Clients:\n     pid\n     612\n    1873\nGlobal session refs:\n  session   pid count\n       17  1873     1\n"))
    }

    @Test
    fun noListOfProcessesIsNotAnEmptyOne() {
        assertNull(AudioDump.clientPidsOf("Hardware status: 0\n"))
        assertNull(AudioDump.clientPidsOf("Notification Clients:\n   pid    uid  name\nGlobal session refs:\n"))
    }

    // ------------------------------------------------------------------ track volumes

    private val volumeHeader =
        "    Type     Id Active Client(pid/uid) Session Port Id S  Flags   Format Chn mask  SRate ST Usg CT  G db  L dB  R dB  VS dB  PortVol dB  PortMuted   Server FrmCnt  FrmRdy F Underruns  Flushed BitPerfect InternalMute   Latency"

    private fun flinger(vararg lines: String) =
        AudioDump.parse("Output thread 0x1 type 0 (MIXER):\n  2 Tracks of which 1 are active\n" + lines.joinToString("\n") + "\n", AudioDump.AUDIO_FLINGER)

    @Test
    fun readsEachTracksVolumeFromAudioFlinger() {
        // As a razr with Android 16 prints it: the app's own volume at -6 dB, the phone's at -17.
        val players = flinger(
            volumeHeader,
            "       S    330    yes    4930/  10449    1777     515 A  0x600 00000001 00000003  48000  1   1  2   -23    -6    -6     0          -17      false 00002A78  10872       0 f         0        0      false        false   65.22 k",
            "            331     no    5120/  10387     401     516 P  0x000 00000001 00000003  44100  1   1  2  -8.5     0     0     0         -8.5      false 00000000   8820       0 f         0        0      false        false   40.00 k",
        ).players
        assertEquals(listOf(1777, 401), players.map { it.sessionId })
        assertEquals(-23f, players[0].mixerDb!!, 0f)
        assertEquals(-6f, players[0].trackDb!!, 0f)
        assertEquals(0f, players[0].shaperDb!!, 0f)
        assertEquals(-8.5f, players[1].mixerDb!!, 0f)
        assertEquals(0f, players[1].trackDb!!, 0f)
    }

    @Test
    fun readsVolumesAsAnAndroid17EmulatorPrintsThem() {
        // Copied from an Android 17 (API 37) emulator: a track whose app set its volume to half.
        val players = flinger(
            "    Type     Id Active Client(pid/uid) Session Port Id S  Flags   Format Chn mask  SRate ST Usg CT  G db  L dB  R dB  VS dB  PortVol dB  PortMuted   Server FrmCnt  FrmRdy F Underruns  Flushed BitPerfect InternalMute   Latency",
            "       S     61    yes    4035/  10157    3017      21 A  0x000 00000001 00000003  48000  3   1  2   -39    -6    -6     0          -33      false 0038FE40  48000  99999999 A         0        0      false        false   88.61 t",
        ).players
        assertEquals(3017, players.single().sessionId)
        assertEquals(-39f, players.single().mixerDb!!, 0f)
        assertEquals(-6f, players.single().trackDb!!, 0f)
        assertEquals(0f, players.single().shaperDb!!, 0f)
    }

    @Test
    fun readsVolumesPastAnExtraColumnAndInEveryForm() {
        // A Pixel 10 Pro Fold's build has one more column after the sample rate; %5.2g prints
        // a large value with an exponent, nothing at all as -inf, and a running volume shaper
        // has an A stuck to its value.
        val players = flinger(
            volumeHeader.replace("SRate ST", "SRate x ST"),
            "            12    yes    900/  10200     33     7 A  0x000 00000001 00000003  48000 1  1   1  2 -1.2e+02  -inf   -12  -3.5A          -17      false 00000000   960       0 f         0        0      false        false   20.00 k",
        ).players
        assertEquals(-120f, players.single().mixerDb!!, 0f)
        // The louder side; the shaper's part apart from it.
        assertEquals(-12f, players.single().trackDb!!, 0f)
        assertEquals(-3.5f, players.single().shaperDb!!, 0f)
    }

    @Test
    fun noVolumesWhereTheDumpPrintsNone() {
        val older = flinger(
            "    Type     Id Active Client(pid/uid) Session Port Id S  Flags   Format Chn mask  SRate ST Usg CT",
            "            12    yes    900/  10200     33     7 A  0x000 00000001 00000003  48000  1   1  2",
        ).players.single()
        assertNull(older.mixerDb)
        assertNull(older.trackDb)
        assertNull(older.shaperDb)
        assertNull("AudioService's list has none either", AudioDump.Player(1, 10200, 900, "started", "USAGE_MEDIA", 33, "").mixerDb)
    }

    // ------------------------------------------------------------------ effects that hold a session's volume

    /** One effect as EffectBase::dump prints it (an Android 17 emulator's, shortened). */
    private fun effect(session: Int, enabled: Boolean, flags: String, name: String) = """
        |	Effect ID 91:
        |		Session State Registered Internal Enabled Suspended:
        |		${"%05d".format(session)}   003   y          n        ${if (enabled) "y" else "n"}       n
        |		Descriptor:
        |		- UUID: d069d9e0-8329-11df-9168-0002a5d5c51b
        |		- TYPE: e46b26a0-dddd-11db-8afd-0002a5d5c51b
        |		- apiVersion: 00000000
        |		- flags: $flags (conn. mode: insert, insert pref: first, volume mgmt: none, input mode: not set, output mode: not set)
        |		- name: $name
        |		- implementor: The Android Open Source Project
        |		1 Clients:
        |			  Pid Priority Ctrl Locked client server
    """.trimMargin()

    @Test
    fun findsTheSessionsWhoseVolumeAnEffectHolds() {
        val dump = listOf(
            "  3 Effect Chains",
            "    2 effects for session 3017",
            effect(3017, enabled = true, flags = "00000008", name = "Visualizer"),
            effect(3017, enabled = true, flags = "00000050", name = "Dynamics Processing"),
            "    1 effects for session 3009",
            effect(3009, enabled = true, flags = "00000008", name = "Visualizer"),
            "    1 effects for session 41",
            // There, but switched off: the mixer applies the volume itself.
            effect(41, enabled = false, flags = "00000050", name = "Dynamics Processing"),
            "    1 effects for session 0",
            effect(0, enabled = true, flags = "00000050", name = "Dynamics Processing"),
        ).joinToString("\n")
        assertEquals(setOf(3017), AudioDump.volumeHeldOf(dump))
        assertEquals(setOf(3017), AudioDump.parse(dump, AudioDump.AUDIO_FLINGER).volumeHeld())
        assertEquals(emptySet<Int>(), AudioDump.parse(dump, AudioDump.AUDIO_SERVICE).volumeHeld())
        assertEquals(emptySet<Int>(), AudioDump.volumeHeldOf("no effects here"))
    }
}
