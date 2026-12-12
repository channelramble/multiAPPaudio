package io.github.channelramble.multiappaudio.core

/**
 * What the Music balance simulation plays ([MusicBalanceSimTest]): an evening's worth of the
 * things a talk, a film and a music app do to each other. Each scenario is built anew for each
 * run, from fixed seeds, so every engine hears exactly the same.
 *
 * Unless it says otherwise the music plays first, alone and at 100%, and a video starts a few
 * seconds later: its player is seen started, and its first sound comes [SOUND_AFTER_MS] after
 * (on the phone a talk's first sound came up to 0.8 s after the first look at its player).
 */
internal object SimScenarios {

    const val SOUND_AFTER_MS = 600L
    private const val S = 1_000L

    private fun talk(seed: Long, s: Int, db: Float = SimSignals.TALK_DB): Clip = SimSignals.speech(seed, s * S, db)

    /** The five songs of the playlist, their loud parts at -10, -16, -12, -20 and -14 dB. */
    private fun playlist(): List<Song> = listOf(
        SimSignals.verseChorus("one", 101, -10f, bpm = 126f),
        SimSignals.verseChorus("two", 102, -16f, bpm = 98f, quietDb = 6f),
        SimSignals.verseChorus("three", 103, -12f, bpm = 140f),
        SimSignals.verseChorus("four", 104, -20f, bpm = 84f, quietDb = 5f),
        SimSignals.verseChorus("five", 105, -14f, bpm = 118f, quietDb = 10f),
    )

    /** (a) A talk over one long steady song. */
    fun steadySong(): Scenario = Scenario("a", "a talk over one long steady song").apply {
        music().start(0).play(SimSignals.even("steady", 21, -14f, 480f))
        video().start(10 * S, SOUND_AFTER_MS).play(talk(1, 400)).stop()
        span("its first 10 s", 10 * S + SOUND_AFTER_MS, 20 * S + SOUND_AFTER_MS)
        span("from its first minute on", 70 * S, 411 * S)
        end()
    }

    /** (b) A talk over a drum and bass song, heard for the first time, then another song, then the first again. */
    fun drumAndBass(): Scenario = Scenario("b", "a talk over a drum and bass song: first hearing, another song, the same again (known)").apply {
        val song = SimSignals.drumAndBass()
        val other = SimSignals.even("other", 22, -13f, 90f)
        music().start(0).play(song).play(other).play(song).play(other, ms = 20 * S)
        video().start(8 * S, SOUND_AFTER_MS).play(talk(2, 600)).stop()
        span("first hearing", 8 * S, song.ms)
        span("  intro and build-up", 8 * S, 60 * S)
        span("  first drop", 60 * S, 130 * S)
        span("  break", 130 * S, 170 * S)
        span("the other song", song.ms, song.ms + other.ms)
        span("second hearing (known)", song.ms + other.ms, 2 * song.ms + other.ms)
        span("  intro and build-up (known)", song.ms + other.ms, song.ms + other.ms + 60 * S)
        end()
    }

    /** (c) A playlist of five songs that differ in loudness, twice: nothing known of them, then all of them known. */
    fun playlistTwice(): Scenario = Scenario("c", "a playlist of five songs (-10, -16, -12, -20, -14 dB), unknown, then known").apply {
        val songs = playlist()
        val app = music().start(0)
        val starts = ArrayList<Long>()
        repeat(2) {
            for (song in songs) {
                starts += app.at
                app.play(song).gap(300)
            }
        }
        video().start(5 * S, SOUND_AFTER_MS).play(talk(3, ((app.at - 6 * S) / S).toInt())).stop()
        span("first time round (unknown)", 5 * S, starts[5])
        for (i in 0 until 5) span("  ${songs[i].name} (${"%.0f".format(songs[i].loudDb)} dB)", maxOf(starts[i], 5 * S), starts[i + 1])
        span("second time round (known)", starts[5], app.at)
        for (i in 0 until 5) span("  ${songs[i].name} again", starts[5 + i], if (i < 4) starts[6 + i] else app.at)
        end()
    }

