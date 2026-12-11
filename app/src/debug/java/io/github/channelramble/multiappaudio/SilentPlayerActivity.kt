package io.github.channelramble.multiappaudio

import android.app.Activity
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.widget.TextView
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Debug builds only: an app that plays silence, or noise of a known level, as media, for trying
 * App volume and Music balance on a phone without touching the phone's own apps. The installed
 * (release) app lists this debug copy like any other app, so a level can be put on it, and it
 * can be paused, stopped and killed at will.
 *
 *     adb shell am start -n io.github.channelramble.multiappaudio.dev/io.github.channelramble.multiappaudio.SilentPlayerActivity
 *     adb shell am start -n ...SilentPlayerActivity --es do pause     (also: play, release, touch, idle)
 *     adb shell am start -n ...SilentPlayerActivity --ef level -20    (noise at -20 dB RMS; without it, silence)
 *     adb shell am start -n ...SilentPlayerActivity --ef volume 0.5   (the player's own volume, as AudioTrack.setVolume)
 *     adb shell am start -n ...SilentPlayerActivity --ez session true (with a media session, as a music app has)
 *     adb shell am force-stop io.github.channelramble.multiappaudio.dev
 *
 * It keeps one audio session for as long as it lives, as a music app's player does: a new level
 * is a new track on the same session. Noise is heard, at the phone's media volume: turn that
 * down first. A second copy for a second app is built with `./gradlew assembleDebug
 * -PdevSuffix=.dev2`.
 */
class SilentPlayerActivity : Activity() {

    private var track: AudioTrack? = null
    private var session: MediaSession? = null
    private lateinit var label: TextView

    /** The level of what plays, in dB RMS below full scale; null for silence. */
    private var level: Float? = null

    /** The player's own volume, 0 to 1. */
    private var own = 1f

    private val audioSession by lazy { getSystemService(AudioManager::class.java).generateAudioSessionId() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        label = TextView(this).apply {
            textSize = 20f
            setPadding(64, 256, 64, 64)
        }
        setContentView(label)
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        if (intent.getBooleanExtra("session", false) && session == null) openSession()
        // --es track <name>: the media session says it plays that track, as a music app would.
        intent.getStringExtra("track")?.let { name ->
            session?.setMetadata(
                android.media.MediaMetadata.Builder()
                    .putString(android.media.MediaMetadata.METADATA_KEY_MEDIA_ID, name)
                    .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, name)
                    .putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, 200_000L)
                    .build()
            )
        }
        if (intent.hasExtra("level")) {
            val wanted = intent.getFloatExtra("level", 0f).coerceIn(-90f, 0f)
            if (wanted != level) {
                // Another level is another buffer: a new track, on the same session.
                level = wanted
                track?.release()
                track = null
            }
        }
        // The player's own volume (AudioTrack.setVolume), as an app that evens out its tracks sets it.
        if (intent.hasExtra("volume")) own = intent.getFloatExtra("volume", 1f).coerceIn(0f, 1f)
        val what = intent.getStringExtra("do") ?: "play"
        when (what) {
            "pause" -> pause()
            "release" -> {
                track?.release()
                track = null
                report(PlaybackState.STATE_STOPPED)
            }
            // Uses audio without a player: enough to be listed among AudioFlinger's clients?
            "touch" -> AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC)
            "idle" -> Unit
            else -> {
                // In the foreground for good, like a music app while it plays.
                runCatching { startForegroundService(Intent(this, TestPlayerService::class.java)) }
                play()
            }
        }
        say(what)
    }

    private fun say(what: String) {
        val sound = level?.let { "noise at $it dB" } ?: "silence"
        label.text = "Test player: $what, $sound, session $audioSession" + if (session != null) " (media session)" else ""
    }

    private fun openSession() {
        session = MediaSession(this, "test player").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    play()
                    say("play, from its media session")
                }

                override fun onPause() {
                    pause()
                    say("pause, from its media session")
                }
            })
            isActive = true
        }
    }

    private fun report(state: Int) {
        session?.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE)
                .setState(state, 0L, if (state == PlaybackState.STATE_PLAYING) 1f else 0f)
                .build()
        )
    }

    private fun pause() {
        track?.pause()
        report(PlaybackState.STATE_PAUSED)
    }

    /** One second of sound, looped by Android itself. */
    private fun play() {
        val existing = track
        if (existing != null) {
            existing.setVolume(own)
            existing.play()
        } else {
            val frames = RATE
            val samples = sound(frames)
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
                )
                .setAudioFormat(
                    AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(samples.size * 2)
                .setSessionId(audioSession)
                .build().also {
                    it.write(samples, 0, samples.size)
                    it.setLoopPoints(0, frames, -1)
                    it.setVolume(own)
                    it.play()
                }
        }
        report(PlaybackState.STATE_PLAYING)
    }

    /**
     * [frames] of stereo sound: silence, or white noise whose RMS is [level] dB below full scale
     * (evenly spread values between -a and a have an RMS of a / sqrt 3). The same every time.
     */
    private fun sound(frames: Int): ShortArray {
        val samples = ShortArray(frames * 2)
        val db = level ?: return samples
        val peak = (sqrt(3.0) * 10.0.pow(db / 20.0)).coerceAtMost(1.0) * Short.MAX_VALUE
        var seed = 12345L
        for (i in 0 until frames) {
            seed = (seed * 6364136223846793005L + 1442695040888963407L)
            val unit = ((seed ushr 33).toInt() and 0xFFFF) / 32768.0 - 1.0 // -1 to 1
            val value = (unit * peak).toInt().toShort()
            samples[2 * i] = value
            samples[2 * i + 1] = value
        }
        return samples
    }

    override fun onDestroy() {
        track?.release()
        track = null
        session?.release()
        session = null
        super.onDestroy()
    }

    private companion object {
        const val RATE = 48_000
    }
}
