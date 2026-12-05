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

/**
 * Debug builds only: an app that plays silence as media, for trying App volume on a phone
 * without touching the phone's own apps or making a sound. The installed (release) app lists
 * this debug copy like any other app, so a level can be put on it, and it can be paused, stopped
 * and killed at will. With `--ez session true` it also has a media session, as a music app
 * does, which follows its player and takes play and pause from outside:
 *
 *     adb shell am start -n io.github.channelramble.multiappaudio.dev/io.github.channelramble.multiappaudio.SilentPlayerActivity
 *     adb shell am start -n ...SilentPlayerActivity --es do pause     (also: play, release, touch, idle)
 *     adb shell am force-stop io.github.channelramble.multiappaudio.dev
 */
class SilentPlayerActivity : Activity() {

    private var track: AudioTrack? = null
    private var session: MediaSession? = null
    private lateinit var label: TextView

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
            else -> play()
        }
        say(what)
    }

    private fun say(what: String) {
        label.text = "Silent player: $what" + if (session != null) " (media session)" else ""
    }

    private fun openSession() {
        session = MediaSession(this, "silent").apply {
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

    /** One second of silence, looped by Android itself. */
    private fun play() {
        val existing = track
        if (existing != null) {
            existing.play()
        } else {
            val frames = RATE
            val silence = ShortArray(frames * 2)
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
                )
                .setAudioFormat(
                    AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(silence.size * 2)
                .build().also {
                    it.write(silence, 0, silence.size)
                    it.setLoopPoints(0, frames, -1)
                    it.play()
                }
        }
        report(PlaybackState.STATE_PLAYING)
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