    /** (d) A talk with applause 8 dB louder than the speaker for 5 and 10 s, laughter, and a jingle of 15 s. */
    fun applause(): Scenario = Scenario("d", "a talk with applause (8 dB louder, 5 and 10 s), laughter and a 15 s jingle").apply {
        music().start(0).play(SimSignals.even("steady", 21, -14f, 400f))
        val said = talk(4, 330)
            .with(SimSignals.burst(41, 5 * S, SimSignals.TALK_DB + 8f), 60 * S)
            .with(SimSignals.burst(42, 10 * S, SimSignals.TALK_DB + 8f), 120 * S)
            .with(SimSignals.burst(43, 3 * S, SimSignals.TALK_DB + 5f, decayMs = 800), 170 * S)
            .with(SimSignals.steady(44, 15 * S, SimSignals.TALK_DB + 4f), 220 * S)
        video().start(10 * S, SOUND_AFTER_MS).play(said).stop()
        span("before any of it", 10 * S, 70 * S)
        span("applause of 5 s and after", 70 * S, 130 * S)
        span("applause of 10 s and after", 130 * S, 180 * S)
        span("  15 s after the 10 s", 140 * S + SOUND_AFTER_MS, 155 * S + SOUND_AFTER_MS)
        span("laughter and after", 180 * S, 230 * S)
        span("the jingle and after", 230 * S, 340 * S)
        end()
    }

    /** (e) The video paused for 5, 20 and 45 s, and played on. */
    fun pauses(): Scenario = Scenario("e", "the video paused for 5 s, 20 s and 45 s, and played on").apply {
        music().start(0).play(SimSignals.even("steady", 21, -14f, 420f))
        val said = talk(5, 200)
        val player = video().start(10 * S, SOUND_AFTER_MS).play(said.slice(0, 60 * S)).stop()
        val first = player.at
        player.start(first + 5 * S, 800).play(said.slice(60 * S, 100 * S)).stop()
        val second = player.at
        player.start(second + 20 * S, 800).play(said.slice(100 * S, 140 * S)).stop()
        val third = player.at
        player.start(third + 45 * S, 800).play(said.slice(140 * S, 200 * S)).stop()
        span("until the first pause", 10 * S, first)
        span("after 5 s", first, second)
        span("  first 10 s after 5 s", first + 5 * S, first + 15 * S)
        span("after 20 s", second, third)
        span("  first 10 s after 20 s", second + 20 * S, second + 30 * S)
        span("after 45 s", third, player.at)
        span("  first 10 s after 45 s", third + 45 * S, third + 55 * S)
        end(tailMs = 60 * S)
    }

    private fun videos(change: (VideoPlayer, Clip) -> Unit): Scenario.() -> Unit = {
        music().start(0).play(SimSignals.even("steady", 21, -14f, 400f))
        val player = video().start(10 * S, SOUND_AFTER_MS)
        val levels = listOf(0f, -10f, 0f, 8f, 0f).map { SimSignals.TALK_DB + it }
        val names = listOf("the first video", "the next, 10 dB quieter", "back to the first's level", "one 8 dB louder", "back again")
        for ((i, db) in levels.withIndex()) {
            val clip = talk(60L + i, 60, db)
            if (i > 0) change(player, clip)
            val from = player.at
            player.play(clip)
            span(names[i], from, player.at)
        }
        player.stop()
        end()
    }

    /** (f1) The next video is 10 dB quieter, a later one 8 dB louder; each starts in a player that is seen to start. */
    fun nextVideoNewPlayer(): Scenario = Scenario("f1", "the next video 10 dB quieter, another 8 dB louder: each seen to start").apply(
        videos { player, _ ->
            player.stop()
            player.start(player.at + 1 * S, SOUND_AFTER_MS)
        },
    )

    /** (f2) The same changes within one player that plays on: nothing says that a new video began. */
    fun nextVideoSamePlayer(): Scenario = Scenario("f2", "the same changes inside one player: nothing says a new video began").apply(videos { _, _ -> })

    /** (g) A video that opens with 1.5 s of room tone at -50 dB: the first video there ever was, and the next one. */
    fun roomTone(): Scenario = Scenario("g", "a video that opens on 1.5 s of room tone at -50 dB: the first ever, and the next").apply {
        music().start(0).play(SimSignals.even("steady", 21, -14f, 260f))
        val player = video().start(10 * S, SOUND_AFTER_MS).play(SimSignals.room(71, 1_500, -50f) + talk(7, 45)).stop()
        val next = player.at + 70 * S
        player.start(next, SOUND_AFTER_MS).play(SimSignals.room(72, 1_500, -50f) + talk(8, 45)).stop()
        span("the first ever", 10 * S, 60 * S)
        span("  first ever: first 8 s", 10 * S, 18 * S + SOUND_AFTER_MS)
        span("the next", next, next + 50 * S)
        span("  the next: first 8 s", next, next + 8 * S + SOUND_AFTER_MS)
        end(tailMs = 5 * S)
    }

    /** (h1) A sound of one second from another app while the music plays alone. */
    fun shortSound(): Scenario = Scenario("h1", "a sound of one second from another app, the music playing alone").apply {
        music().start(0).play(SimSignals.even("steady", 21, -14f, 90f))
        video().start(20 * S, 300).play(SimSignals.steady(81, 1 * S, SimSignals.TALK_DB)).stop()
        end()
    }

    /** (h2) The same sound from a third app while a talk plays. */
    fun shortSoundOverTalk(): Scenario = Scenario("h2", "a sound of one second (3 dB over the talk) from a third app during the talk").apply {
        music().start(0).play(SimSignals.even("steady", 21, -14f, 200f))
        video().start(10 * S, SOUND_AFTER_MS).play(talk(9, 170)).stop()
        video(passing = true).start(90 * S, 300).play(SimSignals.steady(82, 1 * S, SimSignals.TALK_DB + 3f)).stop()
        span("before the sound", 10 * S, 90 * S)
        span("the minute after it", 90 * S, 150 * S)
        end()
    }

    /** (i) The music paused under the video and played on; and started under a video that already plays. */
    fun musicStartsUnderVideo(): Scenario = Scenario("i", "the music paused under the video and played on; later started under a video that already plays").apply {
        val song = SimSignals.even("steady", 21, -14f, 400f)
        val app = music().start(0).play(song, ms = 65 * S).stop()
        app.start(85 * S).play(song, fromMs = 65 * S, ms = 40 * S).stop()
        val said = talk(10, 115)
        video().start(5 * S, SOUND_AFTER_MS).play(said).stop()
        // Everything has stopped for over a minute; then the video plays alone, and the music starts under it.
        val later = talk(11, 100)
        videos[0].start(200 * S, SOUND_AFTER_MS).play(later).stop()
        app.start(230 * S).play(song, fromMs = 105 * S, ms = 60 * S).stop()
        span("the first minute", 5 * S, 65 * S)
        span("played on after 20 s", 85 * S, 125 * S)
        span("  played on: first 5 s", 85 * S, 90 * S)
        span("started under the video", 230 * S, 290 * S)
        span("  started under: first 5 s", 230 * S, 235 * S)
        end(tailMs = 5 * S)
    }

    /** (j) A quiet film: half a minute of speech at -25 dB, then up to a minute of the scene alone at -35 to -45 dB. */
    fun quietFilm(): Scenario = Scenario("j", "a quiet film: speech at -25 dB between long stretches at -35 to -45 dB").apply {
        music().start(0).play(SimSignals.even("steady", 21, -14f, 630f))
        video().start(10 * S, SOUND_AFTER_MS).play(SimSignals.film(12, 600 * S)).stop()
        end()
    }

    private fun unnamed(gapMs: Long): Scenario.() -> Unit = {
        val songs = playlist()
        val app = music(named = false).start(0)
        val starts = ArrayList<Long>()
        for (song in songs) {
            starts += app.at
            app.play(song).gap(gapMs)
        }
        video().start(5 * S, SOUND_AFTER_MS).play(talk(3, ((app.at - 6 * S) / S).toInt())).stop()
        for (i in 0 until 5) span("${songs[i].name} (${"%.0f".format(songs[i].loudDb)} dB)", maxOf(starts[i], 5 * S), if (i < 4) starts[i + 1] else app.at)
        end()
    }

    /** (k1) The playlist from an app that never says which track plays, one song running into the next. */
    fun unnamedGapless(): Scenario = Scenario("k1", "the playlist from an app that never names its tracks, gapless").apply(unnamed(0))

    /** (k2) The same with a second of silence between the songs. */
    fun unnamedGaps(): Scenario = Scenario("k2", "the same app, a second of silence between the songs").apply(unnamed(1_000))

    /** (l) Two background apps at once: a song, and something quiet and even in another app. */
    fun twoApps(): Scenario = Scenario("l", "two background apps at once: a song, and something quieter in another app").apply {
        music("music").start(0).play(SimSignals.verseChorus("three", 103, -12f, bpm = 140f)).play(SimSignals.even("after", 23, -12f, 60f))
        music("radio").start(2 * S).play(SimSignals.even("ambience", 24, -20f, 270f, bpm = 70f))
        video().start(8 * S, SOUND_AFTER_MS).play(talk(13, 240)).stop()
        end(tailMs = 2 * S)
    }

    /** (m) A song skipped after 40 s of its intro, and played from its start again later. */
    fun skipped(): Scenario = Scenario("m", "a song skipped after 40 s of its intro, and played again later").apply {
        val song = SimSignals.drumAndBass()
        val other = SimSignals.verseChorus("five", 105, -14f, bpm = 118f, quietDb = 10f)
        music().start(0).play(song, ms = 40 * S).play(other, ms = 120 * S).play(song)
        video().start(3 * S, SOUND_AFTER_MS).play(talk(14, 400)).stop()
        span("40 s of its intro", 3 * S, 40 * S)
        span("another song", 40 * S, 160 * S)
        span("played again", 160 * S, 410 * S)
        span("  intro and build-up", 160 * S, 220 * S)
        end()
    }

    /** (n) Videos that are slow to say anything: 4 s and 8 s of room tone at -50 dB before the first word. */
    fun longQuietOpening(): Scenario = Scenario("n", "videos that open on 4 s and on 8 s of room tone at -50 dB").apply {
        music().start(0).play(SimSignals.even("steady", 21, -14f, 330f))
        val player = video().start(10 * S, SOUND_AFTER_MS).play(talk(15, 40)).stop()
        val second = player.at + 50 * S
        player.start(second, SOUND_AFTER_MS).play(SimSignals.room(73, 4_000, -50f) + talk(16, 45)).stop()
        val third = player.at + 50 * S
        player.start(third, SOUND_AFTER_MS).play(SimSignals.room(74, 8_000, -50f) + talk(17, 45)).stop()
        span("4 s of room tone, then a talk", second, second + 50 * S)
        span("8 s of room tone, then a talk", third, third + 54 * S)
        end(tailMs = 5 * S)
    }

    /** (o) Other kinds of speaker: one who thinks aloud, with silences of up to 8 s, and a studio voice with digital silence between its phrases. */
    fun otherSpeakers(): Scenario = Scenario("o", "a speaker who pauses for up to 8 s, then studio voices: digital silence between phrases").apply {
        music().start(0).play(SimSignals.even("steady", 21, -14f, 660f))
        val player = video().start(10 * S, SOUND_AFTER_MS).play(SimSignals.speech(18, 220 * S, pauses = Pauses.SLOW)).stop()
        val next = player.at + 2 * S
        player.start(next, SOUND_AFTER_MS)
            .play(SimSignals.speech(19, 220 * S, voice = SimSpeech.NARRATOR, pauses = Pauses.DENSE, roomUnderDb = null, phraseDb = 0.6f)).stop()
        span("long pauses", 10 * S, next)
        span("studio voice", next, player.at)
        val third = player.at + 2 * S
        player.start(third, SOUND_AFTER_MS).play(SimSignals.speech(30, 150 * S, roomUnderDb = null)).stop()
        span("studio, a speaker's pauses", third, player.at)
        end()
    }

    /** (p) The music turned down a little by hand (70%, too little to be taken for a choice), a quiet song under a loud video: its own level is the ceiling. */
    fun ownLevelIsTheCeiling(): Scenario = Scenario("p", "music at 70% by hand: a quiet song under a loud video, then a loud song").apply {
        // A background app of long standing: how far under it is held was settled before its level was changed.
        offsets["music"] = MusicBalance.DEFAULT_OFFSET_DB
        music(ownDb = -3f).start(0).play(SimSignals.even("quiet", 25, -24f, 100f)).play(SimSignals.even("loud", 26, -10f, 100f))
        video().start(5 * S, SOUND_AFTER_MS).play(talk(20, 190, db = -14f)).stop()
        span("the quiet song (ideal is its own level)", 5 * S, 100 * S)
        span("the loud song", 100 * S, 200 * S)
        end()
    }

    private fun advertisement(silenceMs: Long): Scenario.() -> Unit = {
        music().start(0).play(SimSignals.even("steady", 21, -14f, 225f))
        val player = video().start(10 * S, SOUND_AFTER_MS)
        val loud = SimSignals.speech(27, 30 * S, SimSignals.TALK_DB + 8f, voice = SimSpeech.NARRATOR, pauses = Pauses.DENSE, roomUnderDb = 25f, phraseDb = 0.6f)
        player.play(loud).silence(silenceMs)
        val quiet = player.at
        player.play(talk(28, 80, SimSignals.TALK_DB - 10f)).silence(silenceMs)
        val usual = player.at
        player.play(talk(29, 80)).stop()
        span("the advertisement", 10 * S, quiet)
        span("the quiet video after it", quiet, usual)
        span("the talk after that", usual, player.at)
        end()
    }

    /** (q1) One player that never stops: an advertisement 8 dB louder than a talk, then a video 18 dB quieter than the advertisement, then the talk. */
    fun advertisement(): Scenario =
        Scenario("q1", "one player: an advertisement (8 dB over a talk), a video 18 dB quieter than it, then a talk").apply(advertisement(0))

    /** (q2) The same with a second and a half of digital silence between them, as a player leaves between two videos. */
    fun advertisementThenSilence(): Scenario =
        Scenario("q2", "the same with 1.5 s of digital silence between them").apply(advertisement(1_500))

    /** (r) A video that is faint all the way through: someone speaking at -42 dB, after a talk at the usual level. */
    fun faintVideo(): Scenario = Scenario("r", "after a talk, a video that is faint all the way through (speech at -42 dB)").apply {
        music().start(0).play(SimSignals.even("steady", 21, -14f, 200f))
        val player = video().start(10 * S, SOUND_AFTER_MS).play(talk(31, 40)).stop()
        val next = player.at + 50 * S
        player.start(next, SOUND_AFTER_MS).play(talk(32, 80, -42f)).stop()
        span("the talk", 10 * S, next)
        span("the faint video", next, player.at)
        span("  its first 20 s", next, next + 20 * S + SOUND_AFTER_MS)
        end()
    }

    /**
     * Every scenario, in the order of the report. [shift]: 0 for the talks and songs the
     * report describes, anything else for others of the same kinds (see [Rng.shift]).
     */
    fun all(shift: Long = 0): List<Scenario> {
        Rng.shift = shift
        try {
            return scenarios().onEach { scenario -> scenario.videos.forEach { video -> video.segments.forEach { it.clip.loudDb } } }
        } finally {
            Rng.shift = 0
        }
    }

    private fun scenarios(): List<Scenario> = listOf(
        steadySong(), drumAndBass(), playlistTwice(), applause(), pauses(), nextVideoNewPlayer(), nextVideoSamePlayer(), roomTone(),
        shortSound(), shortSoundOverTalk(), musicStartsUnderVideo(), quietFilm(), unnamedGapless(), unnamedGaps(), twoApps(), skipped(),
        longQuietOpening(), otherSpeakers(), ownLevelIsTheCeiling(), advertisement(), advertisementThenSilence(), faintVideo(),
    )
}
